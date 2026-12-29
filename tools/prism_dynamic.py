"""双引擎可达图转换。只解释固定白名单里的数据节点，不运行文件中的代码。"""
import json, math
from prism_surface import check, number, unique
from convert_material_nodes import expressions, convert


class Graph:
    def __init__(self):
        self.nodes=[];self.cache={};self.notes=[]

    def op(self,op,*args,value=None):
        key=(op,args,tuple(value) if isinstance(value,list) else value)
        if key in self.cache:return self.cache[key]
        item={'Id':'v'+str(len(self.nodes)), 'Op':op}
        if args:item['Inputs']=list(args)
        if value is not None:item['Value']=value
        self.nodes.append(item);self.cache[key]=item['Id'];return item['Id']

    def literal(self,value):
        values=value if isinstance(value,list) else [value]
        check(1<=len(values)<=4,'需要一到四个数值分量')
        for x in values:number(x,'常量',-65504,65504)
        return self.op('Constant',value=values[0] if len(values)==1 else values)

    def finish(self,rgb,alpha):
        outputs={}
        textured=any(n['Op']=='TextureSample' for n in self.nodes)
        if rgb:outputs['EmissiveColor']=self.op('Multiply',rgb,self.op('ParticleColor' if textured else 'DefaultLight'))
        if alpha:outputs['Opacity']=self.op('Multiply',alpha,self.op('A',self.op('ParticleColor')) if textured else self.op('DefaultAlpha'))
        check(outputs,'请连接自发光、底色或透明度')
        check(len(self.nodes)<=32,'动态材质超过 32 条指令，请简化图或拆轨')
        return dict(Nodes=self.nodes,Outputs=outputs)


def documents(path):
    check(path.stat().st_size<=8*1024*1024,'节点文件超过 8 MiB')
    data=path.read_text('utf-8-sig');i=0;items={}
    decoder=json.JSONDecoder(object_pairs_hook=unique,parse_constant=lambda _:check(False,'无效数字'))
    while i<len(data):
        if data[i].isspace():i+=1;continue
        obj,i=decoder.raw_decode(data,i);uid=obj['m_ObjectId']
        check(isinstance(uid,str) and uid and uid not in items and len(items)<8192,'对象编号重复、缺失或超出上限')
        items[uid]=obj
    return items


