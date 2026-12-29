"""UE 材质节点复制文本（T3D 子集）→ Prism 粒子材质。只依赖 Python 3 标准库。"""
import argparse
import json
import math
from pathlib import Path
import re


NAME = r'MaterialExpression[A-Za-z0-9_]+_\d+'
ARITHMETIC = {
    'Add': ('A','B'), 'Multiply': ('A','B'), 'Subtract': ('A','B'), 'Divide': ('A','B'),
    'Min': ('A','B'), 'Max': ('A','B'), 'DotProduct': ('A','B'),
    'LinearInterpolate': ('A','B','Alpha'), 'Power': ('Base','Exponent'),
    'Sine': ('Input',), 'Abs': ('Input',), 'Saturate': ('Input',), 'OneMinus': ('Input',), 'Frac': ('Input',)
}


def expressions(text):
    # UE normally emits a declaration and a later Begin Object containing its properties.
    stack, objects = [], {}
    for raw in text.splitlines():
        line = raw.strip()
        if line.startswith('Begin Object'):
            match = re.search(r'\bName="?(' + NAME + r')(?="|\s|$)', line)
            key = match.group(1) if match else None
            stack.append(key)
            if key:
                objects.setdefault(key, {})
        elif line == 'End Object':
            if not stack:
                raise ValueError('多余的 End Object')
            stack.pop()
        elif stack and stack[-1] and '=' in line:
            field, value = line.split('=', 1)
            props = objects[stack[-1]]
            if field in props and props[field] != value:
                raise ValueError('节点名称冲突，请一次只复制同一张图：' + stack[-1])
            props[field] = value
    if stack or not objects:
        raise ValueError('缺少完整的 MaterialExpression 对象，请复制节点而不是截屏')
    return objects


def scalar(value):
    x = float(value)
    if not math.isfinite(x):
        raise ValueError('数值必须有限')
    return x


def vector(value, n):
    parts = dict(re.findall(r'([RGBA])=([^,)]+)', value))
    return [scalar(parts[c]) for c in 'RGBA'[:n]]


def pins(objects, direction):
    result = []
    for key, p in objects.items():
        if key.startswith('MaterialExpressionFunction' + direction + '_'):
            name = p.get(direction + 'Name', 'Result' if direction == 'Output' else '').strip('"')
            guid = p.get('Id', '').strip('"').lower()
            if not name or any(name == n or (guid and guid == g) for _, n, g in result):
                raise ValueError('函数端口为空或重复：' + name)
            result.append((int(p.get('SortPriority', 0)), name, guid))
    return sorted(result, key=lambda row: row[0])


def match_pin(entries, index, text, direction):
    # UE stores ExpressionInputId / ExpressionOutputId on the call, not the function's node name.
    guid = re.search(r'\b(?:Expression)?' + direction + r'Id="?([a-fA-F0-9-]+)', text)
    name = re.search(r'\b' + direction + r'Name="([^"\n]+)"', text)
    if guid or name:
        for _, n, g in entries:
            if (not guid or g == guid[1].lower()) and (not name or n == name[1]):
                return n
        raise ValueError('函数端口与定义不匹配：' + (guid or name)[1])
    if not 0 <= index < len(entries):
        raise ValueError(f'函数 {direction} 序号越界：{index}')
    return entries[index][1]


class FunctionImporter:
    def __init__(self, root):
        self.root = Path(root).resolve()
        self.definitions, self.interfaces, self.stack = {}, {}, []

    def load(self, value):
        match = re.fullmatch(r'(?:/Script/Engine\.)?MaterialFunction[\'\"]+(.+?)[\'\"]+', value.strip('"'))
        path = match[1] if match else value.strip('"\'')
        asset, _, obj = path.partition('.')
        if not re.fullmatch(r'(?:/[\w-]+)+', asset) or ('.' in path and obj != asset.rsplit('/',1)[1]):
            raise ValueError('不支持的 MaterialFunction 路径：' + value)
        if asset in self.stack or len(self.stack) >= 16:
            raise ValueError('递归调用或超过 16 层：' + ' → '.join(self.stack + [asset]))
        if asset in self.interfaces:
            return self.interfaces[asset]
        if len(self.definitions) + len(self.stack) >= 32:
            raise ValueError('最多导入 32 个函数')
        file = (self.root / (asset[1:] + '.txt')).resolve()
        if self.root not in file.parents or not file.is_file():
            raise ValueError(f'找不到函数 {asset}，请在函数目录提供 {asset[1:]}.txt')
        self.stack.append(asset)
        try:
            body = expressions(file.read_text(encoding='utf-8-sig'))
            graph = convert(body, function=True, importer=self)
            self.definitions[asset] = graph
            self.interfaces[asset] = (asset, pins(body,'Input'), pins(body,'Output'), graph)
            return self.interfaces[asset]
        except ValueError as exc:
            raise ValueError(f'{asset}：{exc}') from exc
        finally:
            self.stack.pop()


