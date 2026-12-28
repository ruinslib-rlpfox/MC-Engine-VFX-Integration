"""用现有星潮鳐转换两套 GLB 回归样例；并非编辑器实机导出。"""
import json, math, struct
from pathlib import Path

folder = Path('src/main/resources/assets/prismweave/meshes')
source = json.loads((folder/'manta.skin.json').read_text())

def make(unity):
    blob = bytearray()
    views, accessors = [], []
    def accessor(rows, kind, code='f', bounds=False):
        start=len(blob)
        for row in rows:
            blob.extend(struct.pack('<'+code*len(row),*row))
        views.append(dict(buffer=0,byteOffset=start,byteLength=len(blob)-start))
        blob.extend(bytes(-len(blob)%4))
        a=dict(bufferView=len(views)-1,componentType={'f':5126,'B':5121,'H':5123}[code],count=len(rows),type=kind)
        if bounds:
            a.update(min=list(map(min,zip(*rows))),max=list(map(max,zip(*rows))))
        if kind=='VEC4' and code=='H': a['normalized']=True
        accessors.append(a)
        return len(accessors)-1
    v=source['vertices']
    attrs=dict(POSITION=accessor([p[:3] for p in v],'VEC3',bounds=True),TEXCOORD_0=accessor([p[3:5] for p in v],'VEC2'))
    def color(p):
        r,g,b=[(n/255)**2 for n in bytes.fromhex(p[5])]
        return (r,g,b) if unity else (b,g*.65,r*.5)
    attrs['COLOR_0']=accessor([color(p) for p in v],'VEC3')
    attrs['JOINTS_0']=accessor([(p[6::2]+[0]*4)[:4] for p in v],'VEC4','B')
    weights=[(p[7::2]+[0]*4)[:4] for p in v]
    if unity: weights=[[round(x*65535) for x in row] for row in weights]
    attrs['WEIGHTS_0']=accessor(weights,'VEC4','H' if unity else 'f')
    parts=[]
    for j,ids in enumerate([source['indices'][:-120],source['indices'][-120:]]):
        parts.append(dict(attributes=attrs,indices=accessor([[i] for i in ids],'SCALAR','H'),material=j))
    nodes=[]; names={}; world=[]; matrices=[]
    for i,b in enumerate(source['bones']):
        names[b['name']]=i
        offset=b['offset']; pos=offset
        if 'parent' in b:
            parent=names[b['parent']]; nodes[parent].setdefault('children',[]).append(i)
            pos=[a+y for a,y in zip(offset,world[parent])]
        world.append(pos)
        nodes.append(dict(name=b['name'],translation=offset))
        x,y,z=pos
        matrices.append([1,0,0,0,0,1,0,0,0,0,1,0,-x,-y,-z,1])
    skin=dict(joints=list(range(len(nodes))),inverseBindMatrices=accessor(matrices,'MAT4'),skeleton=0)
    nodes.append(dict(mesh=0,skin=0))
    tilt=math.radians(16)
    nodes.append(dict(children=[0,len(nodes)-1],rotation=[math.sin(tilt),0,0,math.cos(tilt)]))
    animations=[]
    for name in (['glide','swim'] if unity else ['swim','glide']):
        channels=[]; samplers=[]
        for bone,keys in source['clips'][name]['tracks'].items():
            i=names[bone]; path='translation' if not i else 'rotation'
            values=[]
            for key in keys:
                if i:
                    a=math.radians(key[5]+key[6])/2
                    values.append([0,math.sin(a) if key[5] else 0,math.sin(a) if key[6] else 0,math.cos(a)])
                else: values.append(key[1:4])
            channels.append(dict(sampler=len(samplers),target=dict(node=i,path=path)))
            samplers.append(dict(input=accessor([[k[0]] for k in keys],'SCALAR',bounds=True),output=accessor(values,'VEC4' if i else 'VEC3')))
        animations.append(dict(name=name,channels=channels,samplers=samplers))
    main=dict(pbrMetallicRoughness=dict(metallicFactor=.08 if unity else .86,roughnessFactor=.72 if unity else .21))
    fin=dict(pbrMetallicRoughness=dict(metallicFactor=0,roughnessFactor=.5),emissiveFactor=[.01,.35,.65] if unity else [.75,.16,.01])
    doc=dict(asset=dict(version='2.0',generator='PrismWeave test fixture'),scene=0,scenes=[dict(nodes=[len(nodes)-1])],nodes=nodes,meshes=[dict(primitives=parts)],skins=[skin],materials=[main,fin],animations=animations,buffers=[dict(byteLength=len(blob))],bufferViews=views,accessors=accessors)
    # 左侧暖色清漆、右侧低强度冷高光，便于无外部文件时检查诊断通道。
    main['extensions']={'KHR_materials_specular':dict(specularFactor=.35 if unity else .9,
        specularColorFactor=[.45,.78,1] if unity else [1,.72,.36])}
    if not unity:
        main['extensions']['KHR_materials_clearcoat']=dict(clearcoatFactor=.75,clearcoatRoughnessFactor=.24)
    else:
        main['extensions']['KHR_materials_sheen']=dict(sheenColorFactor=[.16,.52,.95],sheenRoughnessFactor=.62)
    doc['extensionsUsed']=list(main['extensions'])
    meta=json.dumps(doc,separators=(',',':')).encode(); meta+=b' '*(-len(meta)%4)
    data=struct.pack('<4sIIII',b'glTF',2,28+len(meta)+len(blob),len(meta),0x4e4f534a)+meta+struct.pack('<II',len(blob),0x004e4942)+blob
    (folder/('unity.glb' if unity else 'unreal.glb')).write_bytes(data)

if __name__=='__main__':
    make(False); make(True)