def unity(path,strict=False):
    objs=documents(path);g=Graph();op=g.op;lit=g.literal
    def kind(n):return n['m_Type'].rsplit('.',1)[-1]
    roots=[n for n in objs.values() if kind(n)=='GraphData']
    check(len(roots)==1,'需要多对象格式的 Shader Graph 主图')
    root=roots[0];nodes={x['m_Id']:objs[x['m_Id']] for x in root['m_Nodes']}
    check(len(nodes)==len(root['m_Nodes'])<=512,'节点重复或超过 512 个')
    wires={};visiting=set();seen={};used=set()
    def point(p):return p['m_Node']['m_Id'],p['m_SlotId']
    for e in root['m_Edges']:
        a,b=point(e['m_OutputSlot']),point(e['m_InputSlot'])
        check(a[0] in nodes and b[0] in nodes and b not in wires,'悬空边或同一输入重复连线');wires[b]=a
    def slots(n):return [objs[s['m_Id']] for s in n.get('m_Slots',[])]
    def default(slot):
        v=slot.get('m_Value',slot.get('m_DefaultValue'))
        if isinstance(v,dict):
            keys='rgba' if 'r' in v else 'xyzw';v=[v[k] for k in keys if k in v]
        return lit(v)
    def name(s):return s.get('m_DisplayName','').replace(' ','').lower()
    def visit(uid,port):
        key=uid,port
        if key in seen:return seen[key]
        check(uid not in visiting and len(visiting)<64,'循环引用或深度超过 64：'+uid)
        visiting.add(uid);used.add(uid);n=nodes[uid];k=kind(n);ss=slots(n)
        outs=[s for s in ss if s['m_Id']==port and s['m_SlotType']==1]
        check(len(outs)==1,'输出槽不存在：'+k+' / '+str(port));out=outs[0]
        ins=[s for s in ss if s['m_SlotType']==0]
        def arg(i,uv=False):
            check(i<len(ins),k+' 输入不足')
            slot=ins[i];src=wires.get((uid,slot['m_Id']))
            if src:return visit(*src)
            if uv:
                check(slot.get('m_Channel',0)==0,'仅支持 UV0');return op('TextureCoordinate')
            return default(slot)
        arithmetic={'AddNode':('Add',2),'SubtractNode':('Subtract',2),'MultiplyNode':('Multiply',2),'DivideNode':('Divide',2),
            'OneMinusNode':('OneMinus',1),'AbsoluteNode':('Abs',1),'SaturateNode':('Saturate',1),'FractionNode':('Frac',1),
            'PowerNode':('Power',2),'LerpNode':('LinearInterpolate',3),'MinimumNode':('Min',2),'MaximumNode':('Max',2),
            'SineNode':('SinRadians',1),'CosineNode':('CosRadians',1),'StepNode':('Step',2),'SmoothstepNode':('SmoothStep',3),
            'SmoothStepNode':('SmoothStep',3),'TilingAndOffsetNode':('TilingAndOffset',3)}
        if k in arithmetic:
            fn,count=arithmetic[k];check(len(ins)==count,k+' 槽数与支持版本不符')
            result=op(fn,*(arg(i,k=='TilingAndOffsetNode' and i==0) for i in range(count)))
        elif k=='TimeNode':
            clock=op('Time');fn={0:None,1:'SinRadians',2:'CosRadians'}
            check(port in fn,'Time 不支持帧间隔输出');result=op(fn[port],clock) if fn[port] else clock
        elif k=='UVNode':
            check(n.get('m_OutputChannel',0)==0,'仅支持 UV0');result=op('TextureCoordinate')
        elif k=='SplitNode':
            channel=name(out).upper();check(channel in ('R','G','B','A'),'Split 通道无效');result=op(channel,arg(0))
        elif k=='SampleTexture2DNode':
            check(len(ins)>=2 and name(ins[1])=='uv','不支持的采样器槽布局')
            check(not any((uid,s['m_Id']) in wires for s in ins[2:]),'不支持外接采样器、偏移或层级')
            check(n.get('m_TextureType',0)==0 and n.get('m_MipSamplingMode',0)==0,'只支持普通颜色贴图')
            check(not any(x!=uid and kind(nodes[x])=='SampleTexture2DNode' for x in used),'仅支持一张主贴图和一次采样')
            result=op('TextureSample',arg(1,True));channel=name(out).upper()
            if channel in ('R','G','B','A'):result=op(channel,result)
            else:check(channel=='RGBA','未知采样输出通道')
            g.notes.append('主贴图由手动指定的图片替换，不自动读取 Unity 项目中的纹理。')
        elif k=='SimpleNoiseNode':
            check(not strict,'严格模式拒绝 Simple Noise 近似');g.notes.append('Simple Noise 使用连续二维值噪声替代，频谱与 Unity 有差别。')
            result=op('Noise',arg(0,True),arg(1))
        elif k=='FresnelEffectNode':
            check(len(ins)==3 and all((uid,s['m_Id']) not in wires for s in ins[:2]),'菲涅尔仅支持默认视线和法线')
            check(not strict,'严格模式拒绝菲涅尔法线近似');g.notes.append('菲涅尔：粒子片使用球面法线近似，网格采用视图法线。')
            result=op('Fresnel',arg(2),lit(0))
        elif k=='RotateNode':
            angle=arg(2);unit=n.get('m_Unit',0);check(unit in (0,1),'未知旋转单位')
            if unit==0:angle=op('Multiply',angle,lit(math.pi/180))
            result=op('RotateUV',arg(0,True),arg(1),angle)
        elif k in ('Vector1Node','Vector2Node','Vector3Node','Vector4Node'):
            check(all((uid,s['m_Id']) not in wires for s in ins),'向量构造只支持常量')
            if ins:
                check(len(ins)==int(k[6]),'向量输入数不匹配');result=lit([s['m_Value'] for s in ins])
            else:result=default(out)
        elif k=='ColorNode':
            val=n['m_Color'];val=val.get('m_Color',val);result=lit([val[c] for c in 'rgba'])
            g.notes.append('颜色常量按线性 RGB 读取。')
        elif k=='PropertyNode':
            prop=objs[n['m_Property']['m_Id']]
            check(kind(prop) in ('Vector1ShaderProperty','Vector2ShaderProperty','Vector3ShaderProperty','Vector4ShaderProperty','ColorShaderProperty'),'不支持的黑板属性类型')
            result=default(prop);g.notes.append('黑板属性使用图中默认值，不读取运行时脚本覆盖。')
        else:raise ValueError('不支持的 Shader Graph 节点：'+k+' / '+uid)
        visiting.remove(uid);seen[key]=result;return result
    outputs={}
    for uid,n in nodes.items():
        if kind(n)!='BlockNode':continue
        label=n.get('m_SerializedDescriptor','')
        for slot in slots(n):
            src=wires.get((uid,slot['m_Id']))
            if not src:continue
            check(label in ('SurfaceDescription.Emission','SurfaceDescription.BaseColor','SurfaceDescription.Alpha'),'不支持已连接的输出：'+label)
            check(label not in outputs,'输出重复：'+label);outputs[label]=visit(*src)
    rgb=outputs.get('SurfaceDescription.Emission');base=outputs.get('SurfaceDescription.BaseColor')
    if base:
        check(not strict,'严格模式拒绝将底色转为自发光');g.notes.append('粒子底色按自发光处理，不执行 Unity 受光模型。');rgb=op('Add',base,rgb) if rgb else base
    graph=g.finish(rgb,outputs.get('SurfaceDescription.Alpha'))
    return graph,list(dict.fromkeys(g.notes)),sorted(set(nodes)-used-{k for k,v in nodes.items() if kind(v)=='BlockNode'})


