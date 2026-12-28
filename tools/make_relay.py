"""重建带双引擎动态材质的三级示例，不需要安装 UE 或 Unity。"""
import json,tempfile
from pathlib import Path
from prism_material import convert,parser,encode


def build(root):
    def read(file):return json.loads(file.read_text(encoding='utf-8'))
    def mat(folder,name):
        dest=folder/name
        convert(parser().parse_args([str(root/name),str(dest)]));return read(dest/'particle.fxmat.json')
    with tempfile.TemporaryDirectory() as d:
        a,b=[mat(Path(d),name) for name in ('energy.t3d','pulse.shadergraph')]
    ue=read(root/'unreal_emitter.json');u=read(root/'unity_emitter.json')
    ue['Modules'][0]['Inputs']['SpawnRate']=16
    ue['Modules'][1]['Inputs'].update(Lifetime=1.15,SpriteSize=32,Color=[.14,1.4,2.8,1])
    ue['Modules'][2]['Inputs'].update(Velocity=[0,0,250],UpSpeed=60)
    ue['Modules'][3]['Inputs']['Gravity']=[0,0,-320]
    u.update(startSize=.74,velocity=[0,.16,0],acceleration=[0,.2,0],startLifetime=.58,startColor=[.45,2.1,3.8,.92])
    c=dict(format='Prism.Particles/1',space='minecraft',seed=23,rate=24,lifetime=.7,radius=.02,spread=1.2,velocity=[0,.22,0],acceleration=[0,-1.5,0],drag=.21,size=.23,endScale=.14,spin=110,startColor=[4,1.2,.21,1],endColor=[1,.14,.1,0])
    def track(label,emitter,material,source,amounts,chain):
        links={k:k for k in ('SPAWN','SPEED','COLOR','NOISE')};prev='MATERIAL'
        for node in chain:links[node]=prev;prev=node
        links['MATERIAL']=prev
        patch=dict(wires=links,amounts=amounts,positions={},source=source,event='Death')
        return dict(name=label,emitter=emitter,material=material,start=0,duration=300,keys=[],mute=False,solo=False,patch=patch)
    tracks=[track('蓝焰上升',ue,a,-1,dict(NOISE=4.2,FLOW=1.4,RIM=3),['FLOW','RIM']),
            track('冰晶绽放',u,b,0,dict(NOISE=.5,GLASS=.74,DISSOLVE=.95,EVENT=.1),['GLASS','DISSOLVE']),
            track('余烬坠落',c,a,1,dict(NOISE=2.1,EVENT=.2),['RIM'])]
    for track,channel,values in zip(tracks,['RIM','GLASS','RIM'],[(.28,2,.28),(.4,1.4,.4),(2,.2,2)]):
        track['keys']=[dict(channel=channel,frame=f,value=v,ease='SMOOTH') for f,v in zip((0,150,299),values)]
    return dict(format='Prism.FxSequence/1',fps=60,length=300,loop=True,tracks=tracks)


if __name__=='__main__':
    root=Path(__file__).resolve().parent
    (root/'relay.fx.json').write_bytes(encode(build(root)))
