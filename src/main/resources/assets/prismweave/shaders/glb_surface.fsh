#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) in vec3 viewPos;
layout(location=1) in vec3 viewNormal;
layout(location=2) in vec2 uv;
layout(location=3) in vec4 tint;
layout(location=0) out vec4 fragColor;
#ifdef MESH_RECEIVER
layout(location=1) out vec4 receiver;
vec4 packReceiver(vec3 n,vec3 albedo) {
    vec2 oct=n.xy/max(1e-7,abs(n.x)+abs(n.y)+abs(n.z));
    if(n.z<0.0) oct=(1.0-abs(oct.yx))*mix(vec2(-1),vec2(1),greaterThanEqual(oct,vec2(0)));
    ivec3 rgb=ivec3(clamp(albedo,0.0,1.0)*vec3(31,63,31)+0.5);
    int code=(rgb.r<<11)|(rgb.g<<5)|rgb.b;
    return vec4(128.0+127.0*oct,float(code&255),float(code>>8))/255.0;
}
#endif
layout(std140) uniform PrismFrame { mat4 WorldToView; vec4 Sun; vec4 Aerial; vec4 Frame; vec4 Timing; };
layout(std140) uniform Surface {
    vec4 Base; vec4 Glow; vec4 Properties; vec4 Maps; vec4 Detail; vec4 Mapping[16]; vec4 Coat;
    vec4 Specular; vec4 SpecMaps; vec4 SpecMapping[4];
    vec4 Sheen; vec4 ClothMaps; vec4 ClothMapping[4];
    vec4 Grain; vec4 GrainMapping[2];
};
uniform sampler2D GrainMap;
// 负数保留素材本身的参数。每个槽独立上传，灯位已变换到相机空间。
layout(std140) uniform PreviewLook {
    vec4 Finish; // 金属度、粗糙度、拉丝强度、灯数
    vec4 Brush;  // 旋转余弦、正弦、覆盖旋转、发光倍率
    vec4 LampPosition[4]; // xyz、半径
    vec4 LampColor[4];    // 线性颜色乘强度、遮挡开关
    vec4 LampCone[4];     // 出光方向、内半角余弦；点灯全零
    vec4 LampOuter;
    vec4 NodePorts;       // 金属度、粗糙度、附加发光、执行长度
    vec4 NodeGlow;
    vec4 NodeCode[16];
    vec4 Glass; // 透射率、折射率、近似厚度（格）、吸收强度
    vec4 GlassTint; // RGB 染色、色散强度
};
// 每个片元独立使用。编译端只允许读取已写入的前序值。
float registers[16];
float transmissionScale=1.0;
float nodeHash(vec2 q) {
    // 与粒子图使用同一套格点扰动，负坐标按有符号整数转换。
    uvec2 tile = uvec2(ivec2(q));
    uint seed = (tile.x * 3471832931u) ^ (tile.y * 1749137627u + 211721u);
    seed = (seed ^ (seed >> 13u)) * 2896415219u;
    seed = (seed ^ (seed >> 17u)) * 1317075343u;
    return float(seed >> 8u) / 16777216.0;
}
float nodeNoise(vec2 q) {
    vec2 i=floor(q),f=fract(q);f=f*f*(3.0-2.0*f);
    return mix(mix(nodeHash(i),nodeHash(i+vec2(1,0)),f.x),mix(nodeHash(i+vec2(0,1)),nodeHash(i+1.0),f.x),f.y);
}
float operand(float x) {
    if(x<32.0) return x;
    return registers[int(x)-32];
}
void materialNodes(inout vec2 mr,inout vec3 emission,vec3 n,vec3 eye) {
    for(int i=0;i<16;i++) {
        if(i>=int(NodePorts.w)) break;
        vec4 ins=NodeCode[i];
        int op=int(ins.x);
        float value=ins.y;
        if(op==1) value=uv.x;
        else if(op==2) value=uv.y;
        else if(op==3) value=1.0-clamp(dot(n,eye),0.0,1.0);
        else if(op==4) value=mr.x;
        else if(op==5) value=mr.y;
        else if(op==11) value=Timing.z;
        else if(op>=6) {
            float a=operand(ins.y),b=operand(ins.z);
            if(op==6) value=a+b;
            else if(op==7) value=a*b;
            else if(op==8) value=mix(a,b,clamp(operand(ins.w),0.0,1.0));
            else if(op==9) value=0.5-0.5*cos(6.2831853*a);
            else if(op==10) value=clamp(a,0.0,1.0);
            else if(op==12) value=abs(a);
            else if(op==13) value=min(a,b);
            else if(op==14) value=max(a,b);
            else if(op==15) value=pow(max(a,0.0),b);
            else if(op==16) value=fract(a);
            else if(op==17) value=nodeNoise(vec2(a,b));
        }
        registers[i]=clamp(value,-256.0,256.0);
    }
    if(NodePorts.x>0.0) mr.x=clamp(registers[int(NodePorts.x)-1],0.0,1.0);
    if(NodePorts.y>0.0) mr.y=clamp(registers[int(NodePorts.y)-1],0.0,1.0);
    if(NodeGlow.w>0.0) transmissionScale=clamp(registers[int(NodeGlow.w)-1],0.0,1.0);
    if(NodePorts.z>0.0) emission+=NodeGlow.rgb*clamp(registers[int(NodePorts.z)-1],0.0,8.0);
}
// 用邻近像素的法线变化量展宽过窄的高光，平整区域的粗糙度不变。
float filteredRoughness(vec3 n,float r) {
    vec3 dx=dFdx(n),dy=dFdy(n);
    float variance=min(0.045,0.12*(dot(dx,dx)+dot(dy,dy)));
    return sqrt(sqrt(min(1.0,r*r*r*r+variance)));
}
uniform sampler2D SheenMap;
uniform sampler2D SheenRoughMap;
vec2 clothCoord(int i) {
    vec4 m=ClothMapping[2*i];
    return mat2(m.xy,m.zw)*uv+ClothMapping[2*i+1].xy;
}
// 14³ 格，四格一组；坐标相对相机，避免远离世界原点时丢失小数位。
layout(std140) uniform LocalScene { vec4 GridOrigin; uvec4 Cells[686]; };
vec3 gridPos() { return GridOrigin.xyz+transpose(mat3(WorldToView))*viewPos; }
bool insideGrid(ivec3 p) { return all(greaterThanEqual(p,ivec3(0))) && all(lessThan(p,ivec3(14))); }
uint cellAt(ivec3 p) {
    int i=p.x+14*(p.y+14*p.z);
    return Cells[i/4][i%4];
}
vec2 brightness(uint cell) { return vec2(float(cell&15u),float((cell>>4u)&15u))/15.0; }
vec2 localLight(vec3 p) {
    vec3 q=clamp(p-0.5,vec3(0.0),vec3(12.999));
    ivec3 base=ivec3(q);
    vec3 t=fract(q);
    vec2 light=vec2(0.0);
    for(int i=0;i<8;i++) {
        ivec3 corner=ivec3(i&1,(i>>1)&1,i>>2);
        vec3 w=mix(1.0-t,t,vec3(corner));
        light+=w.x*w.y*w.z*brightness(cellAt(base+corner));
    }
    return light*light;
}
// 每次跨过最近的格面，取命中格的地图色和入射面外侧的亮度。
vec4 gridHit(vec3 origin,vec3 dir,float day,out vec3 faceN,out float distanceHit,out float gloss) {
    faceN=vec3(0); distanceHit=0.0; gloss=0.0;
    ivec3 p=ivec3(floor(origin));
    if(!insideGrid(p)) return vec4(0);
    vec3 delta=1.0/max(abs(dir),vec3(1e-6));
    ivec3 stepDir=ivec3(sign(dir));
    vec3 nextFace=mix(fract(origin),1.0-fract(origin),greaterThanEqual(dir,vec3(0)))*delta;
    for(int i=0;i<24;i++) {
        int a=nextFace.x<nextFace.y?0:1;
        if(nextFace.z<nextFace[a]) a=2;
        ivec3 prev=p;
        p[a]+=stepDir[a]; nextFace[a]+=delta[a];
        if(!insideGrid(p)) break;
        uint cell=cellAt(p);
        if((cell&4096u)==0u) continue;
        vec3 color=vec3(float(cell>>27u),float((cell>>21u)&63u),float((cell>>16u)&31u))/vec3(31,63,31);
        faceN[a]=-float(stepDir[a]);
        distanceHit=nextFace[a]-delta[a];
        gloss=float((cell>>13u)&7u)*0.1;
        vec2 light=brightness(cellAt(prev));
        float emit=float((cell>>8u)&15u)/15.0;
        vec3 sunTint=vec3(0.84,0.91,1.0)*(0.09+day)*light.x*light.x;
        vec3 lamps=vec3(1.0,0.66,0.34)*light.y*light.y;
        float face=a==1?(dir.y<0.0?1.0:0.55):a==0?0.85:0.72;
        return vec4(color*color*((0.035+sunTint+lamps)*face+emit*3.5),1);
    }
    return vec4(0);
}
vec4 traceGrid(vec3 p,vec3 dir,float day) {
    vec3 n; float t,g;
    return gridHit(p,dir,day,n,t,g);
}
// 分别测量六个相邻方块面到模型的距离，转角处仍保留环境光。
float contactLight(vec3 p,vec3 n) {
    ivec3 base=ivec3(floor(p));
    float blocked=0.0;
    for(int i=0;i<6;i++) {
        ivec3 axis=ivec3(0); axis[i/2]=(i%2==0?1:-1);
        ivec3 q=base+axis;
        if(!insideGrid(q) || (cellAt(q)&4096u)==0u) continue;
        float d=0.5-dot(fract(p)-0.5,vec3(axis));
        blocked+=smoothstep(-0.75,0.7,dot(n,vec3(axis)))*(1.0-smoothstep(0.0,0.32,d));
    }
    return 1.0-min(0.58,0.5*blocked);
}
// 在太阳圆盘中心和两圈偏移方向测遮挡。遮挡物越远，受光面的半影越宽。
float sunVisibility(vec3 p,vec3 sun,float day) {
    vec3 u=normalize(cross(sun,abs(sun.y)<0.95?vec3(0,1,0):vec3(1,0,0)));
    vec3 v=cross(sun,u);
    float shadow=traceGrid(p,sun,day).a*2.0;
    vec2 disk=vec2(1,0);
    for(int i=0;i<8;i++) {
        vec3 d=sun+(u*disk.x+v*disk.y)*(i%2==0?0.035:0.065);
        shadow+=traceGrid(p,d,day).a;
        disk=mat2(0.707107,0.707107,-0.707107,0.707107)*disk;
    }
    return 1.0-shadow*0.1;
}
layout(std140) uniform Projection { mat4 ProjMat; };
uniform sampler2D ScreenScene;
uniform sampler2D SunMap;
float modelVisibility(vec3 p,vec3 n) {
    // 缺图时绑定宽度为三的倍数的姿势表，绝不采样上一帧残留的阴影。
    if(any(notEqual(textureSize(SunMap,0),ivec2(512)))) return 1.0;
    float facing=abs(dot(n,Sun.xyz));
    float bias=0.012+0.034*(1.0-facing);
    p-=7.0;
    vec2 q=(vec2(dot(p.xy,vec2(Sun.y,-Sun.x)),p.z)/12.0+0.5)*512.0-0.5;
    if(any(lessThan(q,vec2(2))) || any(greaterThan(q,vec2(509)))) return 1.0;
    float receiver=dot(p,Sun.xyz),blocked=0.0;
    vec2 slope=vec2(dot(n.xy,vec2(Sun.y,-Sun.x)),n.z)/max(0.22,facing);
    slope*=sign(dot(n,Sun.xyz));
    for(int y=-1;y<=2;y++) for(int x=-1;x<=2;x++) {
        vec2 d=vec2(x,y)-fract(q);
        vec2 w=2.0-abs(d);
        float depth=texelFetch(SunMap,ivec2(floor(q))+ivec2(x,y),0).r;
        if(depth<=0.0) continue;
        float gap=(depth-0.5)*16.0-receiver+dot(d,slope)*(12.0/512.0);
        blocked+=w.x*w.y*smoothstep(bias,bias+0.023,gap);
    }
    return 1.0-blocked/16.0;
}
vec2 screenCoord(vec3 p) {
    vec4 clip=ProjMat*vec4(p,1);
    return clip.xy/clip.w*0.5+0.5;
}
// 冻结的背景含实体部件，深度为零代表天空。防止折射把前景方块拖到玻璃上。
vec3 behindGlass(vec2 st,vec3 fallback) {
    vec4 hit=textureLod(ScreenScene,st,0.0);
    vec2 edge=min(st,1.0-st);
    float trust=smoothstep(0.0,0.018,min(edge.x,edge.y));
    if(hit.a>0.0) trust*=smoothstep(-0.004,0.012,hit.a+viewPos.z);
    return mix(fallback,hit.rgb,trust);
}
vec3 glassSample(vec2 here,vec3 eye,vec3 normal,float ior,float travel,vec3 fallback) {
    vec3 ray=refract(-eye,normal,1.0/ior);
    vec3 exitPos=viewPos+ray*travel;
    vec2 st=exitPos.z< -0.05?screenCoord(exitPos):here;
    return behindGlass(st,fallback);
}
vec3 glassLight(vec3 eye,vec3 normal,float rough,bool nearView) {
    vec2 here=screenCoord(viewPos);
    vec3 straight=textureLod(ScreenScene,here,0.0).rgb;
    float baseIor=max(1.0,Glass.y), bend=GlassTint.w;
    float travel=Glass.z/max(0.25,-dot(refract(-eye,normal,1.0/baseIor),normal));
    // 以三段波长近似色散：红光偏折最少，蓝光偏折最多，强度上限由配方约束。
    vec3 eta=vec3(baseIor-bend,baseIor,baseIor+bend);
    vec3 light;
    if(bend>0.0001) {
        vec3 red=glassSample(here,eye,normal,eta.x,travel,straight);
        vec3 green=glassSample(here,eye,normal,eta.y,travel,straight);
        vec3 blue=glassSample(here,eye,normal,eta.z,travel,straight);
        light=vec3(red.r,green.g,blue.b);
    } else light=glassSample(here,eye,normal,baseIor,travel,straight);
    if(nearView && rough>0.12) {
        vec2 radius=vec2(1.0)/vec2(textureSize(ScreenScene,0))*min(16.0,rough*rough*30.0);
        vec3 sum=light*2.0;
        for(int i=0;i<8;i++) {
            float angle=float(i)*2.399963;
            vec2 offset=vec2(cos(angle),sin(angle))*sqrt((float(i)+1.0)/8.0)*radius;
            sum+=behindGlass(here+offset,light);
        }
        light=sum*0.1;
    }
    // Beer-Lambert 吸收：厚度越大或吸收越强，染色越明显但不会凭空增亮。
    vec3 tint=max(GlassTint.rgb,vec3(0.0001));
    vec3 absorb=exp(-Glass.www*travel);
    return light*pow(tint,vec3(travel))*absorb;
}
// 在命中点做亚像素重建；深度边界不串色，亮度压缩权重抑制孤立亮斑。
vec3 filterHit(vec2 st,vec4 tap,float spread,int quality) {
    ivec2 size=textureSize(ScreenScene,0);
    vec2 uv=st*vec2(size)-0.5;
    ivec2 center=ivec2(floor(uv+0.5));
    float stride=1.0+floor(spread*0.5);
    float range=0.028+0.009*tap.a+0.025*stride;
    float sharp=quality==1?1.1:0.56;
    vec3 sum=vec3(0.0); float total=0.0;
    int radius=quality==1?1:2;
    for(int y=-radius;y<=radius;y++) for(int x=-radius;x<=radius;x++) {
        ivec2 pos=clamp(center+ivec2(x,y)*int(stride),ivec2(0),size-1);
        vec4 s=texelFetch(ScreenScene,pos,0);
        if(s.a<=0.0) continue;
        vec2 delta=(vec2(pos)-uv)/stride;
        float dz=(s.a-tap.a)/range;
        float luma=max(0.0,dot(s.rgb,vec3(0.2126,0.7152,0.0722)));
        float w=exp2(-sharp*dot(delta,delta)-dz*dz)/(1.0+0.4*luma);
        sum+=s.rgb*w; total+=w;
    }
    return total>0.00001?sum/total:tap.rgb;
}
// 在视空间沿反射方向步进，跨过深度面后折半细化；拒绝前景轮廓产生的假相交。
vec4 traceScreen(vec3 n,vec3 dir,float rough) {
    vec3 origin=viewPos+0.025*n;
    float last=0.0;
    for(int i=1;i<=24;i++) {
        float t=float(i)*(0.045+0.018*float(i));
        vec3 p=origin+t*dir;
        if(p.z>=-0.08) break;
        vec2 st=screenCoord(p);
        if(any(lessThanEqual(st,vec2(0))) || any(greaterThanEqual(st,vec2(1)))) break;
        vec4 tap=textureLod(ScreenScene,st,0.0);
        if(tap.a>0.0 && -p.z>=tap.a) {
            for(int j=0;j<5;j++) {
                float mid=(last+t)*0.5;
                vec3 q=origin+mid*dir;
                vec2 test=screenCoord(q);
                vec4 hit=textureLod(ScreenScene,test,0.0);
                if(hit.a>0.0 && -q.z>=hit.a) { t=mid; st=test; tap=hit; }
                else last=mid;
            }
            float gap=-(origin.z+t*dir.z)-tap.a;
            float weight=1.0-smoothstep(0.04,0.16+0.004*tap.a,gap);
            vec2 edge=min(st,1.0-st);
            weight*=smoothstep(0.0,0.07,min(edge.x,edge.y))*(1.0-smoothstep(7.0,11.0,t));
            int quality=int(abs(GridOrigin.w))-1;
            if(quality>0) return vec4(filterHit(st,tap,min(12.0,rough*rough*t*12.0),quality),weight*(1.0-smoothstep(0.12,0.8,rough)));
            vec3 sum=tap.rgb*2.0;
            float total=2.0;
            vec2 radius=Frame.xy*(1.0+min(12.0,rough*rough*t*12.0));
            for(int j=0;j<4;j++) {
                vec2 d=vec2(j%2==0?1:-1,j<2?1:-1);
                vec4 s=textureLod(ScreenScene,st+radius*d,0.0);
                float w=1.0-smoothstep(0.05,0.35,abs(s.a-tap.a));
                sum+=w*s.rgb; total+=w;
            }
            return vec4(sum/total,weight*(1.0-smoothstep(0.12,0.8,rough)));
        }
        last=t;
    }
    return vec4(0);
}
// 解析环境光：反射方向转换到世界空间，粗糙度增大时展宽亮区并降低峰值。
vec3 environmentLight(vec3 direction,float rough,int mode,float day) {
    float blur=rough*rough;
    vec3 sky;
    if(mode==1) {
        float width=0.018+0.36*blur;
        float panel=max(dot(direction,normalize(vec3(0.75,0.48,-0.3))),0.0);
        float rim=max(dot(direction,normalize(vec3(-0.7,0.32,0.62))),0.0);
        sky=vec3(0.20+0.16*direction.y)+
            (vec3(5.2,4.4,3.6)*exp((panel-1.0)/width)+vec3(2.4,3.4,5.0)*exp((rim-1.0)/width))*0.018/width;
    } else {
        vec3 haze=Aerial.rgb*Aerial.rgb;
        vec3 top=mix(haze*0.42,vec3(0.30,0.55,0.95),day);
        sky=mix(haze,top,smoothstep(0.0,0.8,direction.y));
        sky=mix(haze*0.18+vec3(0.09,0.075,0.06)*day,sky,smoothstep(-0.07-0.5*blur,0.06+0.5*blur,direction.y));
        float width=0.003+0.28*blur;
        sky+=vec3(1.0,0.86,0.65)*day*0.065/width*exp((min(dot(direction,Sun.xyz),1.0)-1.0)/width);
    }
    return mix(sky,mode==1?vec3(0.31):Aerial.rgb*Aerial.rgb*0.52,blur*0.8);
}
vec3 reflectionLight(vec3 n,vec3 eye,float r,vec3 f0,float f90,int mode,float day) {
    if(mode==2 || ClothMaps.w==0.0) return vec3(0);
    vec3 dir=transpose(mat3(WorldToView))*reflect(-eye,n);
    float nv=clamp(dot(n,eye),0.0,1.0);
    vec3 fresnel=mix(f0,max(f0,vec3(f90*(1.0-r))),pow(1.0-nv,5.0));
    vec3 light=environmentLight(dir,r,mode,day);
    vec4 screenHit=vec4(0);
    if(mode==4 && r<0.8) screenHit=traceScreen(n,reflect(-eye,n),r);
    if(mode>=3 && GridOrigin.w>0.5) {
        vec3 p=gridPos();
        float skyScale=1.0;
        if(insideGrid(ivec3(floor(p)))) {
            vec2 local=brightness(cellAt(ivec3(floor(p))));
            skyScale=0.06+0.94*local.x+0.22*local.y;
        }
        light=mix(light*skyScale,screenHit.rgb,screenHit.a);
        // 首跳用屏幕细节；后续跳按命中面反射，逐跳分配剩余能量。
        int limit=1+int(mod(fract(GridOrigin.w)*8.0,4.0));
        float remain=1.0;
        vec3 result=vec3(0);
        for(int i=0;i<3;i++) {
            vec3 faceN; float t,gloss;
            vec4 hit=gridHit(p,dir,day,faceN,t,gloss);
            if(hit.a==0.0) {
                result+=remain*(i==0?light:environmentLight(dir,r,mode,day)*skyScale);
                break;
            }
            vec3 sampleColor=i==0?mix(light,hit.rgb,(1.0-screenHit.a)*(1.0-0.88*r*r)):hit.rgb;
            float carry=gloss*(1.0-r*r)*exp2(-0.09*t);
            if(i+1>=limit || remain*carry<0.018) carry=0.0;
            result+=remain*(1.0-carry)*sampleColor;
            if(carry==0.0) break;
            remain*=carry;
            p+=dir*t+faceN*0.002;
            dir=reflect(dir,faceN);
        }
        light=result;
    } else light=mix(light,screenHit.rgb,screenHit.a);
    return light*fresnel*(1.0-0.58*r*r)*ClothMaps.w;
}
uniform sampler2D SpecularMap;
uniform sampler2D SpecularColorMap;
vec2 specCoord(int i) {
    vec4 m=SpecMapping[2*i];
    return mat2(m.xy,m.zw)*uv+SpecMapping[2*i+1].xy;
}
layout(location=4) flat in float materialTier;
uniform sampler2D CoatMap;
uniform sampler2D CoatRoughMap;
uniform sampler2D CoatNormalMap;
uniform sampler2D NormalMap;
uniform sampler2D OcclusionMap;
vec2 coord(int i) {
    vec4 m=Mapping[2*i];
    return mat2(m.xy,m.zw)*uv+Mapping[2*i+1].xy;
}
// 从变形后的三角形重建切线，镜像 UV 保留手性，退化面沿用几何法线。
vec3 mappedNormal(vec3 n,vec2 st,vec3 sampleRGB,float strength) {
    vec3 local=sampleRGB*2.0-1.0;
    local.xy*=strength*vec2(1.0,Detail.y);
    vec3 px=dFdx(viewPos),py=dFdy(viewPos);
    vec2 dx=dFdx(st),dy=dFdy(st);
    float det=dx.x*dy.y-dy.x*dx.y;
    vec3 t=(px*dy.y-py*dx.y)*sign(det);
    vec3 b=(py*dx.x-px*dy.x)*sign(det);
    t-=n*dot(t,n);
    if(dot(t,t)<1e-24 || dot(local,local)<1e-8) return n;
    t=normalize(t);
    vec3 bitangent=cross(n,t);
    if(dot(bitangent,b)<0.0) bitangent=-bitangent;
    return normalize(mat3(t,bitangent,n)*local);
}
uniform sampler2D BaseMap;
uniform sampler2D MetalMap;
uniform sampler2D GlowMap;
vec3 linearColor(vec3 c) {
    return mix(c/12.92,pow((c+0.055)/1.055,vec3(2.4)),greaterThan(c,vec3(0.04045)));
}
// 每个动作占 7 位：低两位为外观，其余五位为随动作进度和混合权重变化的强度。
vec3 cueWeights(int cue) {
    int style=cue&3;
    return vec3(style==1?1.0:0.0,style==2?1.0:0.0,style==3?1.0:0.0)*(float(cue>>2)/31.0);
}
// 跟随蒙皮重建第一套 UV 的切线，保留镜像方向；无有效方向时用各向同性高光。
vec4 brushAxis(vec3 n) {
    vec2 dx=dFdx(uv),dy=dFdy(uv);
    vec3 px=dFdx(viewPos),py=dFdy(viewPos);
    float det=dx.x*dy.y-dy.x*dx.y;
    vec3 t=(px*dy.y-py*dx.y)*sign(det);
    vec3 b=(py*dx.x-px*dy.x)*sign(det);
    t-=n*dot(n,t);
    if(dot(t,t)<1e-24) return vec4(0);
    t=normalize(t);
    vec3 bitangent=cross(n,t);
    if(dot(bitangent,b)<0.0) bitangent=-bitangent;
    vec2 axis=Brush.z>0.5?Brush.xy:Grain.yz;
    float strength=Finish.z>=0.0?Finish.z:Grain.x;
    if(Grain.w>0.5) {
        vec4 m=GrainMapping[0];
        vec3 sampleRGB=texture(GrainMap,mat2(m.xy,m.zw)*uv+GrainMapping[1].xy).rgb;
        vec2 dir=sampleRGB.rg*2.0-1.0;
        if(dot(dir,dir)>0.0001) axis=mat2(axis,vec2(-axis.y,axis.x))*normalize(dir);
        strength*=sampleRGB.b;
    }
    return vec4(t*axis.x+bitangent*axis.y,strength);
}
// 与原高光共用可见性近似，只沿切线展宽 GGX 分布。强度为零走原公式。
float highlight(vec3 n,vec3 h,vec4 grain,float r,float nl,float nv) {
    float nh=clamp(dot(n,h),0.0,1.0), a2=r*r*r*r;
    float d=nh*nh*(a2-1.0)+1.0;
    float k=(r+1.0)*(r+1.0)*0.125;
    float g=4.0*mix(nl,1.0,k)*mix(nv,1.0,k);
    if(grain.w<=0.0) return a2/max(1e-7,d*d*g);
    float ay=r*r, ax=mix(ay,1.0,grain.w*grain.w);
    vec3 v=vec3(dot(h,grain.xyz)/ax,dot(h,cross(n,grain.xyz))/ay,nh);
    float term=dot(v,v);
    return 1.0/max(1e-6,ax*ay*term*term*g);
}
// 只对预览表面求值，范围外及背光片元跳过；遮挡仅查到灯心，不计灯后的墙。
vec3 lampLight(vec3 n,vec3 eye,vec4 grain,float r,vec3 base,float metal,vec3 dielectric,
               vec3 f0,float f90,float weight,vec3 coatN,float coat,float coatR,bool nearView,int env) {
    vec3 result=vec3(0);
    for(int i=0;i<4;i++) {
        if(i>=int(Finish.w)) break;
        vec3 delta=LampPosition[i].xyz-viewPos;
        float dist2=dot(delta,delta), range=LampPosition[i].w;
        if(dist2<1e-6 || dist2>=range*range) continue;
        vec3 l=delta*inversesqrt(dist2);
        float beam=1.0;
        if(LampCone[i].w>0.0) {
            float facing=dot(-l,LampCone[i].xyz);
            beam=smoothstep(LampOuter[i],LampCone[i].w,facing);
        }
        if(beam<=0.0 || !any(greaterThan(LampColor[i].rgb,vec3(0)))) continue;
        float nl=max(dot(n,l),0.0), cl=max(dot(coatN,l),0.0);
        if(nl<=0.0 && coat*cl<=0.0) continue;
        if(nearView && env>=3 && GridOrigin.w>0.5 && LampColor[i].w>0.5) {
            vec3 face; float t,gloss;
            vec4 hit=gridHit(gridPos(),transpose(mat3(WorldToView))*l,0.0,face,t,gloss);
            if(hit.a>0.0 && t*t<dist2) continue;
        }
        float q=dist2/(range*range), falloff=(1.0-q*q);
        vec3 radiance=LampColor[i].rgb*(beam*falloff*falloff/(1.0+dist2));
        vec3 h=normalize(eye+l+vec3(0,0,1e-7));
        float edge=pow(1.0-clamp(dot(eye,h),0.0,1.0),5.0);
        vec3 f=mix(f0,vec3(f90),edge);
        vec3 diff=base*(1.0-metal)*(1.0-weight*mix(dielectric,vec3(1),edge));
        vec3 spec=f*highlight(n,h,grain,r,nl,max(dot(n,eye),0.001));
        vec3 light=(diff+min(spec,vec3(16)))*nl;
        if(coat>0.0) {
            float cf=coat*(0.04+0.96*edge);
            float cs=highlight(coatN,h,vec4(0),clamp(coatR,0.09,1.0),cl,max(dot(coatN,eye),0.001));
            light=light*(1.0-cf)+vec3(min(cf*cs,16.0)*cl);
        }
        result+=light*radiance;
    }
    return result;
}
void main() {
    vec4 texel=Maps.x>0.5?texture(BaseMap,coord(0)):vec4(1);
    vec3 base=Base.rgb*tint.rgb*tint.rgb*linearColor(texel.rgb);
    float fog=smoothstep(26.0,128.0,length(viewPos))*0.72;
    int flags=int(materialTier), channel=(flags/4)%16, env=(flags&511)/64;
    vec3 weights=min(vec3(1.0),cueWeights((flags>>9)&127)+cueWeights(flags>>16));
    vec3 energy=vec3(0.06,0.64,1.0)*weights.x+vec3(1.0,0.24,0.035)*weights.y;
    vec3 pulse=energy*(0.3+base*0.9);
    base=base*(1.0-0.45*(weights.x+weights.y))+energy*0.45;
    base=mix(base,vec3(0.58,0.68,0.78)*(0.35+base*0.65),weights.z);
    if(Glow.w>0.5 && channel==0) {
        if(texel.a*Base.a*tint.a<Properties.z) discard;
        fragColor=vec4(mix(base+pulse,Aerial.rgb*Aerial.rgb,fog),1);
#ifdef MESH_RECEIVER
        receiver=vec4(0);
#endif
        return;
    }
    float tier=mod(materialTier,4.0);
    bool nearView=tier<0.5, farView=tier>1.5;
    vec4 mask=Maps.y>0.5 && !farView?texture(MetalMap,coord(1)):vec4(1);
    vec2 mr=Properties.xy*(Maps.y>0.5 && !farView && Maps.w>=2.0?vec2(mask.r,1.0-mask.a):mask.bg);
    float occ=Detail.z==2.0 && !farView?texture(OcclusionMap,coord(4)).r:Detail.z==3.0?mask.g:Detail.z==1.0?mask.r:1.0;
    float ao=mix(1.0,occ,Detail.w);
    mr=mix(mr,Finish.xy,greaterThanEqual(Finish.xy,vec2(0)));
    mr=mix(mr,vec2(0.92,0.18),weights.z);
    vec3 emission=Brush.w*Glow.rgb*(Maps.z>0.5?linearColor(texture(GlowMap,coord(2)).rgb):vec3(1))+pulse;
    vec3 normal=normalize(viewNormal+vec3(0,0,1e-7));
    vec3 eye=normalize(-viewPos);
    if(dot(normal,eye)<0.0) normal=-normal;
    vec3 coatN=normal;
    vec3 surfaceN=transpose(mat3(WorldToView))*normal;
    // 强度来自线性 A，颜色来自 sRGB。共图且坐标一致时只取一个样本。
    vec4 specular=Specular;
    vec4 cloth=Sheen;
    if(nearView && (channel==0 || channel>=12)) {
        vec4 yarn=ClothMaps.x>0.5?texture(SheenMap,clothCoord(0)):vec4(1);
        cloth.rgb*=linearColor(yarn.rgb);
        if(ClothMaps.y>0.5) cloth.a*=ClothMaps.z>0.5?yarn.a:texture(SheenRoughMap,clothCoord(1)).a;
    }
    if(!farView && (channel==0 || channel==7 || channel==8 || channel==11)) {
        vec4 weight=SpecMaps.x>0.5?texture(SpecularMap,specCoord(0)):vec4(1);
        specular.a*=weight.a;
        if(SpecMaps.y>0.5) specular.rgb*=linearColor(SpecMaps.z>0.5?weight.rgb:texture(SpecularColorMap,specCoord(1)).rgb);
    }
    float coat=nearView && (channel==0 || channel>=9)?Coat.x:0.0, coatR=Coat.y;
    if(nearView && Detail.x!=0.0) normal=mappedNormal(normal,coord(3),texture(NormalMap,coord(3)).rgb,Detail.x);
    if(coat>0.0 || channel==10) {
        if((int(Coat.w)&1)!=0) coat*=texture(CoatMap,coord(5)).r;
        if((int(Coat.w)&2)!=0) coatR*=texture(CoatRoughMap,coord(6)).g;
        if(Coat.z!=0.0) coatN=mappedNormal(coatN,coord(7),texture(CoatNormalMap,coord(7)).rgb,Coat.z);
    }
    vec4 grain=vec4(0);
    if(nearView && (channel==0 || channel==14 || channel==15) && (Finish.z>=0.0?Finish.z:Grain.x)>0.0)
        grain=brushAxis(normal);
    if(NodePorts.w>0.0 && Glow.w<0.5) materialNodes(mr,emission,normal,eye);
    float r=clamp(mr.y,0.09,1.0);
    // 导数在裁切前取，诊断通道仍显示节点写入的原始粗糙度。
    if(nearView && (channel==0 || channel==11 || channel==15)) {
        r=filteredRoughness(normal,r);
        if(coat>0.0) coatR=filteredRoughness(coatN,clamp(coatR,0.09,1.0));
    }
    if(texel.a*Base.a*tint.a<Properties.z) discard;
    // 诊断只显示解码后的材质数据，保留裁切，不叠加主光、雾或粒子投光。
    if(channel!=0 && channel!=11 && channel!=15) {
        vec3 value=channel==1?base:channel==2?vec3(mr.x):channel==3?vec3(mr.y):
                   channel==4?normal*0.5+0.5:channel==5?vec3(ao):channel==6?emission:
                   channel==7?vec3(specular.a):channel==8?specular.rgb:channel==9?vec3(coat):
                   channel==10?vec3(coatR):channel==12?cloth.rgb:channel==14?vec3(grain.w):vec3(cloth.a);
        fragColor=vec4(value,1.0);
#ifdef MESH_RECEIVER
        receiver=vec4(0);
#endif
        return;
    }
    float day=smoothstep(-0.08,0.22,Sun.y)*Sun.w;
    vec3 key=normalize(vec3(-0.4,0.75,0.52)+0.55*mat3(WorldToView)*Sun.xyz*day);
    vec3 fill=vec3(1.0), keyLight=vec3(0.82+0.48*day);
    if(!nearView && env==4) env=3;
    if(env>=3 && GridOrigin.w>0.5 && insideGrid(ivec3(floor(gridPos())))) {
        vec3 p=gridPos();
        vec2 energy=localLight(p);
        vec3 warm=vec3(1.0,0.69,0.39)*energy.y;
        fill=vec3(0.09)+vec3(0.77,0.88,1.0)*energy.x*(0.17+day)+warm*1.65;
        if(nearView && fract(GridOrigin.w)>=0.5) ao*=contactLight(p,surfaceN);
        float visible=day*energy.x;
        if(nearView && visible>0.01) visible*=env==4?sunVisibility(p,Sun.xyz,day):1.0-traceGrid(p,Sun.xyz,day).a;
        if(!farView && visible>0.01) visible*=modelVisibility(p,surfaceN);
        keyLight=vec3(1.0,0.93,0.83)*visible*1.2+warm*0.68+0.035;
        key=normalize(mat3(WorldToView)*mix(vec3(-0.4,0.78,0.4),Sun.xyz,visible));
    }
    vec3 halfDir=normalize(eye+key+vec3(0,0,1e-6));
    float nl=max(dot(normal,key),0.0),nv=max(dot(normal,eye),0.001);
    float nh=clamp(dot(normal,halfDir),0.0,1.0),vh=clamp(dot(eye,halfDir),0.0,1.0);
    // 绝缘体按折射率着色，掠射角也乘高光权重。金属分量由底色控制。
    float transmit=Glass.x*transmissionScale;
    float interfaceRatio=(Glass.y-1.0)/(Glass.y+1.0);
    vec3 dielectric=min(vec3(1),(transmit>0.0?interfaceRatio*interfaceRatio:Properties.w)*specular.rgb);
    if(transmit>0.0) mr.x=0.0; // 指定透射的区域按非金属处理，避免默认金属度吞掉透射。
    vec3 body=base*(1.0-transmit);
    float edge=pow(1.0-vh,5.0);
    vec3 fd=specular.a*mix(dielectric,vec3(1),edge);
    vec3 f=mix(fd,mix(base,vec3(1),edge),mr.x);
    vec3 spec=f*highlight(normal,halfDir,grain,r,nl,nv);
    vec3 diffuse=body*(1.0-mr.x)*(1.0-fd);
    vec3 f0=mix(specular.a*dielectric,base,mr.x);
    vec3 ambient=body*0.32*(1.0-mr.x)*(1.0-specular.a*dielectric);
    vec3 reflected=reflectionLight(normal,eye,r,f0,mix(specular.a,1.0,mr.x),env,day)*ao;
    vec3 rgb=ambient*ao*fill+(diffuse+min(spec,vec3(16)))*nl*keyLight;
    // Charlie 绒毛分布与 Neubelt 可见性近似，主要在掠射角可见。
    if(nearView && any(greaterThan(cloth.rgb,vec3(0)))) {
        float inv=1.0/max(0.025,cloth.a*cloth.a);
        float distribution=(2.0+inv)*pow(max(1.0-nh*nh,0.0),inv*0.5)*0.5;
        float sheen=distribution*nl/max(0.001,4.0*(nl+nv-nl*nv));
        float loss=max(max(cloth.r,cloth.g),cloth.b)*(0.12+0.35*pow(1.0-min(nv,1.0),3.0));
        rgb=rgb*(1.0-loss)+cloth.rgb*sheen*keyLight;
        reflected*=1.0-loss;
    }
    if(transmit>0.0) {
        vec3 fresnel=mix(f0,vec3(specular.a),pow(1.0-clamp(nv,0.0,1.0),5.0));
        rgb+=glassLight(eye,normal,r,nearView)*transmit*(1.0-fresnel);
    }
    rgb+=emission;
    if(coat>0.0) {
        float cr=clamp(coatR,0.09,1.0), ca2=cr*cr*cr*cr;
        float ch=clamp(dot(coatN,halfDir),0.0,1.0), cd=ch*ch*(ca2-1.0)+1.0;
        float cl=max(dot(coatN,key),0.0), cv=max(dot(coatN,eye),0.001);
        float ck=(cr+1.0)*(cr+1.0)*0.125;
        float cf=coat*(0.04+0.96*pow(1.0-vh,5.0));
        float cs=ca2/max(1e-7,4.0*cd*cd*mix(cl,1.0,ck)*mix(cv,1.0,ck));
        rgb=rgb*(1.0-cf)+vec3(min(cf*cs,16.0)*cl*keyLight);
        float cover=coat*(0.04+0.96*pow(1.0-min(cv,1.0),5.0));
        reflected=reflected*(1.0-cover)+coat*ao*reflectionLight(coatN,eye,cr,vec3(0.04),1.0,env,day);
    }
    vec3 lamps=vec3(0);
    if(!farView && Finish.w>0.0 && (channel==0 || channel==15) && Glow.w<0.5)
        lamps=lampLight(normal,eye,grain,r,body,mr.x,dielectric,f0,mix(specular.a,1.0,mr.x),specular.a,coatN,coat,coatR,nearView,env);
    if(channel==15) {
        fragColor=vec4(lamps,1);
#ifdef MESH_RECEIVER
        receiver=vec4(0);
#endif
        return;
    }
    rgb+=lamps;
    if(channel==11) {
        fragColor=vec4(Glow.w>0.5?vec3(0):reflected,1);
#ifdef MESH_RECEIVER
        receiver=vec4(0);
#endif
        return;
    }
    fragColor=vec4(mix(rgb+reflected,Aerial.rgb*Aerial.rgb,fog),1);
#ifdef MESH_RECEIVER
    receiver=packReceiver(normal,sqrt(body));
#endif
}