def convert(objects, emissive=None, opacity=None, function=False, importer=None):
    nodes, visiting, outputs = {}, set(), {}

    def put(key, op, **args):
        nodes[key] = dict(Id=key, Op=op, **args)
        return key

    def link(key, pin, props):
        expr = props.get(pin, '')
        if 'Expression=' not in expr:
            name = 'Const' + pin
            if name not in props:
                raise ValueError(f'{key}.{pin} 未连接，复制文本中也没有 {name}，请显式连接常量')
            return put(key + ':' + pin, 'Constant', Value=scalar(props[name]))
        refs = re.findall(NAME, expr.split('Expression=',1)[1].split(',',1)[0])
        if not refs:
            raise ValueError(f'{key}.{pin} 无法解析连接')
        idx = re.search(r'OutputIndex=(\d+)', expr)
        call = refs[-1].startswith('MaterialExpressionMaterialFunctionCall_')
        src = build(refs[-1], int(idx[1]) if call and idx else 0)
        if call:
            idx = None
        mask = ''.join(c for c in 'RGBA' if re.search('Mask' + c + r'=(?:1|True)\b', expr))
        if len(mask) == 1:
            return put(key + ':' + pin,mask,Inputs=[src])
        if mask not in ('','RGB','RGBA') or (idx and int(idx.group(1)) and not mask):
            raise ValueError(f'{key}.{pin} 不支持此输出通道，请显式选择一个通道')
        return src

    def build(key, index=0):
        node_id = key if index == 0 else f'{key}:output{index}'
        if node_id in nodes:
            return node_id
        if key in visiting or key not in objects:
            raise ValueError('缺少上游节点或出现循环：' + key)
        if len(visiting) >= 128:
            raise ValueError('节点嵌套过深')
        visiting.add(key)
        p = objects[key]
        op = key[len('MaterialExpression'):].rsplit('_',1)[0]
        try:
            if op == 'MaterialFunctionCall':
                if not importer:
                    raise ValueError('请用 --functions 指定函数文本根目录')
                asset, ins, outs, graph = importer.load(p['MaterialFunction'])
                output = match_pin(outs, index, p.get(f'FunctionOutputs({index})',''), 'Output')
                bindings = {}
                for pin, text in p.items():
                    entry = re.fullmatch(r'FunctionInputs\((\d+)\)', pin)
                    if not entry or 'Expression=' not in text or 'Expression=None' in text:
                        continue
                    name = match_pin(ins, int(entry[1]), text, 'Input')
                    if name in bindings:
                        raise ValueError('重复连接函数输入：' + name)
                    bindings[name] = link(key, pin, p)
                for n in graph['Nodes']:
                    if n['Op'] == 'FunctionInput' and 'Default' not in n and n['Name'] not in bindings:
                        raise ValueError(f"{asset} 缺少输入：{n['Name']}")
                put(node_id, 'FunctionCall', Function=asset, Inputs=bindings, Output=output)
            elif function and op == 'FunctionInput':
                args = {'Name': p['InputName'].strip('"')}
                kind = p.get('InputType','FunctionInput_Vector3').split('_')[-1]
                sizes = {'Scalar':1, 'Vector2':2, 'Vector3':3, 'Vector4':4}
                if kind not in sizes:
                    raise ValueError('不支持函数输入类型：' + kind)
                if p.get('bUsePreviewValueAsDefault') == 'True':
                    if 'Expression=' in p.get('Preview',''):
                        raise ValueError('暂不支持预览连线作为默认输入')
                    parts = dict(re.findall(r'([XYZW])=([^,)]+)', p.get('PreviewValue','')))
                    value = [scalar(parts.get(c,0)) for c in 'XYZW'[:sizes[kind]]]
                    args['Default'] = value[0] if len(value)==1 else value
                put(key,op,**args)
            elif function and op == 'FunctionOutput':
                put(key,op,Input=link(key,'A',p))
            elif op in ('Panner','Fresnel','Noise','SmoothStep','Step','Cosine'):
                def optional(pin,default):
                    if 'Expression=' in p.get(pin,'') and 'Expression=None' not in p[pin]:return link(key,pin,p)
                    if isinstance(default,str):return put(key+':'+pin,default)
                    return put(key+':'+pin,'Constant',Value=default)
                if op=='Panner':
                    if int(p.get('ConstCoordinate',0)):raise ValueError('Panner 仅支持 UV0')
                    uv=optional('Coordinate','TextureCoordinate');time=optional('Time','Time')
                    speed=optional('Speed',[scalar(p.get(k,0)) for k in ('SpeedX','SpeedY')])
                    frac=p.get('bFractionalPart')=='True'
                    src=put(key+':pan' if frac else key,op,Inputs=[uv,time,speed])
                    if frac:put(key,'Frac',Inputs=[src])
                elif op=='Fresnel':
                    if 'Expression=' in p.get('Normal',''):raise ValueError('菲涅尔暂不接自定义法线')
                    put(key,op,Inputs=[optional('ExponentIn',scalar(p.get('Exponent',5))),optional('BaseReflectFractionIn',scalar(p.get('BaseReflectFraction',.04)))])
                elif op=='Noise':
                    if 'Expression=' in p.get('FilterWidth','') or 'Expression=' not in p.get('Position',''):raise ValueError('Noise 需要显式 UV 位置，不支持三维世界坐标与滤波输入')
                    field=put(key+':field',op,Inputs=[link(key,'Position',p),put(key+':scale','Constant',Value=scalar(p.get('Scale',1)))])
                    put(key,'LinearInterpolate',Inputs=[optional('Low',scalar(p.get('OutputMin',-1))),optional('High',scalar(p.get('OutputMax',1))),field])
                elif op=='Step':put(key,op,Inputs=[optional('Y',scalar(p.get('ConstY',0))),optional('X',scalar(p.get('ConstX',1)))])
                elif op=='SmoothStep':put(key,op,Inputs=[optional('Min',scalar(p.get('ConstMin',0))),optional('Max',scalar(p.get('ConstMax',1))),link(key,'Value',p)])
                else:
                    period=scalar(p.get('Period',1))
                    if period<=0:raise ValueError('余弦周期必须为正')
                    factor=put(key+':scale','Constant',Value=math.tau/period)
                    put(key,'CosRadians',Inputs=[put(key+':phase','Multiply',Inputs=[link(key,'Input',p),factor])])
            elif op in ('Time','ParticleColor','ParticleRelativeTime','TextureCoordinate'):
                if op == 'TextureCoordinate' and (int(p.get('CoordinateIndex',0)) or any(scalar(p.get(k,1)) != 1 for k in ('UTiling','VTiling'))):
                    raise ValueError('仅支持原始 UV0，请用 Multiply 设置平铺')
                if op == 'Time' and p.get('bOverride_Period') == 'True':
                    raise ValueError('不支持自定义时间周期')
                put(key,op)
            elif op == 'Constant':
                put(key,op,Value=scalar(p.get('R',0)))
            elif op in ('Constant2Vector','Constant3Vector','Constant4Vector'):
                value = [scalar(p.get(k,0)) for k in 'RG'] if op == 'Constant2Vector' else vector(p['Constant'],int(op[8]))
                put(key,'Constant',Value=value)
            elif op in ('VectorParameter','ScalarParameter'):
                args = {'Name':p['ParameterName'].strip('"')}
                if 'DefaultValue' in p:
                    args['Default'] = scalar(p['DefaultValue']) if op == 'ScalarParameter' else vector(p['DefaultValue'],4)
                put(key,op,**args)
            elif op == 'ComponentMask':
                channels = [c for c in 'RGBA' if p.get(c) == 'True']
                if len(channels) != 1:
                    raise ValueError('只支持单通道 ComponentMask')
                put(key,channels[0],Inputs=[link(key,'Input',p)])
            elif op in ARITHMETIC:
                if op == 'Sine' and scalar(p.get('Period',1)) != 1:
                    raise ValueError('只支持周期为 1 的 Sine')
                put(key,op,Inputs=[link(key,pin,p) for pin in ARITHMETIC[op]])
            else:
                raise ValueError('不支持的表达式：' + op)
        except KeyError as error:
            raise ValueError(f'{key} 缺少属性 {error}') from error
        visiting.remove(key)
        return node_id

    if function:
        for key in objects:
            if key.startswith('MaterialExpressionFunctionInput_'):
                build(key)
        if emissive or opacity:
            raise ValueError('导出函数时请直接复制 FunctionOutput 节点，不指定材质输出')
        for key, props in objects.items():
            if key.startswith('MaterialExpressionFunctionOutput_'):
                name = props.get('OutputName','Result').strip('"')
                if not name or name in outputs:
                    raise ValueError('函数输出为空或重名：' + name)
                outputs[name] = build(key)
    def terminal(value):
        key, sep, index = value.partition(':')
        if sep and (not key.startswith('MaterialExpressionMaterialFunctionCall_') or not index.isdecimal()):
            raise ValueError('仅函数调用可指定非负输出编号：' + value)
        return build(key, int(index) if sep else 0)

    if emissive:
        outputs['EmissiveColor'] = terminal(emissive)
    if opacity:
        outputs['Opacity'] = terminal(opacity)
    if not outputs or len(nodes) > 128:
        raise ValueError('需要至少一个输出，最多 128 个节点')
    return dict(Nodes=list(nodes.values()),Outputs=outputs)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('clipboard',type=Path,help='复制的材质节点文本，UTF-8 编码')
    cli.add_argument('--emissive',help='连接到自发光的节点名')
    cli.add_argument('--opacity',help='连接到透明度的节点名，取红色通道')
    cli.add_argument('--instance',type=Path,help='要合并的材质实例 JSON')
    cli.add_argument('--function',help='将复制的函数图以此名称添加到已有材质图')
    cli.add_argument('--functions', type=Path, help='函数复制文本根目录，例如其中有 Game/FX/MF_Gain.txt')
    cli.add_argument('-o','--output',type=Path,help='新建的材质文件；省略时只列出节点名')
    args = cli.parse_args()
    objects = expressions(args.clipboard.read_text(encoding='utf-8-sig'))
    if not args.output:
        print(*objects,sep='\n')
        return
    data = json.loads(args.instance.read_text(encoding='utf-8-sig')) if args.instance else {'Properties':{}}
    props = data.get('Properties',data)
    importer = FunctionImporter(args.functions) if args.functions else None
    if args.function:
        if 'Graph' not in props:
            raise ValueError('请用 --instance 提供已有 Graph 的材质，再手工连入函数调用')
        library = props['Graph'].setdefault('Functions',{})
        if args.function in library:
            raise ValueError('函数重名：' + args.function)
        library[args.function] = convert(objects,args.emissive,args.opacity,function=True,importer=importer)
    else:
        props['Graph'] = convert(objects,args.emissive,args.opacity,importer=importer)
    if importer and importer.definitions:
        library = props['Graph'].setdefault('Functions',{})
        for name, definition in importer.definitions.items():
            if library.setdefault(name, definition) != definition:
                raise ValueError('函数与已有定义冲突：' + name)
        if len(library) > 32:
            raise ValueError('合并后超过 32 个函数')
    with args.output.open('x',encoding='utf-8') as f:
        json.dump(data,f,ensure_ascii=False,allow_nan=False,indent=2)
    print('已写入',args.output)


if __name__ == '__main__':
    try:
        main()
    except (ValueError,OSError) as exc:
        raise SystemExit(str(exc))
