#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location = 0) in vec2 uv;
layout(location = 1) in vec4 emission;
layout(location = 2) in float relativeAge;
layout(location = 3) in float particleEvent;
#ifdef PARTICLE_MESH
layout(location = 4) in vec3 viewNormal;
#else
layout(location = 4) in float areaScale;
#endif
layout(location = 0) out vec4 fragColor;
#ifdef PARTICLE_TRACK
layout(location=5) in vec4 oldClip;
layout(std140) uniform ParticleCamera { mat4 LastView; mat4 LastProjection; vec4 HistoryInfo; };
layout(location=3) out vec4 flow;
layout(location=4) out vec2 moments; // 来源二阶矩、运动总权重
#endif
#if defined(PARTICLE_TRACK) || defined(PARTICLE_HALF) || defined(PARTICLE_GLOW)
layout(location=2) out vec4 glow;
#endif
#if defined(PARTICLE_TRACK) || defined(PARTICLE_OIT)
layout(location = 1) out vec2 density; // 光学厚度、颜色总权重
#endif
layout(std140) uniform PrismFrame {
    mat4 WorldToView;
    vec4 Sun;
    vec4 Aerial;
    vec4 Frame;
    vec4 Timing;
};
layout(std140) uniform Projection { mat4 ProjMat; };
layout(std140) uniform ParticleLighting {
    vec4 LightMode; // x: 0 兼容，1 自发光，2 受光；y: 底色寄存器
    vec4 EmissiveColor;
    vec4 SpriteMotion; // xy 起点，zw 每秒移动量
    vec4 SpriteSheet;  // 列、行、有效帧数、每秒帧数（0 表示按寿命）
};
// 稳定天空近似，不读取粒子背后墙面的法线、遮挡或屏幕补光开关。
vec3 incidentLight() {
    float day=Sun.w*smoothstep(-0.065,0.16,Sun.y);
    vec3 incoming=mix(vec3(0.16,0.19,0.25),vec3(0.60,0.68,0.78),day);
#ifdef PARTICLE_MESH
    vec3 direction=mat3(WorldToView)*Sun.xyz;
    vec3 normal=viewNormal*inversesqrt(max(dot(viewNormal,viewNormal),1e-12));
    vec3 solar=mix(vec3(1.0,0.45,0.19),vec3(1.0,0.95,0.82),smoothstep(0.02,0.58,Sun.y));
    incoming+=solar*day*max(0.0,dot(normal,direction));
#endif
    return incoming;
}
layout(std140) uniform ParticleMaterial {
    vec4 TintColor;
    vec4 Response;
    vec4 Mapping;
    vec4 Program; // instruction count, emissive register, opacity register, reserved
    vec4 Code[64]; // pairs: opcode + three sources, immediate constant
    vec4 ParticleFilter;
#ifndef PARTICLE_MESH
    ivec4 Page;
#endif
};
#ifndef PARTICLE_MESH
layout(location=6) flat in ivec2 atlasShift;
#endif
uniform sampler2D Depth;
uniform sampler2D SpriteMap;
float distanceAt(float raw) {
    float ndc = mix(2.0*raw-1.0, raw, Frame.w);
    return ProjMat[3][2] / max(0.000001, ndc + ProjMat[2][2]);
}
vec4 sampleSprite(vec2 st) {
    float seconds=LightMode.w>0.5?LightMode.z:Timing.z;
    vec2 coord=fract(st+SpriteMotion.xy+seconds*SpriteMotion.zw);
    if(SpriteSheet.x*SpriteSheet.y>1.0){
        float last=SpriteSheet.z-1.0;
        float index=SpriteSheet.w>0.0?mod(floor(seconds*SpriteSheet.w),SpriteSheet.z):clamp(floor(relativeAge*SpriteSheet.z),0.0,last);
        vec2 cell=vec2(mod(index,SpriteSheet.x),floor(index/SpriteSheet.x));
        vec2 pad=min(vec2(0.5),0.5*SpriteSheet.xy/vec2(textureSize(SpriteMap,0)));
        coord=(cell+mix(pad,1.0-pad,coord))/SpriteSheet.xy;
    }
    vec4 s = textureLod(SpriteMap, coord, 0.0);
    s.rgb = mix(s.rgb/12.92, pow((s.rgb+0.055)/1.055, vec3(2.4)), step(vec3(0.04045), s.rgb));
    return s;
}
float cellHash(vec2 v) {
    // 与模型图使用同一套格点扰动，负坐标按有符号整数转换。
    uvec2 tile = uvec2(ivec2(v));
    uint seed = (tile.x * 3471832931u) ^ (tile.y * 1749137627u + 211721u);
    seed = (seed ^ (seed >> 13u)) * 2896415219u;
    seed = (seed ^ (seed >> 17u)) * 1317075343u;
    return float(seed >> 8u) / 16777216.0;
}
float fieldNoise(vec2 uv0) {
    vec2 p=floor(uv0), f=fract(uv0);f=f*f*(3.0-2.0*f);
    return mix(mix(cellHash(p),cellHash(p+vec2(1,0)),f.x),mix(cellHash(p+vec2(0,1)),cellHash(p+1.0),f.x),f.y);
}
vec2 warpField(vec2 p,float t){
    return vec2(fieldNoise(p+t*vec2(.67,-.84)),fieldNoise(p.yx+vec2(43.1,t*.72)))-.5;
}
void main() {
#if defined(PARTICLE_TRACK) || defined(PARTICLE_GLOW)
    int interval=int(Program.w);
    float lower=float(interval&127),upper=float((interval>>7)&127);
#ifdef PARTICLE_MESH
    float distanceNow=1.0/gl_FragCoord.w;
    if(distanceNow<lower || (upper>0.0 && distanceNow>=upper)) discard;
#endif
#endif
    bool aa=ParticleFilter.z>0.5;
    bool legacy=LightMode.x<0.5;
    bool lit=LightMode.x>1.5;
#ifndef PARTICLE_MESH
    // 在像素分支与丢弃之前取导数，旋转后的软圆也沿屏幕像素的两个方向采样。
    vec2 dx=dFdx(uv)*0.25, dy=dFdy(uv)*0.25;
#endif
#ifdef PARTICLE_HALF
    ivec2 worldSize=textureSize(Depth,0);
    ivec2 reducedSize=(worldSize+1)/2;
    vec2 screenUV=gl_FragCoord.xy/vec2(reducedSize);
    ivec2 pixel=((2*ivec2(gl_FragCoord.xy)+1)*worldSize)/(2*reducedSize);
#else
    ivec2 pixel=ivec2(gl_FragCoord.xy);
#ifndef PARTICLE_MESH
    pixel-=atlasShift;
    if(any(lessThan(pixel,ivec2(0))) || any(greaterThanEqual(pixel,Page.xy))) discard;
#endif
    vec2 screenUV=(vec2(pixel)+0.5)*Frame.xy;
#endif
    float surface=texelFetch(Depth,pixel,0).r;
    float visibility=step(surface,gl_FragCoord.z);
#if !defined(PARTICLE_TRACK) && !defined(PARTICLE_HALF)
    // 半尺寸必须与放大阶段使用同一深度样本，不能把邻格墙后的覆盖写到墙前。
    if (aa && any(notEqual(ParticleFilter.xy,vec2(0)))) {
        // 稳定投影的粒子对齐抖动的世界深度。只插值遮挡结果，不混合远近两层深度。
        ivec2 limit=textureSize(Depth,0)-1;
        vec2 shift=ParticleFilter.xy*vec2(limit+1);
        ivec2 dir=ivec2(sign(shift));
        ivec2 q=clamp(pixel+dir,ivec2(0),limit);
        vec4 z=vec4(surface,texelFetch(Depth,ivec2(q.x,pixel.y),0).r,
            texelFetch(Depth,ivec2(pixel.x,q.y),0).r,texelFetch(Depth,q,0).r);
        vec4 visible=step(z,vec4(gl_FragCoord.z));
        vec2 a=abs(shift);
        visibility=mix(mix(visible.x,visible.y,a.x),mix(visible.z,visible.w,a.x),a.y);
        if (visible.x==0.0) surface=max(max(z.y*visible.y,z.z*visible.z),z.w*visible.w);
    }
#endif
    float gap = surface > 0.0 ? max(0.0, distanceAt(surface) - distanceAt(gl_FragCoord.z)) : 1e6;
#ifdef PARTICLE_MESH
    vec2 st = uv;
#else
    vec2 st = uv * vec2(0.5,-0.5) + 0.5;
#endif
    vec4 sprite = vec4(1.0);
    if (Mapping.y > 0.5) sprite = sampleSprite(st * Mapping.zw);
#ifdef PARTICLE_MESH
    vec3 n = normalize(viewNormal + vec3(0,0,1e-7));
    if (legacy) sprite.rgb *= 0.36 + 0.62*abs(dot(n,normalize(vec3(-0.42,0.7,0.59)))) + 0.24*(1.0-abs(n.z));
#else
    else {
        float r2 = dot(uv, uv);
        if (aa && !legacy && Response.w<0.0 && areaScale<0.55) {
            // 四个子像素只平均软圆覆盖率，材质、受光和面积补偿仍各算一次。
            vec2 a=uv-dx-dy, b=uv+dx-dy, c=uv-dx+dy, d=uv+dx+dy;
            vec4 q=min(vec4(dot(a,a),dot(b,b),dot(c,c),dot(d,d)),vec4(1.0));
            float mean=dot((exp(-Response.z*q)-exp(-Response.z))*(1.0-q),vec4(0.25));
            float center=r2>=1.0 ? 0.0 : (exp(-Response.z*r2)-exp(-Response.z))*(1.0-r2);
            sprite.a=mix(mean,center,smoothstep(0.25,0.55,areaScale));
        } else sprite.a = r2 >= 1.0 ? 0.0 : (exp(-Response.z*r2) - exp(-Response.z)) * (1.0-r2);
        if (!aa && r2 >= 1.0 && Program.z == 0.0) discard;
    }
#endif
    float alpha = emission.a * TintColor.a * Response.y * sprite.a;
    if (Mapping.x > 0.0) alpha *= clamp(gap / Mapping.x, 0.0, 1.0);
    vec3 base = emission.rgb * TintColor.rgb * sprite.rgb;
    vec3 light = lit ? EmissiveColor.rgb * Response.x : emission.rgb * TintColor.rgb * Response.x * sprite.rgb;
    if (Program.x > 0.0) {
        float seconds=LightMode.w>0.5 ? LightMode.z : Timing.z;
#ifdef PARTICLE_MESH
        float facing=abs(n.z);
#else
        float facing=sqrt(max(0.0,1.0-dot(uv,uv)));
#endif
        vec4 reg[33];
        reg[0] = vec4(0.0);
        for (int i = 0; i < int(Program.x); ++i) {
            ivec4 ins = ivec4(Code[2*i]);
            vec4 a = reg[ins.y], b = reg[ins.z], c = reg[ins.w];
            vec4 result = Code[2*i+1];
            if(ins.x>=40 && ins.x<=43) b.x*=1.0+result.x;
            switch (ins.x) {
                case 1: result = emission; break;
                case 2: result = vec4(LightMode.w>0.5 ? LightMode.z : Timing.z); break;
                case 3: result = vec4(st,0,1); break;
                case 4: result = sprite; break;
                case 5: result = vec4(relativeAge); break;
                case 6: result = a+b; break;
                case 7: result = a-b; break;
                case 8: result = a*b; break;
                case 9: {
                    bvec4 zero = lessThan(abs(b),vec4(1e-6));
                    result = mix(a / mix(b,vec4(1),zero),vec4(0),zero); break;
                }
                case 10: result = min(a,b); break;
                case 11: result = max(a,b); break;
                case 12: result = a+(b-a)*c; break;
                case 13: result = 1.0-a; break;
                case 14: result = clamp(a,0.0,1.0); break;
                case 15: result = abs(a); break;
                case 16: result = fract(a); break;
                case 17: result = sin(a*6.283185307); break;
                case 18: result = pow(max(a,vec4(1e-6)),clamp(b,-4.0,16.0)); break;
                case 19: result = vec4(dot(a.rgb,b.rgb)); break;
                case 20: case 21: case 22: case 23: result = vec4(a[ins.x-20]); break;
                case 24: result = sampleSprite(a.xy); break;
                case 25: result = vec4(clamp(gap*100.0/max(a.x,0.001),0.0,1.0)); break;
                case 28: result = vec4(particleEvent); break;
                case 29: result=vec4(a.xy+b.x*c.xy,0,1);break;
                case 30: result=vec4(fieldNoise(a.xy*b.x));break;
                case 31: result=vec4(mix(clamp(b.x,0.0,1.0),1.0,pow(clamp(1.0-facing,0.0,1.0),clamp(a.x,.001,64.0))));break;
                case 32: {
                    vec4 d=b-a;
                    vec4 t=clamp((c-a)/mix(d,vec4(1e-6),lessThan(abs(d),vec4(1e-6))),0.0,1.0);
                    result=t*t*(3.0-2.0*t);break;
                }
                case 33: result=step(a,b);break;
                case 34: result=sin(a);break;
                case 35: result=cos(a);break;
                case 36: result=vec4(a.xy+warpField(a.xy*5.0,b.x)*c.x,0,1);break;
                case 37: result=vec4(light,1);break;
                case 38: result=vec4(alpha);break;
                case 39: result=vec4(a.rgb,b.x);break;
                case 40: {
                    float t=seconds*b.x;
                    vec2 p=st+warpField(st*4.0,t)*.26;
                    float wave=.5+.5*sin(p.y*30.0-7.0*t+sin(p.x*14.0+t));
                    result=vec4(a.rgb*(.42+2.8*wave*wave),a.a);break;
                }
                case 41: {
                    float rim=pow(1.0-clamp(facing,0.0,1.0),1.7);
                    result=vec4(a.rgb+(a.rgb+vec3(.22,.42,.64))*rim*b.x,a.a);break;
                }
                case 42: {
                    float v=.74*fieldNoise(st*6.0+seconds*.23)+.26*fieldNoise(st*17.0);
                    float d=v-clamp(relativeAge*b.x,0.0,1.0);
                    float edge=1.0-smoothstep(0.0,.085,abs(d));
                    result=vec4(a.rgb+vec3(3.6,1.4,.24)*edge,smoothstep(-.025,.025,d)*a.a);break;
                }
                case 43: {
                    vec2 wobble=warpField(st*4.0,seconds);
                    float rim=pow(1.0-clamp(facing,0.0,1.0),2.4);
                    float streak=exp(-55.0*abs(st.x+.38*st.y-.56+wobble.x*.21));
                    vec3 sheen=vec3(.46,.8,1.0)*(3.2*rim+2.5*streak);
                    result=mix(a,vec4(a.rgb*(.36+.35*wobble.y)+sheen,a.a*(.23+.77*max(rim,streak))),clamp(b.x,0.0,1.0));break;
                }
                case 44: result=vec4(a.xy*b.xy+c.xy,0,1);break;
                case 46: result=vec4(length(a.xy));break;
                case 47: result=vec4(a.xy/max(length(a.xy),1e-6),0,1);break;
                case 48: result=vec4(pow(clamp(1.0-2.0*dot(abs(st-.5),vec2(1)),0.0,1.0),clamp(a.x,.001,16.0)));break;
                case 49: result=vec4(.52+.46*cos(6.2831853*(dot(st,vec2(.8,.45))+vec3(0,.333333,.666667))),1);break;
                case 50: result=vec4(greaterThan(a,b));break;
                case 51: result=(a+b)*c;break;
                case 52: result=vec4(abs(b.x)<1e-7 ? sign(a.x)*1.57079633 : atan(a.x,b.x));break;
                case 53: result=floor(a);break;
                case 54: {
                    bvec4 zero=lessThan(abs(b),vec4(1e-6));
                    result=mix(a-b*trunc(a/mix(b,vec4(1),zero)),vec4(0),zero);break;
                }
                case 55: result=vec4(a.x,b.x,0,1);break;
                case 56: result=vec4(length(a.xy-b.xy));break;
                case 57: result=sqrt(max(a,vec4(0)));break;
                case 58: result=round(a);break;
                case 45: {
                    float cs=cos(c.x),sn=sin(c.x);
                    result=vec4(mat2(cs,sn,-sn,cs)*(a.xy-b.xy)+b.xy,0,1);break;
                }
            }
            reg[i+1] = clamp(result,-65504.0,65504.0);
        }
        if (Program.y > 0.0) light = reg[int(Program.y)].rgb;
        if (Program.z > 0.0) alpha = reg[int(Program.z)].r;
        if (LightMode.y > 0.0) base = reg[int(LightMode.y)].rgb;
    }
    if (lit) light += max(base,vec3(0.0))*incidentLight();
    if (Response.w>=0.0) {
        float ramp=aa?clamp(0.5*fwidth(alpha),0.0001,0.5):0.0;
        float cover=aa?smoothstep(Response.w-ramp,Response.w+ramp,alpha):step(Response.w,alpha);
        alpha=alpha>0.0?cover:0.0;
    }
    alpha=clamp(alpha,0.0,1.0)*visibility;
#ifndef PARTICLE_MESH
    alpha*=areaScale;
#endif
    if (alpha<=0.0) discard;
    light=clamp(light,vec3(0.0),vec3(256.0));
#ifdef PARTICLE_TRACK
    vec2 current=screenUV-ParticleFilter.xy;
    vec2 prev=oldClip.xy/max(oldClip.w,0.001)*0.5+0.5;
    bool valid=oldClip.w>0.001 && all(greaterThanEqual(prev,vec2(0))) && all(lessThanEqual(prev,vec2(1)));
    // 按上一帧实际边界确定来源，不用当前层的上下限否决运动。
    int edges=int(HistoryInfo.x);
    float source=1.0;
    for(int k=0;k<3;k++) {
        int limit=(edges>>(7*k))&127;
        if(limit>0 && oldClip.w>=float(limit)) source+=1.0;
    }
    if(!valid) source=0.0;
    moments=vec2(alpha*source*source,alpha);
    vec2 delta=valid?prev-current:vec2(0);
    flow=vec4(delta,source,0.0)*alpha;
    bool additive=HistoryInfo.z>0.5;
#elif defined(PARTICLE_HALF) || defined(PARTICLE_GLOW)
    bool additive=Program.w>=16384.0;
#endif
#if defined(PARTICLE_TRACK) || defined(PARTICLE_HALF) || defined(PARTICLE_GLOW)
    glow=vec4(0);
#ifdef PARTICLE_HALF
    // 反向深度越小越远，开方倒数可在半精度中保留远景精度。A 由 MAX 混合。
    glow.a=inversesqrt(max(gl_FragCoord.z,1e-9));
#else
    glow.a=min(65504.0,1.0/gl_FragCoord.w);
#endif
    if(additive){
        fragColor=vec4(0); density=vec2(0); glow.rgb=light*alpha; return;
    }
#endif
#if defined(PARTICLE_OIT) || defined(PARTICLE_TRACK)
    // 越近、越不透明的粒子权重越大；光学厚度相加相当于各层透光率相乘。
    float z=distanceAt(gl_FragCoord.z);
    float weight=alpha*(0.15+0.85*alpha)*clamp(1.0/(1.0+0.04*z*z),0.025,1.0);
    fragColor=vec4(light*weight,0.0);
    density=vec2(-log(max(1.0-alpha,1e-7)),weight);
#else
    fragColor=vec4(light,alpha);
#endif
}
