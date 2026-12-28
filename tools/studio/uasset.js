// UE 5 编辑器包的有类型属性子集。偏移全部来自包头和对象表，不按样本名选模板。
const UE = (()=>{
'use strict';
const limit=128*1024*1024;
function check(v,msg='包内偏移或长度无效，可能是拆分包或文件不完整'){if(!v)throw Error(msg)}
class Reader {
  constructor(data,pos=0,end=data.byteLength){
    check(pos>=0&&pos<=end&&end<=data.byteLength); this.data=data; this.pos=pos; this.end=end;
  }
  take(n){const p=this.pos;check(Number.isSafeInteger(n)&&n>=0&&n<=this.end-p);this.pos+=n;return p}
  block(n){return new Reader(this.data,this.take(n),this.pos)}
  int(){return this.data.getInt32(this.take(4),true)}
  long(){const n=this.int();check(this.int()===0&&n>=0);return n}
  byte(){return this.data.getUint8(this.take(1))}
  count(max){const n=this.int();check(n>=0&&n<=max,'表项过多或数据格式不匹配');return n}
  real(){const n=this.data.getFloat32(this.take(4),true);check(Number.isFinite(n),'数值无效');return n}
  bytes(n){return new Uint8Array(this.data.buffer,this.data.byteOffset+this.take(n),n)}
  string(){const n=this.int();if(!n)return '';check(Math.abs(n)<=4096);const wide=n<0,b=this.bytes(wide?-2*n:n);check(!b.at(-1)&&(!wide||!b.at(-2)));return new TextDecoder(wide?'utf-16le':'utf-8').decode(b.subarray(0,wide?-2:-1))}
}
function parse(bytes,headerOnly=false){
  check(bytes.byteLength<=limit,'超过单文件 128 MiB 上限');
  const d=new DataView(bytes.buffer,bytes.byteOffset,bytes.byteLength), r=new Reader(d);
  check(r.int()===-1641380927,'文件头不是 UE 资源包');
  const legacy=r.int();r.int();
  const ue4=r.int(),ue5=legacy===-7?0:r.int(),modern=ue5>=1012;
  check(r.int()===0&&((legacy===-7&&[517,522].includes(ue4))||(ue4===522&&((legacy===-8&&[1003,1004,1008,1009,1012].includes(ue5))||(legacy===-9&&[1017,1018].includes(ue5))))),`暂不支持包版本 ${ue4}/${ue5}`);
  if(!headerOnly)check(new Reader(d,d.byteLength-4).int()===-1641380927,'包尾不完整，请检查源文件或配套 .uexp');
  if(legacy===-9)r.take(20);
  const earlyHeader=legacy===-9?r.int():0;
  r.take(20*r.count(512));const header=legacy===-9?earlyHeader:r.int(),path=r.string(),flags=r.int();
  check(!(flags & 0x80002200),'缺编辑器数据或属性类型，不支持运行时包');
  const nn=r.count(32768),namesAt=r.int();if(ue5>=1008)r.take(8);r.string();r.take(8);
  const ne=r.count(4096),exportsAt=r.int(),ni=r.count(4096),importsAt=r.int();
  if(legacy===-9)r.take(20);
  const deps=r.int();r.take(12);const thumbAt=r.int();
  const iw=(exportsAt-importsAt)/ni,ew=(deps-exportsAt)/ne;
  check(r.pos<=namesAt&&namesAt<importsAt&&[28,36,40].includes(iw)&&[96,104,108,112].includes(ew)&&deps<=header,'对象表布局不匹配');
  if(!headerOnly)check(header<d.byteLength);
  const names=[],nr=new Reader(d,namesAt,importsAt);
  for(let j=0;j<nn;j++){names.push(nr.string());nr.take(4)}
  function name(rd){const s=names[rd.int()],n=rd.int();check(s!==undefined&&n>=0,'名称引用越界');return n?s+'_'+(n-1):s}
  const imports=[],objects=[null];const ir=new Reader(d,importsAt,exportsAt);
  for(let j=0;j<ni;j++){
    name(ir);const kind=name(ir),outer=ir.int(),label=name(ir);ir.take(iw-28);imports.push({kind,outer,label});
  }
  const imp=id=>imports[-1-id],er=new Reader(d,exportsAt,deps);
  for(let j=1;j<=ne;j++){
    const cl=imp(er.int());er.take(8);const owner=er.int(),label=name(er);er.take(4);
    const len=er.long(),at=er.long();er.take(ew-44);
    if(!headerOnly)check(at>=header&&at+len<=d.byteLength-4);
    objects.push({id:j,kind:cl?.kind==='Class'?cl.label:'',owner,label,at,len});
  }
  const mats=objects.filter(o=>o&&!o.owner&&['Material','MaterialInstanceConstant','MaterialFunction','Texture2D'].includes(o.kind));
  check(mats.length===1,'非独立材质、实例、函数或二维贴图');
  const mat=mats[0],kind=mat.kind;
  const base={path,name:mat.label,kind,ue4,ue5};if(headerOnly)return base;
  function reference(id){const obj=imp(id);if(!obj)return null;return {name:obj.label,kind:obj.kind,path:imp(obj.outer)?.label||''}}
  const refs=imports.flatMap((o,j)=>/^Texture|^Material(Function|InstanceConstant)?$/.test(o.kind)?[reference(-1-j)]:[]);
  let jpg;
  if(thumbAt>0){const tr=new Reader(d,thumbAt,header),count=tr.count(512);
    for(let j=0;j<count;j++){
      const cls=tr.string(),label=tr.string(),at=tr.int();if(cls!==kind||label!==mat.label||at<0)continue;
      const img=new Reader(d,at,thumbAt),w=img.int(),h=img.int();const b=img.bytes(img.count(4*1024*1024));
      if(w>0&&w<=1024&&Math.abs(h)<=1024&&((h<0&&b[0]===255&&b[1]===216)||(h>0&&b[0]===137&&b[1]===80)))jpg=new Uint8Array(b);
    }
  }
  const result={...base,refs,jpg,material:{},roots:{},nodes:[],active:0,missing:[]};
  let tagsLeft=10000;
  function tag(rd){
    check(--tagsLeft>=0,'属性数量超过上限');const k=name(rd);if(k==='None')return null;
    const type=name(rd);let sub='',bool;
    if(modern){
      let pending=rd.count(16),terms=0;
      while(pending--){check(++terms<40);const s=name(rd);if(terms===1)sub=s;pending+=rd.count(16)}
      const size=rd.int(),bits=rd.byte(),index=bits&1?rd.int():0;
      if(bits&2)rd.take(16);if(bits&4){const ext=rd.byte();if(ext&2)rd.take(2)}
      return {k,type,sub,index,bool:!!(bits&16),data:rd.block(size)};
    }
    const size=rd.int(),index=rd.int();
    if(type==='StructProperty'){sub=name(rd);rd.take(16)}
    if(['ArrayProperty','SetProperty','ByteProperty','EnumProperty','MapProperty'].includes(type))sub=name(rd);
    if(type==='MapProperty')name(rd);
    if(type==='BoolProperty')bool=!!rd.byte();if(rd.byte())rd.take(16);
    return {k,type,sub,index,bool,data:rd.block(size)};
  }
  function props(rd,depth=0){
    check(depth<4,'嵌套属性过深');const out=Object.create(null);
    for(let t;(t=tag(rd));){
      const {k,type,sub,data:b}=t;let v;
      switch(type){
        case 'BoolProperty':v=t.bool;break;
        case 'StrProperty':if(k==='Code'&&b.end-b.pos<=4096)v=b.string();break;
        case 'IntProperty':case 'ObjectProperty':v=b.int();break;
        case 'FloatProperty':v=b.real();break;
        case 'NameProperty':case 'EnumProperty':v=name(b);break;
        case 'ByteProperty':v=b.end-b.pos===1?b.byte():name(b);break;
        case 'StructProperty':
          if(sub==='LinearColor')v=Array.from({length:4},()=>b.real());
          else if(['MaterialExpressionCollection','MaterialParameterInfo','TextureSource'].includes(sub))v=props(b,depth+1);
          else if(sub==='ExpressionInput'||sub.endsWith('MaterialInput')){
            const ref=b.int(),port=b.int(),pin=name(b),mask=b.int(),rgba=Array.from({length:4},()=>b.int());
            v={ref,port,pin,channels:mask?rgba.map((x,i)=>x?i:-1).filter(i=>i>=0):[]};
          }break;
        case 'ArrayProperty':
          if(['FunctionInputs','ScalarParameterValues','VectorParameterValues','TextureParameterValues','StaticSwitchParameters'].includes(k)&&sub==='StructProperty'){
            const n=b.count(1024),inner=modern?b:tag(b)?.data;check(inner,'参数数组格式不支持');
            v=Array.from({length:n},()=>{const entry=props(inner,depth+1);return k==='FunctionInputs'?entry.Input:entry});check(inner.pos===inner.end);
          }else if(['Expressions','FunctionExpressions'].includes(k)&&sub==='ObjectProperty')v=Array.from({length:b.count(2048)},()=>b.int());
          break;
      }
      if(v!==undefined){const key=t.index?`${k}[${t.index}]`:k;check(!Object.hasOwn(out,key)&&t.index>=0,'重复属性：'+key);out[key]=v}
    }return out;
  }
  function read(o){const a=new Reader(d,o.at,o.at+o.len);if(modern)check(a.byte()===0,'不支持自定义对象头');return props(a)}
  const material=result.material=read(mat);
  if(kind==='Texture2D'){
    const source=material.Source;check(source?.SizeX&&source.SizeY,'没有可识别的贴图源尺寸');
    const start=Math.max(...objects.slice(1).map(o=>o.at+o.len));
    const at=start+(ue5>=1008?81:0);
    const rawSize=at+64<=d.byteLength&&d.getUint32(at)===0xb7756362?d.getUint32(at+20):0;
    return {...result,source,start,rawSize};
  }
  if(kind==='MaterialInstanceConstant'){
    const parameters=[];
    for(const t of ['Scalar','Vector','Texture'])for(const p of material[t+'ParameterValues']||[]){
      parameters.push({type:t,name:p.ParameterInfo?.Name||p.ParameterName,value:t==='Texture'?reference(p.ParameterValue):p.ParameterValue});
    }
    return {...result,parent:reference(material.Parent),parameters};
  }
  const editor=objects[material.EditorOnlyData],main=editor?.owner===mat.id?read(editor):material;
  const ids=main.ExpressionCollection?.Expressions||main.Expressions||main.FunctionExpressions||objects.filter(o=>o?.owner===mat.id&&o.kind.startsWith('MaterialExpression')&&o.kind!=='MaterialExpressionComment').map(o=>o.id);
  check(Array.isArray(ids),'缺少编辑器节点图');
  const nodes=[],byId=new Map();
  function links(p){return Object.fromEntries(Object.entries(p).filter(([,x])=>x&&Number.isInteger(x.ref)&&x.ref!==0))}
  // 折叠子图的转接点属于子图对象，不一定出现在顶层节点列表中。
  const nested=objects.filter(o=>o?.kind==='MaterialExpressionReroute'&&o.owner!==mat.id).map(o=>o.id);
  for(const id of new Set([...ids,...nested])){
    const o=objects[id];check(o&&(o.owner===mat.id||o.kind==='MaterialExpressionReroute')&&o.kind.startsWith('MaterialExpression'),'节点引用无效');
    const p=read(o),op=o.kind.slice('MaterialExpression'.length),node={id,op,inputs:links(p),values:Object.create(null),active:false};
    if(op==='NamedRerouteUsage'&&p.Declaration)node.inputs.Declaration={ref:p.Declaration,port:0,channels:[]};
    if(op==='MaterialFunctionCall'){
      const fn=reference(p.MaterialFunction);
      node.fn=fn?.name||'未指定函数';node.path=fn?.path||'';node.ports=p.FunctionInputs?.length||0;
      p.FunctionInputs?.forEach((x,i)=>{if(x?.ref)node.inputs['In'+i]=x});
    }
    for(const [k,v] of Object.entries(p))if(!['Material','MaterialFunction','FunctionInputs','MaterialExpressionEditorX','MaterialExpressionEditorY','bCollapsed'].includes(k)&&v?.ref===undefined)node.values[k]=v;
    if(p.Texture)node.texture=reference(p.Texture);
    nodes.push(node);byId.set(id,node);
  }
  nodes.sort((a,b)=>a.id-b.id);const roots=links(main);
  for(const n of nodes){
    if(n.op==='ThinTranslucentMaterialOutput')roots.Thin={ref:n.id,port:0,channels:[]};
    if(n.op==='FunctionOutput'||n.op.endsWith('CustomOutput'))roots['Output'+n.id]={ref:n.id,port:0,channels:[]};
  }
  const order=[],stack=new Set();
  function trace({ref,port}){
    const n=byId.get(ref);check(n&&!stack.has(ref)&&port>=0&&port<=1024,'节点连线断开、端口无效或存在循环');if(n.active)return;
    stack.add(ref);Object.values(n.inputs).forEach(trace);stack.delete(ref);n.active=true;order.push(n);
  }
  Object.values(roots).forEach(trace);
  const missing=[...new Set(order.filter(n=>n.path?.startsWith('/Game/')).map(n=>'Content/'+n.path.slice(6)+'.uasset'))];
  return {...result,roots,nodes,active:order.length,missing};
}
return {parse,limit,check};
})();
if(typeof module!=='undefined')module.exports=UE;
