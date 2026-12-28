// 将可达图编成按依赖顺序执行的向量运算。每个像素只执行每个节点一次。
const Glass = ((api)=>{
'use strict';
const {check}=api;
const clamp=x=>Math.min(1,Math.max(0,x));
const round=x=>+x.toFixed(6);
function srgb(x){x=clamp(x);return Math.round(255*(x<=.0031308?12.92*x:1.055*x**(1/2.4)-.055))}
function voronoi(x,y){
  let best=2;
  for(let j=Math.floor(y)-1;j<=Math.floor(y)+1;j++)for(let i=Math.floor(x)-1;i<=Math.floor(x)+1;i++){
    const a=Math.sin(i*127.1+j*311.7)*43758.5453,b=Math.sin(i*269.5+j*183.3)*43758.5453;
    best=Math.min(best,(i+a-Math.floor(a)-x)**2+(j+b-Math.floor(b)-y)**2);
  }
  return clamp(Math.sqrt(best));
}
function classify(g){
  check(g.material.BlendMode==='BLEND_Translucent','不是本版支持的半透明玻璃');
  check(Object.keys(g.roots).every(x=>['BaseColor','Opacity','Thin','Roughness','Refraction'].includes(x)),'含暂不支持的材质输出');
  const nodes=g.nodes.filter(n=>n.active),has=op=>nodes.some(n=>n.op===op);
  check(nodes.length<=64&&g.roots.Opacity&&!!g.roots.BaseColor!==!!g.roots.Thin,'输出不完整或超出 64 个有效节点');
  const thin=!!g.roots.Thin,dynamic=has('Time'),pattern=has('TextureCoordinate');
  check(!thin||g.material.ShadingModel==='MSM_ThinTranslucent','不支持此薄层模式');
  check(!has('Noise')||nodes.find(n=>n.id===g.roots.Roughness?.ref)?.op==='Noise','噪声只支持粗糙度通道');
  for(const n of nodes){
    if(n.fn)check(['MF_GreaterThan','Palette','DiamondGradient','BreakOutFloat2Components'].includes(n.fn),'不支持的材质函数：'+n.fn);
    if(n.op==='TextureCoordinate')check(!(n.values.CoordinateIndex||n.values.UnMirrorU||n.values.UnMirrorV),'仅支持第一套常规纹理坐标');
  }
  return {thin,dynamic,pattern,noise:has('Noise'),title:thin?'薄层折射':dynamic?'动态彩纹':pattern?'双色几何':'单色玻璃'};
}
function compile(g,options={}){
  const profile=classify(g),{dynamic,noise,thin,pattern}=profile;
  check(!g.missing.length||options.substitute===true,'缺少外部函数，需先确认使用替代算法');
  const map=new Map(g.nodes.map(n=>[n.id,n])),cache=new Map(),steps=[];
  const settings={opacity:options.opacity??.15,time:options.time??0};
  check(Number.isFinite(settings.opacity)&&settings.opacity>=0&&settings.opacity<=1&&Number.isFinite(settings.time),'参数超出范围');
  let u,v,time;
  function expr(edge){
    check(edge,'输入缺失');const n=map.get(edge.ref);check(n?.active,'无效输入');
    if(!cache.has(n))cache.set(n,build(n));let x=cache.get(n);
    let mask=edge.channels;
    if(n.fn==='BreakOutFloat2Components')mask=[edge.port];else check(edge.port===0,'不支持多输出：'+n.op);
    if(!mask.length)return x;
    check(mask.every(i=>i<x.length),'通道超出范围');return run(mask.length,i=>x[mask[i]]);
  }
  function run(size,fn){const out=new Float64Array(size);steps.push(()=>{for(let i=0;i<size;i++)out[i]=fn(i)});return out}
  const val=(a,i)=>a.length===1?a[0]:a[i];
  function build(n){
    const {op,values:p,inputs:links}=n;
    function get(k,fallback){if(links[k])return expr(links[k]);check(Number.isFinite(fallback),`#${n.id} 缺少 ${k}`);return [fallback]}
    function unary(fn,key='Input'){const a=get(key);return run(a.length,i=>fn(a[i]))}
    function pair(fn,da=0,db=1,ak='A',bk='B'){
      const a=get(ak,p['Const'+ak]??da),b=get(bk,p['Const'+bk]??db);
      check(a.length===b.length||a.length===1||b.length===1,'向量长度不同');
      return run(Math.max(a.length,b.length),i=>fn(val(a,i),val(b,i)));
    }
    function length(a){let s=0;for(let i=0;i<a.length;i++)s+=a[i]*a[i];return Math.sqrt(s)}
    switch(op){
      case 'Constant':return [p.R??0];
      case 'Constant2Vector':return [p.R??0,p.G??0];
      case 'Constant3Vector':case 'VectorParameter':{const c=p.Constant??p.DefaultValue;check(c?.length===4,'缺少向量值');return c.slice(0,3)}
      case 'ScalarParameter':check(p.DefaultValue!==undefined||g.roots.Opacity.ref===n.id,'未保存标量默认值');return [p.DefaultValue??settings.opacity];
      case 'Time':return run(1,()=>time);
      case 'TextureCoordinate':return run(2,i=>i?v*(p.VTiling??1):u*(p.UTiling??1));
      case 'ThinTranslucentMaterialOutput':return get('TransmittanceColor');
      case 'Reroute':return get('Input');
      case 'Abs':return unary(Math.abs);
      case 'OneMinus':return unary(x=>1-x);
      case 'Frac':return unary(x=>x-Math.floor(x));
      case 'ConstantBiasScale':return unary(x=>(x+(p.Bias??1))*(p.Scale??.5));
      case 'Subtract':return pair((a,b)=>a-b);
      case 'Multiply':return pair((a,b)=>a*b);
      case 'Divide':return pair((a,b)=>a/(Math.abs(b)<1e-5?(b<0?-1e-5:1e-5):b),1,2);
      case 'Add':return pair((a,b)=>a+b);
      case 'Min':return pair(Math.min);
      case 'Step':return pair((x,y)=>Number(x>=y),0,0,'X','Y');
      case 'Power':return pair((x,y)=>Math.max(x,0)**y,undefined,2,'Base','Exponent');
      case 'SmoothStep':{
        const a=get('Min',p.ConstMin??0),b=get('Max',p.ConstMax??1),x=get('Value');
        return run(1,()=>{const s=clamp((x[0]-a[0])/(b[0]-a[0]));return s*s*(3-2*s)});
      }
      case 'DotProduct':{
        const a=get('A'),b=get('B');check(a.length===b.length,'点积输入维度不一致');
        return run(1,()=>{let s=0;for(let i=0;i<a.length;i++)s+=a[i]*b[i];return s});
      }
      case 'Length':{const a=get('Input');return run(1,()=>length(a))}
      case 'Normalize':{const a=get('VectorInput');return run(a.length,i=>a[i]/Math.max(length(a),1e-6))}
      case 'MaterialFunctionCall':{
        if(n.fn==='BreakOutFloat2Components')return get('In0');
        if(n.fn==='MF_GreaterThan')return pair((a,b)=>Number(a>b),null,null,'In0','In1');
        if(n.fn==='DiamondGradient'){
          const falloff=get('In0');return run(1,()=>clamp(1-2*(Math.abs(u-.5)+Math.abs(v-.5)))**falloff[0]);
        }
        if(n.fn==='Palette'){
          check(!Object.keys(links).length,'调色函数有额外输入');
          return run(3,i=>.52+.46*Math.cos(6.2831853*(u*.8+v*.45+i/3)));
        }break;
      }
      case 'Noise':{
        check(p.NoiseFunction==='NOISEFUNCTION_VoronoiALU'&&!Object.keys(links).length,'仅支持默认坐标的蜂窝噪声');
        const freq=(p.Scale??1)*1600,lo=p.OutputMin??-1,hi=p.OutputMax??1;
        check(freq>0&&freq<=512,'蜂窝缩放超出验证范围');
        return run(1,()=>lo+(hi-lo)*voronoi(u*freq,v*freq));
      }
    }
    throw Error('不支持节点：'+op);
  }
  const color=expr(g.roots.Thin||g.roots.BaseColor),alpha=expr(g.roots.Opacity),ior=g.roots.Refraction?expr(g.roots.Refraction):[1],rough=g.roots.Roughness?expr(g.roots.Roughness):[.12];
  check(cache.size===g.active,'存在无法转换的额外连线');
  check([alpha,ior,rough].every(x=>x.length===1),'不支持向量类型的表面参数');
  const missingAlpha=map.get(g.roots.Opacity.ref).op==='ScalarParameter'&&map.get(g.roots.Opacity.ref).values.DefaultValue===undefined;
  function sample(x,y,t=settings.time){
    u=x;v=y;time=t;for(const s of steps)s();
    check(color.length===3&&Number.isFinite(color[0]+color[1]+color[2]+rough[0]+alpha[0]+ior[0]),'异常材质值');
    return color;
  }
  sample(.5,.5);const opacity=round(alpha[0]),eta=round(ior[0]);
  check(opacity>=0&&opacity<=1&&eta>=1&&eta<=2.5,'不透明度或折射率超出范围');
  const notes=['透射率按 1 − 不透明度估算；厚度按 0.16 格。仅用配方会保留模型原底色，无法载入图案。'];
  if(!g.roots.Refraction)notes.push('未接折射，折射率设为 1；表面粗糙度估为 0.12。');
  if(pattern&&!dynamic)notes.push('按第一套 UV 坐标计算。Min 缺省上限按 1，Step 取 X ≥ Y，反向平滑按有向区间计算。');
  if(dynamic)notes.push('仅导出当前时间的静态帧；比较函数用 A > B，调色用替代渐变，菱形渐变与除法中心为近似。不是原版动画。');
  if(missingAlpha)notes.push('源文件没有保存不透明度默认值，使用手动估值 '+opacity+'。');
  if(noise)notes.push('以二维蜂窝距离近似三维噪声，假定整张图跨 1600 个源单位。粗糙度写入绿通道，不还原场景反射或阴影设置。');
  function bake(size){
    check(Number.isInteger(size)&&size>=8&&size<=512,'贴图尺寸无效');
    const rgba=new Uint8ClampedArray(size*size*4),mr=noise?new Uint8ClampedArray(rgba.length):null;
    const avg=[0,0,0];let mean=0;
    for(let y=0,k=0;y<size;y++)for(let x=0;x<size;x++,k+=4){
      const c=sample((x+.5)/size,(y+.5)/size);
      check(round(alpha[0])===opacity&&round(ior[0])===eta,'仅支持恒定的不透明度与折射率');
      for(let i=0;i<3;i++){rgba[k+i]=srgb(c[i]);avg[i]+=clamp(c[i])}rgba[k+3]=255;
      if(mr){mr[k]=255;mr[k+1]=Math.round(255*clamp(rough[0]));mr[k+3]=255}
      mean+=clamp(rough[0]);
    }
    const tint=avg.map(x=>round(x/size/size)),roughness=round(mean/size/size);
    const glass={transmission:round(1-opacity),ior:eta,thickness:.16,tint};
    function look(slot=0,side='unreal'){
      check(Number.isInteger(slot)&&slot>=0&&slot<=65535&&['unreal','unity','both'].includes(side),'材质编号或目标侧无效');
      return {format:'prismweave.look',version:4,layers:[{material:slot,side,finish:{metallic:0,roughness,glass}}]};
    }
    return {size,rgba,mr,glass,roughness,look};
  }
  return {profile,opacity,eta,missingAlpha,notes,sample,bake,settings};
}
return {compile,classify,srgb};
})(typeof UE==='undefined'?require('./uasset'):UE);
if(typeof module!=='undefined')module.exports=Glass;
