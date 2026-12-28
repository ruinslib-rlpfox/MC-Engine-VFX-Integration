"""生成示例星潮鳐的三角网格、骨骼和动作，不依赖游戏。"""
import json
from pathlib import Path

bones=[dict(name='body',offset=[0,0,0])]
vertices=[]
indices=[]

def v(x,y,z,color,*weights):
    vertices.append([round(x,5),round(y,5),round(z,5),round(.5+.5*x,5),round(.5-z,5), color,*weights])
    return len(vertices)-1

def strip(a,b):
    for i in range(len(a)-1): indices.extend([a[i],a[i+1],b[i], b[i],a[i+1],b[i+1]])

for s,name in [(-1,'left'),(1,'right')]:
    j=len(bones)
    bones.extend([dict(name=name,parent='body',offset=[s*.12,0,0]),dict(name=name+'Tip',parent=name,offset=[s*.38,0,-.04])])
    stations=[(0,.45,-.52,.12,[0,1]),(.13,.38,-.33,.085,[0,.6,j,.4]),(.3,.28,-.24,.06,[j,1]),
              (.5,.18,-.19,.038,[j,.6,j+1,.4]),(.72,.06,-.19,.018,[j+1,1]),(.94,-.11,-.22,.007,[j+1,1]),(1,-.2,-.23,.003,[j+1,1])]
    for side in [1,-1]:
        prev=None
        for i,(x,front,back,h,w) in enumerate(stations):
            colors=['b4fffd','25d7eb','2665ab','152654','638aea','72fff2'] if side==1 else ['71fbff','4eafdc','3078ac','308ab9','57e3f9','c8feff']
            if i==0: colors=['ffe2a4','fff5bc','63f9fe','25a4d7','327199','8cfafe']
            if i==5: colors=['fff5ba','41e3fd','69ceff','4054ac','9084ff','99f3ff']
            row=[v(s*x,side*h*k,front+(back-front)*f,col,*w) for f,k,col in zip([0,.085,.28,.65,.9,1],[0,.67,1,.68,.32,0],colors)]
            if prev: strip(prev,row)
            prev=row
    # 双侧头鳍，金色眼和背部斑纹
    a,b,c,d=[v(s*x,y,z,col,0,1) for x,y,z,col in [(.04,.015,.42,'2983b9'),(.14,0,.34,'2983b9'),(.18,.038,.56,'ffdc75'),(.1,.048,.43,'9cfcfd')]]
    indices.extend([a,b,d,d,b,c,a,d,c])
    for x,y,z,r,col,w in [(.105,.08,.295,.045,'ffce5d',[0,1]),(.255,.075,.105,.029,'b5ffff',[j,1]),(.325,.069,.056,.021,'d8ffff',[j,1]),(.39,.06,.012,.015,'a7fbff',[j,1])]:
        a,b,c,d=[v(s*(x+u*r),y,z+t*r,col,*w) for u,t in [(-1,0),(0,1),(1,0),(0,-1)]]
        indices.extend([a,b,c,c,d,a])
bones.extend([dict(name='tail',parent='body',offset=[0,0,-.32]),dict(name='fin',parent='tail',offset=[0,0,-.39])])
prev=None
for z,r,w in [(-.29,.065,[0,1]),(-.48,.032,[5,1]),(-.72,.015,[5,.4,6,.6]),(-.92,.011,[6,1]),(-1.05,.048,[6,1]),(-1.2,.002,[6,1])]:
    row=[v(r*x,r*y,z,'77fffc' if x==0 else '397cd9',*w) for x,y in [(-1,0),(0,1),(1,0),(0,-1),(-1,0)]]
    if prev:strip(prev,row)
    prev=row

def clip(duration,amount):
    tracks={}
    for name,axis,angles in [('left',6,[0,-34,0,29,0]),('right',6,[0,34,0,-29,0]),('leftTip',6,[21,-6,-27,4,21]),('rightTip',6,[-21,6,27,-4,-21]),('tail',5,[0,18,0,-18,0]),('fin',5,[-23,0,23,0,-23]),('body',2,[0,-.06,0,.06,0])]:
        track=[]
        for i,a in enumerate(angles):
            k=[duration*i/4,0,0,0,0,0,0]; k[axis]=round(a*amount,5); track.append(k)
        tracks[name]=track
    return dict(duration=duration,fps=40,tracks=tracks)

model=dict(format='Prism.Skin/1', bones=bones,vertices=vertices,indices=indices,clips={'swim':clip(1.6,1),'glide':clip(2.4,.2)})
path=Path('src/main/resources/assets/prismweave/meshes/manta.skin.json')
path.write_text(json.dumps(model,separators=(',',':')).replace('],[','],\n[')+'\n')
print(len(bones),'根骨骼',len(indices)//3,'个三角形')
