#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) in vec2 texCoord;
layout(location=0) out vec4 fragColor;
#ifndef MOON_AIR
uniform sampler2D Canvas;
uniform sampler2D MoonAir;
#endif
uniform sampler2D WorldDepth;
uniform sampler2D SourceBlocks;
uniform sampler2D MoonDepth;
layout(std140) uniform WarpData {
    vec4 Fields[6]; // 像素中心、半径、正视线深度，近场在先
    vec4 Dynamics[6]; // 类型、相位、局部强度、方向；神域使用爆发、可见度、月食
    vec4 Volume[6]; // 空间半径、波峰距离、演出时间、透镜像素半径
    vec4 Control;   // 有效场数、折射强度、体积光强度、移动端预算
    vec4 Lens;      // 投影深度系数、深度范围、最大偏移像素
    vec4 Pixel;     // 当前帧深度抖动、像素大小
    vec4 Rays;      // 光轴像素、两个方向的焦距倒数
    vec4 Wells[6];  // 各月轮的观察空间坐标（向前为正）和引力
    vec4 Sky;       // 世界竖直方向、体积采样上限
    vec4 WorldX;
    vec4 WorldZ;    // 世界 Z 轴、最远光雾边界
    vec4 Shadows[6]; // 世界空间月轮相对上次阴影采样的位移、槽号加一
    vec4 Reach[6];
};
vec3 worldDir(vec3 p) { return vec3(dot(p,WorldX.xyz),dot(p,Sky.xyz),dot(p,WorldZ.xyz)); }
// 表面与空气共用同一组玻璃层。每层由入射面、盒内行程、入射距离及染料色决定。
vec3 glassTap(ivec2 cell,int size,float z,int layers) {
    vec3 gain=vec3(1);
    for(int j=0;j<4;j++) {
        if(j>=layers) break;
        cell.y+=size;
        int code=int(texelFetch(MoonDepth,cell,0).r);
        float path=min(z-float(code&8191)/256.,float((code>>13)&511)/256.);
        if(code==0 || path<=0.) break;
        cell.y+=size;
        int rgb=int(texelFetch(MoonDepth,cell,0).r);
        vec3 dye=vec3((rgb>>16)&255,(rgb>>8)&255,rgb&255)/255.;
        vec3 tint=.09+.89*dye*dye;
        // 薄板保留基础染色，厚层提升吸收。光线尚未到达下一层时不提前染色。
        gain*=mix(vec3(1),tint,smoothstep(0.,.06,path))*mix(vec3(1),tint,.33*smoothstep(.18,1.,path));
    }
    return gain;
}
// 平板出射方向恢复。解析计算三色折射的横移，分量为红绿蓝，不用重复遍历图集。
void slabShift(ivec2 cell,vec2 uv,float z,int size,int layers,bool spectral,
               out vec3 dx,out vec3 dy,out vec3 pane) {
    float ray2=1.+dot(uv,uv);
    vec3 index=spectral?vec3(1.485,1.52,1.572):vec3(1.52);
    vec3 k=(index*index-1.)*ray2;
    dx=dy=pane=vec3(0);
    for(int j=0;j<4;j++) {
        if(j>=layers) break;
        int code=int(texelFetch(MoonDepth,cell+ivec2(0,(2*j+1)*size),0).r);
        float path=min(z-float(code&8191)/256.,float((code>>13)&511)/256.);
        if(code==0 || path<=0.) break;
        int axis=code>>22;
        float entry=float(code&8191)/256.;
        if(j==0) pane.xy=vec2(entry,float(axis));
        // 侧向入射时按实际穿过的法向厚度限制横移，避免擦边处产生大面积彩虹。
        float u=axis==2?1.:uv[axis];
        vec3 ratio=abs(u)*inversesqrt(u*u+k);
        vec3 delta=path*(1.-ratio);
        if(axis==2) { dx+=uv.x*delta; dy+=uv.y*delta; }
        else if(axis==0) dx-=uv.x*delta;
        else dy-=uv.y*delta;
        pane.z+=abs(u)*path*smoothstep(0.,.45,z-entry-path);
    }
    float scale=.5*float(size)/max(.08,z);
    dx=clamp(dx*scale,vec3(-7.68),vec3(7.68));
    dy=clamp(dy*scale,vec3(-7.68),vec3(7.68));
}
// 将彩玻视为有微小起伏的表面。三组波的曲率决定两条相邻光线的收缩量，
// 用二维面积变化的倒数估算聚光。限制奇点亮度，远处亚像素纹理逐渐淡出。
vec3 focusGlass(vec3 d,float depth,vec3 pane,int axis,float age,float footprintSize) {
    int normal=(axis+1+int(pane.y))%3;
    vec3 entry=d*(pane.x/depth);
    vec2 q=normal==0?entry.yz:normal==1?entry.zx:entry.xy;
    float spread=(depth-pane.x)/depth;
    float band=1.-smoothstep(.065,.19,footprintSize*pane.x/depth);
    float power=.80*band*smoothstep(.0,.54,pane.z)*smoothstep(.0,.65,spread);
    if(power<.001) return vec3(1);
    vec3 phase=vec3(dot(q,vec2(9.,4.)),dot(q,vec2(-5.,12.)),dot(q,vec2(6.,-7.)))+age*vec3(.86,-.68,.43);
    vec3 h=cos(phase)*vec3(.86,.70,.54);
    // 各波方向的外积累加，得到局部曲率矩阵的 xx、yy、xy。
    float xx=dot(h,vec3(.835,.148,.424)),yy=dot(h,vec3(.165,.852,.576)),xy=dot(h,vec3(.371,-.355,-.494));
    vec3 k=power*vec3(.93,1.,1.10);
    vec3 area=1.-k*(xx+yy)+k*k*(xx*yy-xy*xy);
    vec3 gain=inversesqrt(area*area+.065);
    return mix(vec3(1),clamp(gain*(1.032-.46*power*power),.40,2.85),.84*smoothstep(0.,.16,power));
}
// 先在六面深度上分别比较，再插值四次比较的结果，不能把屋檐与天空深度混在一起。
vec3 transmission(vec3 p,vec4 source,bool surface,float age,float pixelSpan) {
    if(source.w<-.5) return vec3(step(source.y-(surface?.007+min(.024,1.5*pixelSpan):.002),dot(Sky.xyz,p)));
    if(source.w<.5) return vec3(1.0);
    vec3 d=worldDir(p)+source.xyz;
    vec3 a=abs(d);
    int axis=a.x>=a.y && a.x>=a.z?0:(a.y>=a.z?1:2);
    float depth=a[axis];
    if(depth<.0001) return vec3(1.0);
    int face=2*axis+(d[axis]<0.0?1:0);
    vec2 uv=(axis==0?d.yz:axis==1?d.zx:d.xy)/depth;
    int size=textureSize(MoonDepth,0).x/6;
    vec2 texel=clamp((.5+.5*uv)*float(size)-.5,vec2(0),vec2(float(size)-1.001));
    ivec2 base=ivec2(face,9*(int(source.w)-1))*size;
    ivec2 cell=ivec2(texel)+base;
    float bias=surface?.007+min(.024,1.5*pixelSpan):.002;
    float z=depth-bias;
    vec4 taps=vec4(texelFetch(MoonDepth,cell,0).r,texelFetch(MoonDepth,cell+ivec2(1,0),0).r,
                   texelFetch(MoonDepth,cell+ivec2(0,1),0).r,texelFetch(MoonDepth,cell+1,0).r);
    // 每个样本按命中面的法轴比较。对于同一片平地，四个采样点的截距完全相同，
    // 即使相邻射线的长度差异很大，也不会在立方图四个侧面形成周期性暗条。
    vec2 lateral=abs(uv)*depth;
    vec4 side=mix(vec4(-33.-lateral.y),vec4(-1.-lateral.x),step(vec4(-32.),taps));
    vec4 margin=mix(side-taps,taps-depth,step(vec4(0.),taps));
    vec4 open=step(vec4(-bias),margin);
    vec2 rows=mix(open.xz,open.yw,fract(texel.x));
    float visibility=mix(rows.x,rows.y,fract(texel.y));
    int layers=int(fract(source.w)*8.);
    if(layers==0 || visibility<=0. || (int(source.w*512.)&(1<<face))==0) return vec3(visibility);
    vec3 dx,dy,pane;
    slabShift(base+ivec2(texel+.5),uv,z,size,layers,surface,dx,dy,pane);
    texel=clamp(texel+vec2(dx.g,dy.g),vec2(0),vec2(float(size)-1.001));
    cell=ivec2(texel)+base;
    // 同一组四个滤色样本，按三种出射位置分别重建；跨采样格时收束差值，不越界借色。
    vec2 f=fract(texel);
    vec3 fx=f.x+4.*f.x*(1.-f.x)*clamp(dx-dx.g,-.25,.25);
    vec3 fy=f.y+4.*f.y*(1.-f.y)*clamp(dy-dy.g,-.25,.25);
    vec3 low=mix(glassTap(cell,size,z,layers),glassTap(cell+ivec2(1,0),size,z,layers),fx);
    vec3 high=mix(glassTap(cell+ivec2(0,1),size,z,layers),glassTap(cell+1,size,z,layers),fx);
    vec3 gain=mix(low,high,fy);
    if(surface && age>=0. && pane.z>.001) {
        float covered=1.-min(gain.r,min(gain.g,gain.b));
        gain*=mix(vec3(1),focusGlass(d,depth,pane,axis,age,pixelSpan),smoothstep(.02,.42,covered));
    }
    return visibility*gain;
}
float linearZ(float raw) {
    if(raw==0.0) return 2048.0;
    if(!(raw>0.0 && raw<=1.0)) return 0.0;
    float ndc=mix(2.0*raw-1.0,raw,Lens.z);
    return min(2048.0,Lens.x/max(1e-6,ndc+Lens.y));
}
float viewZ(ivec2 at) { return linearZ(texelFetch(WorldDepth,at,0).r); }
// 反向深度越大越近。先比较原值，整个覆盖区只做一次透视还原。
float footprint(ivec2 at) {
    if(any(lessThan(at,ivec2(0))) || any(greaterThanEqual(at+1,textureSize(WorldDepth,0)))) return 2.;
    vec4 d=vec4(texelFetch(WorldDepth,at,0).r,texelFetch(WorldDepth,at+ivec2(1,0),0).r,
                texelFetch(WorldDepth,at+ivec2(0,1),0).r,texelFetch(WorldDepth,at+1,0).r);
    return all(greaterThanEqual(d,vec4(0)))?max(max(d.x,d.y),max(d.z,d.w)):2.;
}
float nearestZ(vec2 uv) {
    vec2 q=uv/Pixel.zw-0.5;
    ivec2 stable=ivec2(floor(q)),current=ivec2(floor(q+Pixel.xy/Pixel.zw));
    float z=footprint(current);
    // 两个相邻的 2×2 深度覆盖区通常重合。只补不重叠的那一行/列，仍然检查全部前景。
    ivec2 gap=stable-current;
    if(any(notEqual(gap,ivec2(0)))) {
        ivec2 end=textureSize(WorldDepth,0);
        if(any(lessThan(stable,ivec2(0))) || any(greaterThanEqual(stable+1,end))) return 0.;
        if(gap.y==0 && abs(gap.x)==1) {
            ivec2 p=stable+ivec2(max(gap.x,0),0);
            z=max(z,max(texelFetch(WorldDepth,p,0).r,texelFetch(WorldDepth,p+ivec2(0,1),0).r));
        } else if(gap.x==0 && abs(gap.y)==1) {
            ivec2 p=stable+ivec2(0,max(gap.y,0));
            z=max(z,max(texelFetch(WorldDepth,p,0).r,texelFetch(WorldDepth,p+ivec2(1,0),0).r));
        } else z=max(z,footprint(stable));
    }
    return linearZ(z);
}
vec2 bend(vec2 d,vec4 dynamics) {
    float clock=dynamics.y;
    int mode=int(dynamics.x);
    float r=length(d);
    float mask=smoothstep(0.0,0.07,r)*(1.0-smoothstep(0.78,1.0,r));
    vec2 radial=d/max(r,1e-5);
    vec2 flow=vec2(0.0);
    if(mode==7) {
        // 月食收束成弯曲的环形透镜；月光回归时反向舒展。
        float cover=dynamics.w,flash=dynamics.y;
        float band=1.0-smoothstep(.0,.26,abs(r-(.56-.15*cover+.12*flash)));
        vec2 tangent=vec2(-radial.y,radial.x);
        flow=radial*band*(.85*flash-.86*cover)+tangent*(.08+.38*cover)*band;
    }
    if(mode==5) {
        vec2 heading=vec2(cos(dynamics.w),sin(dynamics.w));
        vec2 tangent=vec2(-radial.y,radial.x);
        float wake=1.0-smoothstep(-.7,.85,dot(radial,heading));
        float orbit=1.0-smoothstep(.0,.38,abs(r-.46));
        flow=tangent*(.2+.68*orbit)*(.46+.54*wake)-radial*(.77-r)*(.6+.4*wake);
        flow+=heading*.21*wake*sin(17.0*r-clock*31.4159265);
    }
    if(mode==1 || mode==4 || mode==6) {
        float age=mode==6?clock:fract(clock*4.0);
        float front=1.12*age;
        float q=(r-front)/0.088;
        float pulse=1.0-smoothstep(0.0,1.0,abs(q));
        float wake=1.0-smoothstep(0.0,1.2,abs(q+1.28));
        flow+=radial*(pulse-0.42*wake)*smoothstep(0.0,0.1,age);
    }
    if(mode==2 || mode==4) {
        float sink=2.0*r/(0.19+3.0*r*r);
        flow-=radial*sink*(1.0-r)*(mode==4?0.52:1.0);
    }
    if(mode==3 || mode==4) {
        float t=clock*6.2831853;
        float a=sin(28.0*d.y-7.0*t+2.0*sin(11.0*d.x+t));
        float b=sin(43.0*d.x+18.0*d.y-5.0*t+1.3*a);
        flow+=vec2(0.44*a+0.22*b,0.19*b)*(mode==4?0.38:1.0);
    }
    return mask*flow*dynamics.z;
}
// 只给深度缓冲里真实可见的近处表面着色。还原两条视线上的位置，避免转动相机时光池贴屏滑动。
vec4 moonLight(vec2 pos,float z,vec4 f,vec4 cue,vec4 volume) {
    float dz=z-f.w;
    if(dz<=-1.25 || dz>=volume.x || z<=0.0) return vec4(0.0);
    vec2 delta=((pos-Rays.xy)*z-(f.xy-Rays.xy)*f.w)*Rays.zw;
    float dist=length(vec3(delta,dz));
    if(dist>=volume.x) return vec4(0.0);
    float r=dist/volume.x;
    float visible=smoothstep(-1.25,-.45,dz)*cue.z;
    float atten=1.0-smoothstep(.10,1.0,r);
    float umbra=cue.w*(1.0-cue.y);
    // 本影核心与蓝色半影逐渐分离，亮边沿等距面扫过地形，而不是画在屏幕上。
    float shadow=umbra*(1.0-smoothstep(.24,.95,r));
    float halo=1.0-smoothstep(.0,.10,abs(r-(.79-.18*umbra)));
    float silver=atten*(1.0-.86*umbra)+halo*(.26+.55*umbra);
    float age=volume.z-6.0;
    float pulse=smoothstep(0.0,.12,age)*(1.0-smoothstep(.95,1.25,age));
    float lead=1.0-smoothstep(0.0,.43,abs(dist-volume.y));
    float wake=1.0-smoothstep(0.0,.23,abs(dist-volume.y+1.12));
    float ripple=pulse*(lead+.42*wake)*(1.0-smoothstep(.85,1.0,r));
    float warm=atten*cue.y*(1.0-smoothstep(volume.y+.45,volume.y+2.2,dist));
    return visible*vec4(shadow,silver,warm,ripple);
}
// 视线与静水面求交，水不写入不透明深度时也能看到倒影。先遇到的墙、岸或水层截断后面的水面。
vec3 waterMoon(vec2 pos,float z,vec4 cue,vec4 volume,vec4 moon,vec4 source,vec3 eye) {
    int levels=int(WorldX.w);
    if(levels==0 || source.w<.5 || z<=.01 || moon.z<=.05) return vec3(0);
    vec3 view=vec3((pos-Rays.xy)*Rays.zw,1.0);
    vec3 dir=worldDir(view);
    if(dir.y>=-.015) return vec3(0);
    vec3 lamp=worldDir(moon.xyz);
    for(int j=20;j>=0;j--) {
        if((levels&(1<<j))==0) continue;
        float plane=float(j)+8.0/9.0-eye.y;
        if(plane>=0.0) continue;
        float t=plane/dir.y;
        if(t>z+.035) break;
        vec3 hit=dir*t;
        vec2 uv=eye.xz+hit.xz;
        ivec2 cell=ivec2(floor(uv));
        if(any(lessThan(cell,ivec2(0))) || any(greaterThan(cell,ivec2(20)))) continue;
        int mask=int(texelFetch(MoonDepth,ivec2(cell.x+21*cell.y,textureSize(MoonDepth,0).y-1),0).r);
        if((mask&(1<<j))==0) continue;
        if(lamp.y<=plane) return vec3(0);
        vec3 ray=lamp-hit;
        float dist=length(ray);
        if(dist>volume.x) return vec3(0);
        float age=volume.z;
        vec2 slope=vec2(sin(dot(uv,vec2(6.7,3.2))+age*1.8),sin(dot(uv,vec2(2.3,12.6))-age*2.1));
        slope+=.37*vec2(cos(24.0*uv.y+age*3.2),cos(19.0*uv.x+age*2.2));
        vec3 normal=normalize(vec3(.024*slope.x,1.0,.027*slope.y));
        vec3 reflected=reflect(normalize(dir),normal);
        float r=length(ray/dist-reflected)*dist;
        float limb=1.0-smoothstep(.02,.13,abs(r-.35));
        float disk=1.0-smoothstep(.23,.41,r);
        float halo=1.0-smoothstep(.32,1.15,r);
        float cover=cue.w*(1.0-cue.y);
        float pulse=(.22*disk*(1.0-cover)+.32*limb+.055*halo)*cue.z*(1.0-smoothstep(.65,1.0,dist/volume.x));
        if(pulse<.0001) return vec3(0);
        vec3 tint=mix(vec3(.59,.83,1.0),vec3(1.0,.69,.32),cue.y);
        return tint*pulse*transmission(view*t-moon.xyz,source,true,-1.,0.);
    }
    return vec3(0);
}
// 只积分视线与神域相交且没有被场景挡住的部分。天空也可以透过光束，不要求射线先打到墙面。
vec3 shafts(vec2 pos,float z,vec4 f,vec4 cue,vec4 volume,vec4 moon,vec4 source) {
    if(Control.z<=0.0 || Sky.w<1.0 || moon.z<=.05 || z<=f.w-1.25) return vec3(0.0);
    vec3 dir=normalize(vec3((pos-Rays.xy)*Rays.zw,1.0));
    vec3 center=vec3((f.xy-Rays.xy)*Rays.zw,1.0)*f.w;
    float radius=min(volume.x,2.72),along=dot(center,dir);
    vec3 nearestPoint=dir*along-center;
    float disc=radius*radius-dot(nearestPoint,nearestPoint);
    if(disc<=0.0) return vec3(0.0);
    float lo=max(along-sqrt(disc),max(.06,f.w-1.25)/dir.z);
    float hi=min(along+sqrt(disc),z/dir.z);
    if(hi<=lo) return vec3(0.0);
    vec3 axis=normalize(center-moon.xyz-.61*Sky.xyz);
    vec3 right=normalize(cross(axis,Sky.xyz)),front=cross(right,axis);
    float eclipse=cue.w*(1.0-cue.y),t=volume.z;
    float angle=.47*t+.88*moon.w+1.5*smoothstep(6.0,7.25,t);
    vec2 rot=vec2(cos(angle),sin(angle));
    // 用水平和竖直的世界方向构造一扇宽光幕。避开角色正中的三束侧光，低采样时仍保留亮暗间隔。
    vec3 lateral=cross(Sky.xyz,center);
    lateral*=inversesqrt(max(1e-8,dot(lateral,lateral)));
    vec3 away=cross(lateral,Sky.xyz);
    float spread=.98-.32*moon.w+.27*cue.y;
    // 先用两个端点排除整段都在光锥和光幕外的视线。界限都是线性半空间。
    vec3 p0=dir*lo-moon.xyz,p1=dir*hi-moon.xyz;
    vec2 h2=vec2(dot(p0,axis),dot(p1,axis)),down2=-vec2(dot(p0,Sky.xyz),dot(p1,Sky.xyz));
    vec2 side=vec2(dot(p0,away),dot(p1,away))+.21*down2;
    vec2 rim=.42+.30*down2;
    bool fanOut=max(down2.x,down2.y)<=.08 || min(down2.x,down2.y)>=2.9 || all(greaterThan(side,rim)) || all(lessThan(side,-rim));
    float slope=.57-.21*moon.w+.26*cue.y;
    vec2 width2=.14+slope*(h2+.12);
    vec2 across=vec2(dot(p0,right),dot(p1,right)),along2=vec2(dot(p0,front),dot(p1,front));
    bool coneOut=max(h2.x,h2.y)<=-.12 || min(h2.x,h2.y)>=3.55 || all(greaterThan(across,width2)) || all(lessThan(across,-width2))
        || all(greaterThan(along2,width2)) || all(lessThan(along2,-width2));
    if(coneOut && fanOut) return vec3(0);
    // 在末端补不足一步的实际光程，步数变化时不再搬动整条射线的所有采样点。
    float path=hi-lo,stepLen=clamp(.2,path/Sky.w,path/min(5.,Sky.w));
    float transverse=.34*length(vec2(dot(dir,right),dot(dir,front)));
    float fallRate=-dot(dir,Sky.xyz),acrossRate=dot(dir,lateral)+.31*fallRate;
    // 在光雾缓冲自身的像素格上交错取样，固定镜头时不逐帧换噪声；避免大坐标正弦散列失精度。
    float phase=.18+.64*fract(52.9829189*fract(dot(floor(gl_FragCoord.xy),vec2(.06711056,.00583715))));
    // 预先算完光幕两个端点的投影，步进时只做线性插值，不再重复五组点积。
    vec4 start=vec4(h2.x,down2.x,across.x,along2.x);
    vec4 slope4=(vec4(h2.y,down2.y,across.y,along2.y)-start)/path;
    float fanStart=dot(p0,lateral)+.31*down2.x,sideRate=(side.y-side.x)/path;
    vec3 depth=vec3(0),glow=vec3(0),veil=vec3(0);
    for(int k=0;k<20;k++) {
        float at=float(k)*stepLen;
        if(at>=path || float(k)>=Sky.w) break;
        float ds=min(stepLen,path-at);
        float sampleAt=at+phase*ds;
        vec4 local=start+slope4*sampleAt;
        float h=local.x,down=local.y;
        float density=0.,ray=0.,curtain=0.;
        if(!coneOut && h>-.12 && h<3.55) {
            float width=.14+max(h,0.0)*slope;
            vec2 uv=local.zw/width;
            float r2=dot(uv,uv);
            if(r2<1.0) {
                vec2 q=vec2(dot(uv,rot),dot(uv,vec2(-rot.y,rot.x)));
                // 三对随月相旋转的光隙，以及本影中的空心锥。
                float cut=min(abs(q.x),abs(.5*abs(q.x)-.8660254*abs(q.y)));
                float aperture=.11+min(.17,transverse*ds/width);
                ray=(1.0-smoothstep(.012,aperture,cut))*(.122/(.012+aperture));
                float edge=1.0-smoothstep(.42,1.0,r2);
                float annulus=1.0-smoothstep(0.0,.26,abs(r2-.52));
                float fall=smoothstep(-.12,.28,h)*(1.0-smoothstep(1.5,3.55,h));
                density=fall*edge*(.18+.64*ray+.38*annulus);
                density*=mix(1.0,.12+.88*annulus,eclipse);
            }
        }
        if(!fanOut && down>.08 && down<2.9) {
            float span=.24+spread*down;
            float x=(fanStart+acrossRate*sampleAt)/span;
            float zSide=side.x+sideRate*sampleAt;
            float flank=min(abs(x+.64-.08*rot.x),abs(x-.59+.10*rot.y));
            float slit=min(flank,abs(x+.35+.13*rot.y));
            // 计算一个样段横跨光隙的宽度，展宽时反向缩放亮度，避免细光线跳闪。
            float blur=min(.14,.36*ds*abs(acrossRate-spread*fallRate*x)/span);
            float core=length(vec2(.085,blur));
            float streak=.53*(.085/core)*(1.0-smoothstep(.0,core,slit))+.26*(1.0-smoothstep(.04,.23,slit));
            float haze=1.0-smoothstep(.10,.42+.3*down,abs(zSide));
            curtain=streak*haze*smoothstep(.08,.44,down)*(1.0-smoothstep(1.54,2.9,down));
        }
        if(density+curtain>.0001) {
            vec3 lit=source.w<-.5?vec3(step(source.y-.002,-down)):
                transmission(p0+dir*sampleAt,source,false,-1.,0.);
            lit*=ds/stepLen;
            depth+=lit*density; glow+=lit*(density*ray); veil+=lit*curtain;
        }
    }
    float strength=Control.z*cue.z*(.44+.55*smoothstep(1.6,4.4,t)+.24*cue.y);
    vec3 scatter=1.0-exp(-.62*strength*stepLen*depth);
    vec3 tint=mix(vec3(.15,.56,1.0),vec3(.48,.24,1.0),eclipse);
    tint=mix(tint,vec3(1.0,.63,.25),cue.y);
    vec3 fan=1.0-exp(-.91*strength*stepLen*veil);
    return scatter*(tint+.20*glow/max(depth,.001))+fan*mix(tint,vec3(.83,.88,1.0),.27)*(.92-.34*eclipse-.34*cue.y);
}
// 偏移以月轮所在的三维平面计量。软化中心并截断远端，月食时卷入，爆发时向外释放。
vec2 gravity(vec2 pos,float z,vec4 moon,vec4 cue,float reach) {
    if(moon.z<=.05 || z<=moon.z || reach<=.01 || (moon.w+cue.y)<.001) return vec2(0.0);
    vec3 ray=normalize(vec3((pos-Rays.xy)*Rays.zw,1.0));
    float mid=dot(moon.xyz,ray);
    vec3 closest=mid*ray-moon.xyz;
    float r2=dot(closest,closest);
    if(r2>=reach*reach || mid<.0) return vec2(0.0);
    // 在视线与引力球相交的线段积分软化引力，实体之前的可见路径决定偏折量。
    float halfChord=sqrt(reach*reach-r2),lo=max(-mid,-halfChord),hi=min(z/ray.z-mid,halfChord);
    if(hi<=lo) return vec2(0.0);
    float soft=.14+r2;
    float path=.5*(hi*inversesqrt(soft+hi*hi)-lo*inversesqrt(soft+lo*lo));
    float strength=path*(1.0-smoothstep(.42*reach,reach,sqrt(r2)))*smoothstep(0.0,.6,z-moon.z)*cue.z;
    vec2 impact=closest.xy;
    vec2 perp=vec2(-impact.y,impact.x);
    return sign(Rays.zw)*strength*((moon.w-.8*cue.y)*impact+.56*moon.w*perp)*.91/soft;
}
#ifdef MOON_AIR
void main() {
    vec2 pos=texCoord/Pixel.zw;
    int mask=int(texelFetch(SourceBlocks,ivec2(pos)/16,0).r+.5)>>6;
    fragColor=vec4(0);
    if(mask==0) return;
    float z=-1.;
    for(int i=0;i<6;i++) {
        if(i>=int(Control.x)) break;
        if((mask&(1<<i))==0 || int(Dynamics[i].x)!=7) continue;
        vec4 f=Fields[i];
        if(length(pos-f.xy)>=f.z) continue;
        if(z<0.) z=nearestZ(texCoord);
        fragColor.rgb=max(fragColor.rgb,shafts(pos,z,f,Dynamics[i],Volume[i],Wells[i],Shadows[i]));
    }
    // 光雾球之后的远地面和天空有相同的可见光程。不能让地平线的深度突变切断光柱。
    fragColor.a=clamp(z,0.,WorldZ.w);
}
#else
// 只重建空气光。前景与背景深度不连续时不互相借色，细杆与人物轮廓保留原分辨率。
vec3 resolveAir(float z) {
    if(Sky.w<1. || z<=0.) return vec3(0);
    ivec2 sz=textureSize(MoonAir,0);
    vec2 coord=texCoord*vec2(sz)-.5, f=fract(coord);
    vec3 sum=vec3(0);
    float weight=0.;
    for(int j=0;j<4;j++) {
        ivec2 delta=ivec2(j&1,j>>1);
        vec4 tap=texelFetch(MoonAir,clamp(ivec2(floor(coord))+delta,ivec2(0),sz-1),0);
        vec2 b=mix(1.-f,f,vec2(delta));
        float w=b.x*b.y*(1.-smoothstep(.015,.075,abs(tap.a-z)/max(1.,z)));
        sum+=w*tap.rgb; weight+=w;
    }
    return sum/max(weight,.25);
}
void main() {
    fragColor=texelFetch(Canvas,ivec2(texCoord/Pixel.zw),0);
    vec2 pos=texCoord/Pixel.zw;
    vec2 shift=vec2(0.0);
    float required=0.0,base=-1.0,nearest=0.0;
    int tileMask=int(texelFetch(SourceBlocks,ivec2(pos)/16,0).r+0.5);
    if(tileMask==0) return;
    bool pendingAir=(tileMask>>6)!=0 && Sky.w>0.;
    float shade=0.0;
    vec3 light=vec3(0),air=vec3(0),reflectedMoon=vec3(0);
    for(int i=0;i<6;i++) {
        if(i>=int(Control.x)) break;
        if((tileMask&(1<<i))==0) continue;
        vec4 f=Fields[i];
        if(f.z<1.0) break;
        vec2 d=(pos-f.xy)/f.z;
        if(dot(d,d)>=1.0) continue;
        // 原像素的颜色是 texelFetch，不会混入右侧/上侧。只有深度抖动的方向需要额外覆盖。
        if(base<0.0) {
            ivec2 here=ivec2(pos);
            base=all(equal(Pixel.xy,vec2(0)))?viewZ(here):linearZ(footprint(here+ivec2(floor(Pixel.xy/Pixel.zw))));
        }
        float wave=0.0;
        vec2 pull=vec2(0.0);
        if(int(Dynamics[i].x)==7) {
            if(pendingAir && base>f.w-1.25) { air=resolveAir(min(base,WorldZ.w)); pendingAir=false; }
            pull=gravity(pos,base,Wells[i],Dynamics[i],Reach[i].x);
            vec4 pool=moonLight(pos,base,f,Dynamics[i],Volume[i]);
            shade=max(shade,pool.x);
            if(any(greaterThan(pool.yzw,vec3(0)))) {
                vec3 hit=vec3((pos-Rays.xy)*Rays.zw,1.0)*base;
                vec3 lit=transmission(hit-Wells[i].xyz,Shadows[i],true,Volume[i].z,base*abs(Rays.w));
                vec3 direct=pool.y*vec3(.014,.068,.112)+pool.z*vec3(.34,.27,.14)+pool.w*vec3(.42,.25,.073);
                // 彩玻先作用在实际光色上，而非把三个颜色通道错乘给银光、爆发和波峰。
                float chroma=max(lit.r,max(lit.g,lit.b))-min(lit.r,min(lit.g,lit.b));
                vec3 incident=mix(direct,vec3(max(direct.r,max(direct.g,direct.b))),smoothstep(.04,.46,chroma));
                light=max(light,incident*lit);
                wave=pool.w*max(lit.r,max(lit.g,lit.b));
            }
            reflectedMoon=max(reflectedMoon,waterMoon(pos,base,Dynamics[i],Volume[i],Wells[i],Shadows[i],Reach[i].yzw));
            d=(pos-f.xy)/max(Volume[i].w,1.0);
            if(dot(d,d)>=1.0 && wave<.001 && dot(pull,pull)<1e-8) continue;
        }
        if(nearest>0.0 && f.w>nearest+0.35) continue;
        float gate=f.w+0.025+0.005*f.w;
        if(base<=gate) continue;
        if(dot(pull,pull)>1e-8) gate=max(gate,Wells[i].z);
        vec2 local=bend(d,Dynamics[i])+pull;
        if(wave>0.0) local+=.51*wave*d/max(.05,length(d));
        if(dot(local,local)<1e-8) continue;
        if(nearest==0.0) nearest=f.w;
        shift+=local*min(Lens.w,0.12*f.z)*smoothstep(0.0,0.15,base-gate);
        required=max(required,gate);
    }
    if(required>0.0) {
        shift*=Control.y;
        shift*=min(1.0,Lens.w/max(length(shift),1e-5));
        vec2 border=min(texCoord,1.0-texCoord)/Pixel.zw;
        shift*=smoothstep(2.0,Lens.w+3.0,min(border.x,border.y));
        if(dot(shift,shift)>1e-5) {
            vec2 dst=texCoord+shift*Pixel.zw;
            float hit=nearestZ(dst);
            if(dot(shift,shift)>4.0) hit=min(hit,nearestZ(.5*(texCoord+dst)));
            if(hit>required) {
                float visibility=smoothstep(0.0,0.15,hit-required);
                fragColor.rgb=mix(fragColor.rgb,textureLod(Canvas,dst,0.0).rgb,visibility);
            }
        }
    }
    // 附近墙面的漫反光近似。排除天空、远处轮廓与同一深度的平面，保留邻面的颜色。
    vec3 bounce=vec3(0);
    if(any(greaterThan(light,vec3(.001)))) {
        float span=clamp(.085/(abs(Rays.w)*base),2.0,12.0);
        // 手机用一对对角样本捕捉邻面，避免地面亮区每像素再读四次颜色和四次深度。
        bool mobile=Control.w>.5;
        for(int k=0;k<4;k++) {
            if(mobile && k>=2) break;
            vec2 axis=mobile?vec2(.707107):(k<2?vec2(1,0):vec2(0,1));
            vec2 offset=axis*((k%2==0)?span:-span);
            ivec2 q=ivec2(pos+offset);
            if(any(lessThan(q,ivec2(0))) || any(greaterThanEqual(q,textureSize(WorldDepth,0)))) continue;
            float delta=abs(viewZ(q)-base);
            float weight=smoothstep(.025,.12,delta)*(1.0-smoothstep(.25,.65,delta));
            bounce+=(mobile?2.:1.)*weight*clamp(texelFetch(Canvas,q,0).rgb,0.0,1.0);
        }
    }
    fragColor.rgb*=1.0-shade*vec3(.70,.56,.29);
    fragColor.rgb+=air+light*(1.0+.12*bounce)+reflectedMoon;
}
#endif
