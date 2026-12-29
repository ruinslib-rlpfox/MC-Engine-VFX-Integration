// 仅在用户显式指定 --substitute 时允许缺失外部函数的近似版本。
'use strict';
const fs=require('node:fs'), path=require('node:path');
const UE=require('./studio/uasset'),Glass=require('./studio/glass');
try {
    const [file,folder,time,opacity,substitute]=process.argv.slice(2);
    if(fs.statSync(file).size>UE.limit)throw Error('文件超过 128 MiB');
    const g=UE.parse(fs.readFileSync(file));
    if(g.kind==='Material'&&g.roots.EmissiveColor&&!g.roots.BaseColor){
        const values=g.nodes.filter(n=>n.active).map(n=>{const {Code,...values}=n.values;return {...n,values}});
        fs.writeFileSync(path.join(folder,'emissive.json'),JSON.stringify({name:g.name,nodes:values,roots:g.roots}),{flag:'wx'});
        process.exit(0);
    }
    const resolved=[];
    const gt='Content/Material/Function/MF_GreaterThan.uasset';
    const dep=path.join(folder,'MF_GreaterThan.uasset');
    if(g.missing.includes(gt)&&fs.existsSync(dep)){
        const fn=UE.parse(fs.readFileSync(dep));
        const active=fn.nodes.filter(n=>n.active),out=active.find(n=>n.op==='FunctionOutput');
        const test=active.find(n=>n.op==='Custom'&&n.id===out?.inputs.A?.ref);
        // 只匹配一个已知结构并降为固定操作码，绝不执行原始表达式。
        if(fn.name==='MF_GreaterThan'&&active.length===2&&test?.values.OutputType==='CMOT_Float1'&&/^\s*return\s+A\s*>\s*B\s*;\s*$/.test(test.values.Code)){
            resolved.push('MF_GreaterThan 已从同包函数核对：A > B。');g.missing=g.missing.filter(name=>name!==gt);
        }
    }
    if(g.missing.length&&substitute!=='yes')throw Error([...resolved,'缺少或未能验证：'+g.missing.join('、')+'。可明确允许近似后再试。'].join(' '));
    const material=Glass.compile(g,{time:Number(time),opacity:Number(opacity),substitute:substitute==='yes'});
    if(material.profile.dynamic)fs.writeFileSync(path.join(folder,'dynamic.json'),JSON.stringify({nodes:g.nodes.filter(n=>n.active),roots:g.roots}),{flag:'wx'});
    const {rgba,mr,roughness,glass}=material.bake(256);
    const textures=[{name:'BaseColorTexture',value:'base.png'}];
    fs.writeFileSync(path.join(folder,'base.rgba'),rgba,{flag:'wx'});
    if(mr){fs.writeFileSync(path.join(folder,'orm.rgba'),mr,{flag:'wx'});textures.push({name:'ORM',value:'orm.png'});}
    const notes=[...material.notes.filter(s=>!s.startsWith('仅导出当前时间')),...resolved];
    if(material.profile.dynamic)notes.push('动态玻璃的菱形渐变与除法中心为近似。');
    if(g.missing.length)notes.push('已同意替代：'+g.missing.join(', ').slice(0,190));
    notes.push('粒子仅保留玻璃图案和透明度，玻璃折射参数用于模型。');
    const data={format:'Prism.Surface/1',engine:'UE',name:g.name,lighting:'lit',blend:'translucent',colors:'linear',
        glassTint:glass.tint,textures,notes,scalars:Object.entries({Opacity:material.opacity,Transmission:glass.transmission,
            IOR:glass.ior,Roughness:roughness,Metallic:0}).map(([name,value])=>({name,value}))};
    fs.writeFileSync(path.join(folder,'glass.json'),JSON.stringify(data),{flag:'wx'});
} catch(e){console.error(e.message); process.exitCode=1;}