def native(raw,overrides,strict=False):
    """UE 编辑器包的自发光子集。沿输出反向走，静态分支只访问实际选中的一侧。"""
    g=Graph();lit=g.literal;op=g.op;nodes={n['id']:n for n in raw['nodes']};seen={};taken=set();used=set()
    check(set(raw['roots'])<= {'EmissiveColor','Opacity'},'存在非自发光或透明度输出，不能转成粒子材质')
    def approx(note):
        check(not strict,'严格模式：'+note);g.notes.append(note)
    def edge(src):
        uid=src['ref'];channel=src.get('channels',[]);port=src.get('port',0)
        check(port==0 or len(channel)==1,'不支持多输出：'+str(uid))
        if uid not in seen:
            check(len(taken)<64 and uid not in taken,'节点过深或循环引用')
            taken.add(uid);seen[uid]=build(nodes[uid]);taken.remove(uid)
        v=seen[uid]
        if len(channel)==1:return op('RGBA'[channel[0]],v)
        check(channel in ([],[0,1,2],[0,1,2,3]),'不支持此通道组合：'+str(uid));return v
    def build(n):
        k=n['op'];p=n['values'];links=n['inputs'];label=p.get('ParameterName','')
        def arg(name,default=None):
            if name in links:return edge(links[name])
            value=p.get('Const'+name,default);check(value is not None,k+' 缺少 '+name);return lit(value)
        if k=='NamedRerouteUsage':return arg('Declaration')
        if k in ('NamedRerouteDeclaration','Reroute'):return arg('Input')
        if k=='StaticSwitchParameter':
            if label in overrides:used.add(label)
            v=overrides.get(label,p.get('DefaultValue',False));g.notes.append('静态分支 '+label+' = '+str(v))
            return arg('A' if v else 'B')
        if k=='Constant':return lit(p.get('R',0))
        if k=='Constant2Vector':return lit([p.get('R',0),p.get('G',0)])
        if k in ('Constant3Vector','Constant4Vector'):return lit(p['Constant'])
        if k in ('ScalarParameter','VectorParameter'):
            check('DefaultValue' in p,'缺少默认参数：'+label);return lit(p['DefaultValue'])
        if k=='Time':
            check(not p.get('bOverride_Period'),'Time 自定义周期不支持');return op('Time')
        if k=='ParticleColor':return op(k)
        if k=='TextureCoordinate':
            check(not any(p.get(s) for s in ('CoordinateIndex','UnMirrorU','UnMirrorV')),'仅接收常规 UV0')
            v=op(k);tile=[p.get(s,1) for s in ('UTiling','VTiling')];return v if tile==[1,1] else op('Multiply',v,lit(tile))
        if k=='ComponentMask':
            mask=[c for c in 'RGBA' if p.get(c)];check(len(mask)==1,'请使用单通道遮罩');return op(mask[0],arg('Input'))
        if k in ('OneMinus','Abs','Saturate','Frac','Floor','Round'):return op(k,arg('Input'))
        if k=='SquareRoot':return op('Sqrt',arg('Input'))
        if k in ('Sine','Cosine'):
            period=p.get('Period',1);check(period>0,'周期应大于 0');v=arg('Input')
            if k=='Sine' and period==1:return op('Sine',v)
            return op('CosRadians' if k=='Cosine' else 'SinRadians',op('Multiply',v,lit(math.tau/period)))
        if k in ('Arctangent2Fast','Arctangent2'):return op('Atan2',arg('Y'),arg('X'))
        if k=='ConstantBiasScale':return op('BiasScale',arg('Input'),lit(p.get('Bias',1)),lit(p.get('Scale',.5)))
        if k in ('Length','Distance','Normalize','AppendVector'):
            approx('向量子集：长度、距离及归一化按 XY，拼接按两个标量。')
            if k=='Length':return op('Length2',arg('Input'))
            if k=='Normalize':return op('Normalize2',arg('VectorInput'))
            return op('Distance2' if k=='Distance' else 'Append2',arg('A'),arg('B'))
        if k in ('Add','Subtract','Multiply','Divide','Max','Min','Fmod','DotProduct'):
            return op(k,arg('A',1 if k=='Divide' else 0),arg('B',2 if k=='Divide' else 1))
        if k=='Power':return op(k,arg('Base'),arg('Exponent',2))
        if k=='LinearInterpolate':return op(k,arg('A',0),arg('B',1),arg('Alpha',.5))
        if k=='SmoothStep':return op(k,arg('Min',0),arg('Max',1),arg('Value'))
        if k=='Step':return op(k,arg('Y',0),arg('X',1))
        if k=='Fresnel':
            check('Normal' not in links,'不支持菲涅尔法线输入');approx('菲涅尔基于粒子表面的近似法线。')
            return op(k,arg('ExponentIn',p.get('Exponent',5)),arg('BaseReflectFractionIn',p.get('BaseReflectFraction',.04)))
        if k in ('Rotator','Panner'):
            check(not p.get('ConstCoordinate'),'仅接收 UV0')
            uv=arg('Coordinate') if 'Coordinate' in links else op('TextureCoordinate')
            t=arg('Time') if 'Time' in links else op('Time')
            if k=='Rotator':return op('RotateUV',uv,lit([p.get('CenterX',.5),p.get('CenterY',.5)]),op('Multiply',t,lit(p.get('Speed',.25))))
            v=op('Panner',uv,t,arg('Speed',[p.get('SpeedX',0),p.get('SpeedY',0)]));return op('Frac',v) if p.get('bFractionalPart') else v
        raise ValueError('未支持的上游节点 #'+str(n['id'])+' '+k)
    rgb=edge(raw['roots']['EmissiveColor']);alpha=edge(raw['roots']['Opacity']) if 'Opacity' in raw['roots'] else None
    check(set(overrides)==used,'存在未使用的开关：'+str(set(overrides)-used))
    graph=g.finish(rgb,alpha);return graph,list(dict.fromkeys(g.notes)),sorted(set(nodes)-set(seen))


