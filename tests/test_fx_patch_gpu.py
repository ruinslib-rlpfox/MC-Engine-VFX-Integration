"""离屏执行游戏的片元着色器和 Java 写出的程序；测试不依赖 Minecraft 客户端。"""
from pathlib import Path
from PIL import Image,ImageDraw,ImageFont
import math,struct,sys,moderngl

ctx=moderngl.create_standalone_context(backend='egl',require=330,libegl='libEGL.so.1',libgl='libGL.so.1')
root=Path('src/main/resources/assets/prismweave/shaders')
folder=Path(sys.argv[1])
quad='''#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) out vec2 uv;
layout(location=1) out vec4 emission;
layout(location=2) out float relativeAge;
layout(location=3) out float particleEvent;
layout(location=4) out float areaScale;
layout(location=6) flat out ivec2 atlasShift;
uniform float age;
uniform vec3 color;
void main(){uv=vec2((gl_VertexID<<1)&2,gl_VertexID&2)*2.-1.;gl_Position=vec4(uv,0,1);
emission=vec4(color,1);relativeAge=age;particleEvent=0;areaScale=1;atlasShift=ivec2(0);}
'''

def floats(*a):return struct.pack(f'{len(a)}f',*a)
def program(shader):return ctx.program(vertex_shader=quad,fragment_shader=(root/shader).read_text())
def bind(prog,name,index,data):
    assert prog[name].size==len(data),(name,prog[name].size,len(data));buf=ctx.buffer(data);buf.bind_to_uniform_block(index);prog[name].binding=index;return buf

sim=program('gpu_simulate.fsh');inputs=[ctx.texture((1,1),4,dtype='f4') for _ in range(6)]
for i,name in enumerate(('OldPosition','OldVelocity','OldEvent','OldLaunch','SourceEvent','SourceLaunch')):
    inputs[i].use(i);sim[name].value=i
outputs=[ctx.texture((1,1),4,dtype='f4') for _ in range(4)];fbo=ctx.framebuffer(outputs);fbo.use()
params=bind(sim,'Emitter',0,bytes(2688));draw=ctx.vertex_array(sim,[])
empty=((0,0,0,-1),(0,0,0,0),(0,0,0,-1),(0,0,0,0))
def step(old,send=empty,receive=0,trigger=4,reset=False,dt=1,noise=0,hit=False):
    c=bytearray(2688)
    def put(offset,*args):c[offset:offset+len(args)*4]=floats(*args)
    put(0,0,0,0,1,1/60,dt,reset,100, .5,0,0,0, 0,0,0,1)
    put(72,receive,.5);put(80,0,2,0,0);put(144,1,hit,0,1);put(160,.02,.6,0,0)
    put(1100,1);put(2636,noise,trigger,0,1,0)
    params.write(c)
    for tex,values in zip(inputs,old+send[2:]):tex.write(floats(*values))
    draw.render(vertices=3);return tuple(struct.unpack('4f',tex.read()) for tex in outputs)

def chain():
    a=step(empty,trigger=1,reset=True,dt=0);assert a[3]==(0,2,0,1)
    b=step(empty,a,1,reset=True,dt=0);assert b[1][1]==3 and b[0][3]==0
    assert step(empty,a,4,reset=True,dt=0)[0][3]<0
    c=empty
    for i in range(1,33):
        a=step(a,trigger=1);b=step(b,a,1);c=step(c,b,4)
        if i==1:assert a[3][3]<=0 and b[0][3]>0
        if i==30:assert b[3][3]==4 and abs(c[0][1]-1.5)<1e-4 and abs(c[1][1]-3.5)<1e-4
    assert int(c[1][3])>>18==4 and c[0][3]>0
    return a,b,c
assert chain()==chain()
hit=step(((0,.025,0,.1),(0,-2,0,0),*empty[2:]),trigger=2,hit=True)
assert hit[3]==(0,-2,0,2) and abs(hit[1][1]-1.2)<1e-5
assert abs(step(empty,hit,2,reset=True)[1][1]-1)<1e-5
assert step(empty,reset=True,noise=3)[1]!=step(empty,reset=True)[1]
print('真实模拟着色器：出生、碰撞、死亡、三级转发、速度继承、重置一致、扰动力通过')

p=program('niagara.fsh');N=192
identity=floats(*(int(i%5==0) for i in range(16)))
frame=bind(p,'PrismFrame',0,identity+bytes(64));projection=bind(p,'Projection',1,identity)
mat=bind(p,'ParticleMaterial',2,bytes(1120));light=bind(p,'ParticleLighting',3,bytes(64))
depth=ctx.texture((N,N),1,bytes(N*N*4),dtype='f4');depth.use(0);depth.use(1);p['Depth'].value=0;p['SpriteMap'].value=1
tex=ctx.texture((N,N),4,dtype='f4');view=ctx.framebuffer([tex]);view.use();vao=ctx.vertex_array(p,[])

def render(name,seconds,age,rgb):
    blob=(folder/(name+'.bin')).read_bytes();assert len(blob)==1152
    mat.write(blob[:-64]+bytes(16)+struct.pack('4i',N,N,0,0));light.write(blob[-64:]);light.write(floats(seconds,1),offset=8)
    p['age'].value=age;p['color'].value=rgb;view.clear();vao.render(vertices=3)
    data=list(struct.iter_unpack('4f',tex.read()));assert all(math.isfinite(k) for row in data for k in row)
    pix=bytearray();cover=0
    for r,g,b,a in data:
        assert 0<=a<=1;cover+=a
        for v,bg in zip((r,g,b),(.004,.009,.019)):
            lin=a*v+bg*(1-a);pix.append(round(255*(lin/(1+lin))**(1/2.2)))
    return bytes(pix),cover

sheet=Image.new('RGB',(4*N+16,5*(N+26)+14),'#101b2b');pen=ImageDraw.Draw(sheet);font=ImageFont.truetype(sys.argv[2],15)
for j,(name,title,color) in enumerate([('track0','蓝焰  /  流动与菲涅尔',(.14,1.4,2.8)),('track1','冰晶  /  玻璃与溶解',(.45,2.1,3.8)),('track2','余烬  /  双色噪声',(4,1.2,.21)),('glass','潮汐玻璃  /  菱形反光',(2,2,2)),('slash','弦月剑光  /  抛物线弧刃',(2,2,2))]):
    y=j*(N+26)+5;pen.text((10,y),title,font=font,fill='#76e7d5');frames=[];coverage=[]
    for i,t in enumerate((0,.23,.47,.72)):
        raw,c=render(name,t,(.08,.37,.56,.84)[i],color);frames.append(raw);coverage.append(c)
        sheet.paste(Image.frombytes('RGB',(N,N),raw).transpose(Image.Transpose.FLIP_TOP_BOTTOM),(5+i*(N+2),y+22))
    assert frames[0]!=frames[1] and frames[0]==render(name,0,.08,color)[0]
    if name=='track1':assert coverage[0]>coverage[-1]*2
    print(name,'覆盖量',list(map(round,coverage)))
sheet.save(folder/'patch-materials.png')