def glass_graph(raw):
    """保留动态玻璃的时间与 UV 依赖，函数只允许已获确认的近似实现。"""
    nodes={n['id']:n for n in raw['nodes']};memo={};g=Graph();lit=g.literal;op=g.op
    def ref(edge):
        key=edge['ref'],edge['port'];check(not edge['channels'],'动态玻璃暂不支持通道遮罩')
        if key in memo:return memo[key]
        n=nodes[key[0]];p=n['values'];k=n['op'];fn=n.get('fn');links=n['inputs']
        def arg(name,fallback=None):return ref(links[name]) if name in links else lit(p.get('Const'+name,fallback))
        if k=='Constant':v=lit(p.get('R',0))
        elif k in ('Time','TextureCoordinate'):
            check(p.get('UTiling',1)==p.get('VTiling',1)==1,'动态玻璃只支持单位 UV');v=op(k)
        elif k=='Reroute':v=arg('Input')
        elif k in ('Frac','OneMinus','Abs'):v=op(k,arg('Input'))
        elif k=='ConstantBiasScale':v=op('BiasScale',arg('Input'),lit(p.get('Bias',1)),lit(p.get('Scale',.5)))
        elif k=='Length':v=op('Length2',arg('Input'))
        elif k=='Normalize':v=op('Normalize2',arg('VectorInput'))
        elif k=='Power':v=op(k,arg('Base'),arg('Exponent',2))
        elif k in ('Divide','Min','Multiply','Add','Subtract'):v=op(k,arg('A',1 if k=='Divide' else 0),arg('B',2 if k=='Divide' else 1))
        elif fn=='BreakOutFloat2Components':v=op(('R','G')[key[1]],arg('In0'))
        elif fn=='DiamondGradient':v=op('Diamond',arg('In0'))
        elif fn=='MF_GreaterThan':v=op('Greater',arg('In0'),arg('In1'))
        elif fn=='Palette':v=op('Palette')
        else:raise ValueError('不支持的动态玻璃节点：'+k)
        memo[key]=v;return v
    return g.finish(ref(raw['roots']['BaseColor']),ref(raw['roots']['Opacity']))


def unreal(path,emissive,opacity,strict=False):
    check(path.stat().st_size<=2**20,'UE 节点复制文本超过 1 MiB')
    objects=expressions(path.read_text('utf-8-sig'))
    if not emissive and not opacity:
        sinks=[name for name in objects if not any(name in value for other,q in objects.items() if name!=other for value in q.values() if 'Expression=' in value)]
        check(len(sinks)==1,'需要指定 --emissive 或 --opacity，候选输出：'+', '.join(sinks[:8]));emissive=sinks[0]
    graph=convert(objects,emissive,opacity);nodes=graph['Nodes'];notes=[]
    if any(n['Op'] in ('Noise','Fresnel') for n in nodes):
        check(not strict,'严格模式拒绝 UE 噪声或菲涅尔近似');notes.append('噪声为二维值噪声；菲涅尔使用粒子球面或视图法线近似。')
    for node in nodes:
        if node['Op'] in ('ScalarParameter','VectorParameter'):check('Default' in node,'材质参数没有默认值：'+node['Name'])
    for key,prev in list(graph['Outputs'].items()):
        suffix='Light' if key=='EmissiveColor' else 'Alpha';base='Default'+suffix
        nodes.extend([dict(Id=base,Op=base),dict(Id=key,Op='Multiply',Inputs=[prev,base])]);graph['Outputs'][key]=key
    check(len(nodes)<=32,'节点超过 32 条，请简化后转换，或用 convert_material_nodes.py 走常量折叠')
    return graph,notes,sorted(set(objects)-{n['Id'] for n in nodes})


def glass_look(side,slot,glass):
    # 同一张 UV 噪声驱动透射和粗糙度，时间取自模型预览时钟。
    nodes=[]
    def add(id,op,*args):nodes.append(dict(id=id,op=op,args=args))
    add('t','time');add('x','u');add('y','v');add('u6','multiply','x',6);add('v6','multiply','y',6)
    add('slide','multiply','t',.64);add('x1','add','u6','slide');add('ripples','noise','x1','v6')
    add('frost','mix',.055,.43,'ripples');add('light','mix',.56,1,'ripples');add('edge','rim');add('rimLight','pow','edge',3)
    finish=dict(metallic=0,glass={**glass,'transmissionNode':'light'},roughNode='frost',glowNode='rimLight',glowColor=[.14,.46,.76])
    return dict(format='prismweave.look',version=4,nodes=nodes,layers=[dict(material=slot,side=side,finish=finish)])
