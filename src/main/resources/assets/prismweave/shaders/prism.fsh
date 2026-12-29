#version 330
#extension GL_ARB_separate_shader_objects : require

// Each variant has its own binding layout. Lighting is linear until the final pass.
layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;
layout(std140) uniform PrismFrame {
    mat4 WorldToView;
    vec4 Sun;          // world direction, clear-sky fraction
    vec4 Aerial;       // fog colour, sky enabled
    vec4 Frame;        // reciprocal size, quality, zero-to-one clip space
    vec4 Timing;       // delta seconds, reset, clock, immersed
    vec4 Tuning;       // lighting, auto exposure, multiplier, bloom
    vec4 Finish;       // saturation, vignette, FXAA weight, light divisor
    vec4 Sampling;     // prefilter, temporal phase, jitter in UV
    vec4 Lighting;     // contact, ambient occlusion, signed difference
    vec4 Temporal;     // history weight, reactive mask, sharpening
    mat4 LastClip;
    mat4 FromClip;
};
uniform sampler2D Scene;
const vec3 Y = vec3(0.2126,0.7152,0.0722);
float sat(float a) { return clamp(a,0.0,1.0); }
float luma(vec3 v) { return dot(v,Y); }
float noise(vec2 p) { return fract(52.982 * fract(dot(p,vec2(0.06711056,0.00583715)))); }
vec3 linearize(vec3 col) { return col*col; }

#if defined(PRISM_LIGHT) || defined(PRISM_RESOLVE) || defined(PRISM_PREFILTER)
layout(std140) uniform Projection { mat4 ProjMat; };
uniform sampler2D Depth;
float depthAt(vec2 uv) { return textureLod(Depth,uv,0.0).r; }
// 26.3 clears depth to zero. Convert the backend's actual clip range before unprojecting.
float distanceAt(float raw) {
    float ndc = mix(2.0*raw-1.0,raw,Frame.w);
    return min(2048.0,ProjMat[3][2]/max(0.000001,ndc+ProjMat[2][2]));
}
vec3 rayAt(vec2 uv) {
    return vec3(((uv-Sampling.zw)*2.0-1.0)/vec2(ProjMat[0][0],ProjMat[1][1]),-1.0);
}
vec3 pointAt(vec2 uv) { return rayAt(uv)*distanceAt(depthAt(uv)); }
vec2 project(vec3 p) { return vec2(ProjMat[0][0],ProjMat[1][1])*p.xy/max(0.001,-p.z)*0.5+0.5+Sampling.zw; }
bool inside(vec2 p) { return all(greaterThan(p,vec2(0.0))) && all(lessThan(p,vec2(1.0))); }
float daylight() { return Sun.w * smoothstep(-0.065,0.16,Sun.y); }
vec3 solar() { return mix(vec3(1.0,0.45,0.19),vec3(1.0,0.95,0.82),smoothstep(0.02,0.58,Sun.y)); }
#endif

#if defined(PRISM_PREFILTER) || defined(PRISM_LIGHT) || defined(PRISM_RESOLVE)
// Use identical integer tile bounds for reduction and reconstruction, including the last partial tile.
ivec2 anchor(ivec2 tile) {
    ivec2 dim=textureSize(Depth,0);
    int s=int(Finish.w);
    return min(tile*s+s/2,dim-1);
}
// Shortest depth derivative per axis avoids bridging foreground silhouettes.
vec3 normalAt(vec2 uv,vec3 p) {
    vec2 h=vec2(Frame.x,0.0), v=vec2(0.0,Frame.y);
    vec3 r=pointAt(uv+h)-p, l=p-pointAt(uv-h);
    vec3 t=pointAt(uv+v)-p, b=p-pointAt(uv-v);
    vec3 n=cross(abs(l.z)<abs(r.z)?l:r,abs(b.z)<abs(t.z)?b:t);
    n*=dot(n,p)>0.0?-1.0:1.0;
    return normalize(n+vec3(0.0,0.0,1e-10));
}
vec2 octWrap(vec2 a) { return (1.0-abs(a.yx))*mix(vec2(-1.0),vec2(1.0),step(vec2(0.0),a)); }
vec2 encodeNormal(vec3 n) {
    n/=max(1e-6,dot(vec3(1.0),abs(n)));
    return n.z>=0.0?n.xy:octWrap(n.xy);
}
vec3 decodeNormal(vec2 a) {
    vec3 n=vec3(a,1.0-abs(a.x)-abs(a.y));
    if(n.z<0.0) n.xy=octWrap(n.xy);
    return normalize(n);
}
#endif

#ifdef PRISM_PREFILTER
void main() {
    if(Tuning.x<0.5) { fragColor=vec4(0.0); return; }
    ivec2 tile=ivec2(gl_FragCoord.xy), center=anchor(tile);
    vec2 uv=(vec2(center)+0.5)*Frame.xy;
    float raw=texelFetch(Depth,center,0).r;
    if(raw<=0.0) { fragColor=vec4(0.0); return; }
    vec3 base=linearize(texelFetch(Scene,center,0).rgb);
    int scale=int(Finish.w);
    if(scale==1 || Sampling.x<0.5) { fragColor=vec4(base,1.0); return; }
    vec3 p=rayAt(uv)*distanceAt(raw), n=normalAt(uv,p);
    vec3 sum=vec3(0.0);
    float mass=0.0, area=0.0;
    for(int y=0;y<scale;y++) for(int x=0;x<scale;x++) {
        ivec2 k=tile*scale+ivec2(x,y);
        if(any(greaterThanEqual(k,textureSize(Depth,0)))) continue;
        area+=1.0;
        float d=texelFetch(Depth,k,0).r;
        if(d<=0.0) continue;
        vec3 q=rayAt((vec2(k)+0.5)*Frame.xy)*distanceAt(d);
        float off=abs(dot(q-p,n))/(0.009-0.002*p.z);
        float w=(1.0-smoothstep(0.5,2.0,off))*(1.0-smoothstep(0.08,0.22,abs(q.z-p.z)/(-p.z)));
        sum+=linearize(texelFetch(Scene,k,0).rgb)*w;
        mass+=w;
    }
    fragColor=vec4(sum/max(1e-5,mass),mass/area);
}
#endif

#ifdef PRISM_LIGHT
layout(location = 1) out vec4 lightFactors;
float contact(vec3 p,vec3 n,vec3 s,float jitter) {
    int count=Frame.z>2.5?12:6;
    float occ=0.0;
    for(int i=0;i<12;i++) {
        if(i>=count) break;
        float u=(float(i)+jitter+0.35)/float(count);
        vec3 q=p+s*(0.025+u*u*2.8);
        vec2 st=project(q);
        if(q.z>=-0.08 || !inside(st)) break;
        // Compare at the actual texel centre. A grazing ray hitting its own ground
        // plane is not a blocker, even if its camera-space depth changes sharply.
        vec2 tap=(floor(st/Frame.xy)+0.5)*Frame.xy;
        vec3 surface=pointAt(tap);
        if(dot(surface-p,n)<0.003-0.00035*p.z) continue;
        float dz=surface.z-q.z;
        float bias=0.02+0.0015*(-p.z);
        occ=max(occ, smoothstep(bias,bias+0.04,dz)*(1.0-smoothstep(0.20,0.58,dz)));
    }
    return occ;
}
void main() {
    lightFactors=vec4(0.0);
    if(Tuning.x<0.5) { fragColor=vec4(0.0); return; }
    ivec2 tile=ivec2(gl_FragCoord.xy);
    vec2 uv=(vec2(anchor(tile))+0.5)*Frame.xy;
    vec4 filtered=texelFetch(Scene,tile,0);
    float d=depthAt(uv);
    float z=distanceAt(d);
    vec3 p=rayAt(uv)*z;
    vec3 sunDir=mat3(WorldToView)*Sun.xyz;
    vec3 correction=vec3(0.0);
    // 相邻像素共用稳定采样方向，随屏幕缓慢转动，不再逐像素随机旋转或逐帧闪烁。
    float seed=.5+.18*sin(6.0*uv.x+4.0*uv.y);
    if(d>0.0 && z<128.0) {
        vec3 normal=normalAt(uv,p);
        int count=Frame.z>2.5?16:(Frame.z>1.5?10:5);
        float angle=seed*6.283185;
        vec2 dir=vec2(cos(angle),sin(angle));
        vec2 radius=abs(vec2(ProjMat[0][0],ProjMat[1][1]))*min(0.26,0.68/z);
        float ao=0.0;
        vec3 bounce=vec3(0.0);
        for(int i=0;i<16;i++) {
            if(i>=count) break;
            dir=mat2(-0.73737,0.67549,-0.67549,-0.73737)*dir;
            float t=(float(i)+0.5)/float(count);
            vec2 st=uv+dir*(Frame.xy*1.5+radius*t*t);
            if(!inside(st)) continue;
            st=(floor(st/Frame.xy)+0.5)*Frame.xy;
            vec3 v=pointAt(st)-p;
            float r2=dot(v,v);
            float cosine=max(0.0,dot(normal,v)*inversesqrt(0.00001+r2)-0.085);
            float w=cosine*max(0.0,1.0-r2*0.42);
            ao+=w;
            vec4 incoming=texelFetch(Scene,ivec2(st/Frame.xy)/int(Finish.w),0);
            bounce+=incoming.rgb*(w*incoming.a);
        }
        float invCount=1.0/float(count);
        float falloff=1.0-smoothstep(44.0,128.0,z);
        vec3 base=filtered.rgb;
        float open=smoothstep(0.015,0.35,luma(base));
        float lambert=max(0.0,dot(normal,sunDir));
        float light=daylight()*lambert*open;
        float shadow=0.0;
        if(Lighting.x>0.5 && Frame.z>1.5 && light>0.015 && z<55.0)
            shadow=contact(p+normal*0.018,normal,sunDir,seed)*(1.0-smoothstep(30.0,55.0,z));
        float confidence=mix(0.55,1.0,filtered.a);
        lightFactors=vec4(falloff*confidence*vec2(light*(0.37-0.78*shadow),Lighting.y*min(0.58,2.2*ao*invCount)),encodeNormal(normal));
        correction=falloff*bounce*invCount*(0.22+0.12*open);
    }
    // Radial integration against the sky mask. Rays stop at the screen boundary.
    float facing=dot(normalize(p),sunDir);
    if(Frame.z>1.5 && daylight()>0.001 && sunDir.z< -0.12 && facing>0.48) {
        vec2 toSun=project(sunDir)-uv;
        float trans=0.0;
        int steps=Frame.z>2.5?24:12;
        for(int i=0;i<24;i++) {
            if(i>=steps) break;
            float t=(float(i)+seed)/float(steps);
            vec2 st=uv+toSun*t*0.88;
            if(!inside(st)) break;
            trans+=(depthAt(st)<0.000001?1.0:0.0)*(1.0-t);
        }
        correction+=solar()*daylight()*smoothstep(0.48,1.0,facing)*smoothstep(1.0,16.0,z)
                  *trans/float(steps)*(0.07+0.13*(1.0-sat(Sun.y)));
    }
    fragColor=vec4(correction,d>0.0?z:0.0);
}
#endif

#ifdef PRISM_RESOLVE
uniform sampler2D Light;
uniform sampler2D Factors;
vec3 relight(vec3 base,vec4 tap,vec4 coefficient) {
    return tap.rgb+base*(solar()*coefficient.x-coefficient.y);
}
vec3 resolveLight(vec2 uv,float z,vec3 base) {
    if(Tuning.x<0.5) return vec3(0.0);
    ivec2 pixel=ivec2(gl_FragCoord.xy);
    if(Finish.w<1.5) return relight(base,texelFetch(Light,pixel,0),texelFetch(Factors,pixel,0));
    ivec2 sz=textureSize(Light,0);
    vec2 at=(vec2(pixel)-floor(Finish.w*0.5))/Finish.w;
    vec2 f=fract(at);
    vec3 total=vec3(0.0), p=rayAt(uv)*z;
    float mass=0.0;
    for(int i=0;i<4;i++) {
        ivec2 k=ivec2(i&1,i>>1);
        ivec2 cell=clamp(ivec2(floor(at))+k,ivec2(0),sz-1);
        vec4 tap=texelFetch(Light,cell,0);
        if((tap.a==0.0)!=(z==0.0)) continue;
        vec4 factors=texelFetch(Factors,cell,0);
        vec2 a=mix(1.0-f,f,vec2(k));
        float w=a.x*a.y;
        if(z>0.0) {
            vec3 q=rayAt((vec2(anchor(cell))+0.5)*Frame.xy)*tap.a;
            float plane=abs(dot(q-p,decodeNormal(factors.zw)))/(0.015+0.002*z);
            w*=(1.0-smoothstep(0.8,3.0,plane))*(1.0-smoothstep(0.06,0.22,abs(tap.a-z)/z));
        }
        total+=relight(base,tap,factors)*w;
        mass+=w;
    }
    // 孤立的极小权重不能被重新放大成完整光照，否则草叶边界会在有光和无光间跳变。
    return total/max(mass,0.18);
}
void main() {
    vec2 uv=texCoord;
    float raw=depthAt(uv), z=distanceAt(raw);
    vec3 ray=normalize(rayAt(uv));
    vec3 world=transpose(mat3(WorldToView))*ray;
    vec3 c=linearize(texture(Scene,uv).rgb);
    vec3 delta=resolveLight(uv,raw>0.0?z:0.0,c);
    if(Lighting.z>0.5) {
        float signal=clamp(luma(delta)*6.0,-1.0,1.0);
        fragColor=vec4(vec3(0.08)+max(0.0,signal)*vec3(1.0,0.68,0.22)+max(0.0,-signal)*vec3(0.18,0.58,1.0),1.0);
        return;
    }
    vec3 lit=max(vec3(0.0),c+delta);
    float alignment=max(0.0,dot(world,Sun.xyz));
    float haze=pow(1.0-sat(abs(world.y)),3.0);
    float day=daylight();
    float rim=pow(alignment,12.0);
    vec3 tint=linearize(Aerial.rgb)*0.78+solar()*day*(0.04+rim*0.24);
    if(raw>0.0) {
        float path=min(z/max(0.2,-ray.z),320.0);
        float density=0.00095+0.00155*(1.0-Sun.w)+0.00085*haze;
        float fog=Aerial.w*(1.0-exp(-density*max(0.0,path-5.0)));
        lit=mix(lit,tint,fog);
    } else {
        lit+=day*solar()*(0.035*haze+0.20*pow(alignment,32.0)+1.20*pow(alignment,256.0));
    }
    float intense=smoothstep(0.65,1.0,max(c.r,max(c.g,c.b)));
    lit+=c*intense*intense*0.55;
    fragColor=vec4(lit,1.0);
}
#endif

#ifdef PRISM_TRACKED
layout(location = 1) out float nextTag;
uniform sampler2D Motion;
uniform sampler2D LastTag;
#endif
#if defined(PRISM_TEMPORAL) || defined(PRISM_TRACKED)
uniform sampler2D Depth;
uniform sampler2D History;
vec3 toYCoCg(vec3 c) { return vec3(dot(c,vec3(0.25,0.5,0.25)),0.5*(c.r-c.b),0.5*c.g-0.25*(c.r+c.b)); }
vec3 fromYCoCg(vec3 c) { return vec3(c.x+c.y-c.z,c.x+c.z,c.x-c.y-c.z); }
// The history grid is stable. Current samples are displaced; reconstruct the centre
// and use a ray through that centre for camera motion, not the jitter vector.
void main() {
    ivec2 at=ivec2(gl_FragCoord.xy), limit=textureSize(Scene,0)-1;
    vec2 offset=Sampling.zw/Frame.xy;
    float raw=texelFetch(Depth,at,0).r;
    bool sky=raw<=0.0;
#ifdef PRISM_TRACKED
    vec4 velocity=texelFetch(Motion,at,0);
    nextTag=sky?0.0:velocity.a;
#endif
    float ndc=mix(2.0*raw-1.0,raw,Frame.w);
    vec4 local=FromClip*vec4((texCoord+Sampling.zw)*2.0-1.0,ndc,1.0);
    float dist=sky?0.0:min(60000.0,1.0/max(local.w,1e-6));
    vec3 lo=vec3(1e10), hi=vec3(-1e10), sum=vec3(0.0), sq=vec3(0.0);
    vec3 now=vec3(0.0);
    float mass=0.0;
    for(int y=-1;y<=1;y++) for(int x=-1;x<=1;x++) {
        ivec2 k=clamp(at+ivec2(x,y),ivec2(0),limit);
        vec3 sampleColor=texelFetch(Scene,k,0).rgb;
        vec3 v=toYCoCg(sampleColor);
        lo=min(lo,v); hi=max(hi,v); sum+=v; sq+=v*v;
        vec2 d=vec2(x,y)-offset;
        float weight=max(0.0,1.0-dot(d,d)*0.86);
        weight*=weight;
        now+=sampleColor*weight;
        mass+=weight;
    }
    now/=max(mass,1e-6);
    fragColor=vec4(now,dist);
    if(Temporal.x<=0.0 || (!sky && local.w<=0.0)) return;
    vec4 old=LastClip*(sky?vec4(local.xyz,0.0):vec4(local.xyz/local.w,1.0));
    vec2 uv;
    float previousDepth;
#ifdef PRISM_TRACKED
    if(nextTag>0.0) {
        // 模型速度已经包含镜头运动。沿视线移动时，上一帧的预期深度也必须换成部件深度。
        if(velocity.z<=0.0) return;
        uv=texCoord+velocity.xy;
        previousDepth=velocity.z;
    } else
#endif
    {
        if(old.w<=0.001) return;
        uv=old.xy/old.w*0.5+0.5;
        previousDepth=old.w;
    }
    if(any(lessThan(uv,Frame.xy*0.5)) || any(greaterThan(uv,1.0-Frame.xy*0.5))) return;
    // A depth-tested bilinear gather never interpolates across a rejected silhouette.
    vec2 pos=uv/Frame.xy-0.5, f=fract(pos);
    vec3 history=vec3(0.0);
    float confidence=0.0;
    float tolerance=0.018+previousDepth*mix(0.037,0.008,Temporal.y);
    for(int i=0;i<4;i++) {
        ivec2 k=ivec2(i&1,i>>1);
        ivec2 source=clamp(ivec2(floor(pos))+k,ivec2(0),limit);
#ifdef PRISM_TRACKED
        // 连深度接近的背景、另一只生物或另一条腿也要拒绝。
        if(texelFetch(LastTag,source,0).r!=nextTag) continue;
#endif
        vec4 tap=texelFetch(History,source,0);
        if((tap.a==0.0)!=sky) continue;
        vec2 a=mix(1.0-f,f,vec2(k));
        float w=a.x*a.y;
        if(!sky) w*=1.0-smoothstep(0.5,1.5,abs(tap.a-previousDepth)/tolerance);
        history+=tap.rgb*w; confidence+=w;
    }
    if(confidence<0.06) return;
    vec3 past=toYCoCg(history/confidence), current=toYCoCg(now);
    vec3 mean=sum/9.0, sigma=sqrt(max(vec3(0.0),sq/9.0-mean*mean));
    vec3 extent=mix(1.8,1.05,Temporal.y)*sigma+vec3(0.001);
    lo=min(current,max(lo,mean-extent)); hi=max(current,min(hi,mean+extent));
    vec3 mid=0.5*(hi+lo), halfWidth=0.5*(hi-lo)+vec3(0.0001);
    vec3 ratio=abs(past-mid)/halfWidth;
    vec3 clipped=mid+(past-mid)/max(1.0,max(ratio.x,max(ratio.y,ratio.z)));
    float change=length(past-current)/(0.045+current.x+2.0*sigma.x);
    float reactive=smoothstep(0.13,0.78,change)*Temporal.y;
    float speed=length((uv-texCoord)/Frame.xy);
    float keep=Temporal.x*(1.0-reactive)*(1.0-0.65*smoothstep(0.5,35.0,speed));
    keep*=smoothstep(0.06,0.85,confidence);
    fragColor=vec4(max(vec3(0.0),mix(now,fromYCoCg(clipped),keep)),dist);
}
#endif

#ifdef PRISM_FLOW_VIEW
uniform sampler2D ParticleFlow;
uniform sampler2D ParticleMoments;
#endif
#if defined(PRISM_MOTION_VIEW) || defined(PRISM_FLOW_VIEW)
uniform sampler2D Motion;
void main() {
    vec4 m=texelFetch(Motion,ivec2(gl_FragCoord.xy),0);
#ifdef PRISM_FLOW_VIEW
    vec4 particle=textureLod(ParticleFlow,texCoord+Sampling.zw,0.0);
    particle.w=textureLod(ParticleMoments,texCoord+Sampling.zw,0.0).g;
    if(particle.w>0.001) m=vec4(particle.xy/particle.w,step(0.95*particle.w,particle.z),1.0);
#endif
    float grey=0.035+0.2*sqrt(sat(luma(texture(Scene,texCoord).rgb)));
    vec3 color=vec3(grey);
    if(m.a>0.0) {
        vec2 pixels=-m.xy/Frame.xy;
        float speed=length(pixels);
        vec2 dir=pixels/max(0.001,speed);
        vec3 hue=vec3(0.5+0.48*dir.x,0.5+0.48*dir.y,0.5-0.48*dir.x);
        color=m.z<=0.0?vec3(1.0,0.75,0.12):mix(vec3(0.44),hue,smoothstep(0.02,2.0,speed));
    }
    fragColor=vec4(color,1.0);
}
#endif

#ifdef PRISM_RESTORE
// Apply bounded detail recovery only to the display copy, never to the history.
void main() {
    vec2 h=Frame.xy;
    vec3 c=texture(Scene,texCoord).rgb;
    if(Temporal.z>0.0) {
        vec3 a=texture(Scene,texCoord+vec2(h.x,0)).rgb;
        vec3 b=texture(Scene,texCoord-vec2(h.x,0)).rgb;
        vec3 d=texture(Scene,texCoord+vec2(0,h.y)).rgb;
        vec3 e=texture(Scene,texCoord-vec2(0,h.y)).rgb;
        vec3 delta=c-0.25*(a+b+d+e);
        vec3 cap=0.17*c+0.004;
        c+=Temporal.z*clamp(delta,-cap,cap);
    }
    fragColor=vec4(max(c,vec3(0.0)),1.0);
}
#endif

#if defined(PRISM_PANEL_VIEW) || defined(PRISM_POST_VIEW)
#define PRISM_OUTPUT
#endif
#if defined(PRISM_ASSET_BASE) || defined(PRISM_ASSET_VIEW)
// 只在素材与原版颜色之间做可逆转换。原尺寸逐像素读取，避免相邻的高亮像素串色。
void main() {
    ivec2 last=ivec2(round(1.0/Frame.xy))-1;
    vec4 pixel=texelFetch(Scene,min(ivec2(gl_FragCoord.xy),last),0);
#ifdef PRISM_ASSET_BASE
    fragColor=vec4(linearize(pixel.rgb),pixel.a);
#else
    vec3 color=mix(clamp(pixel.rgb,0.0,1.0),vec3(0.0),isnan(pixel.rgb));
    fragColor=vec4(sqrt(color),pixel.a);
#endif
}
#endif
#ifdef PRISM_COPY_VIEW
void main() {
    fragColor=texture(Scene,gl_FragCoord.xy*Frame.xy);
}
#endif
#if defined(PRISM_BRIGHT) || defined(PRISM_METER) || defined(PRISM_OUTPUT)
// 大量叠加粒子可能把半精度颜色推到无穷大。隔离坏通道，避免污染泛光、曝光和调色。
vec3 safeHdr(vec3 value) {
    return mix(clamp(value,vec3(0.0),vec3(65504.0)),vec3(0.0),isnan(value));
}
#endif
#ifdef PRISM_BRIGHT
void main() {
    vec2 h=Frame.xy;
    vec3 c=safeHdr(texture(Scene,texCoord+h).rgb)+safeHdr(texture(Scene,texCoord-h).rgb)
          +safeHdr(texture(Scene,texCoord+vec2(h.x,-h.y)).rgb)+safeHdr(texture(Scene,texCoord+vec2(-h.x,h.y)).rgb);
    c*=0.25;
    float peak=max(c.r,max(c.g,c.b));
    float threshold=0.63+0.05*Frame.z;
    float knee=clamp(peak-threshold+0.26,0.0,0.52);
    fragColor=vec4(c*max(peak-threshold,knee*knee/1.04)/max(peak,0.001),1.0);
}
#endif

#ifdef PRISM_BLUR
void main() {
    vec2 h=(0.9+0.16*Frame.z)/vec2(textureSize(Scene,0));
    vec3 c=texture(Scene,texCoord).rgb*4.0;
    c+=texture(Scene,texCoord+h).rgb+texture(Scene,texCoord-h).rgb;
    c+=texture(Scene,texCoord+vec2(h.x,-h.y)).rgb+texture(Scene,texCoord+vec2(-h.x,h.y)).rgb;
    c+=texture(Scene,texCoord+vec2(2.0*h.x,0.0)).rgb+texture(Scene,texCoord-vec2(2.0*h.x,0.0)).rgb;
    c+=texture(Scene,texCoord+vec2(0.0,2.0*h.y)).rgb+texture(Scene,texCoord-vec2(0.0,2.0*h.y)).rgb;
    fragColor=vec4(c/12.0,1.0);
}
#endif

#ifdef PRISM_METER
uniform sampler2D Previous;
void main() {
    if(Tuning.y<0.5) { fragColor=vec4(1.0); return; }
    float sum=0.0, weights=0.0;
    for(int i=0;i<144;i++) {
        vec2 p=(vec2(i%16,i/16)+0.5)/vec2(16.0,9.0);
        vec2 delta=p-vec2(0.5,0.46);
        float w=exp(-5.0*dot(delta,delta));
        sum+=w*log2(max(0.008,luma(safeHdr(textureLod(Scene,p,0.0).rgb))));
        weights+=w;
    }
    float target=clamp(0.80*exp2(-0.30*(sum/weights+2.8)),0.55,1.65);
    float prev=texture(Previous,vec2(0.5)).r;
    float adapt=1.0-exp(-Timing.x*(target>prev?1.3:3.4));
    float value=mix(prev,target,max(adapt,Timing.y));
    fragColor=vec4(value,value,value,1.0);
}
#endif

#ifdef PRISM_OUTPUT
#ifndef PRISM_PANEL_VIEW
uniform sampler2D Bloom;
uniform sampler2D Halo;
uniform sampler2D Exposure;
#endif
vec3 film(vec3 c) {
    vec3 curve=(c*(2.51*c+0.03))/(c*(2.43*c+0.59)+0.14);
    return clamp(mix(c/(c+0.72),curve,0.78),0.0,1.0);
}
void main() {
    vec2 pixel=gl_FragCoord.xy;
#if defined(PRISM_PANEL_VIEW) || defined(PRISM_POST_VIEW)
    ivec2 size=textureSize(Scene,0), halfSize=size/2;
    ivec2 p=ivec2(pixel), side=ivec2(greaterThanEqual(p,halfSize));
    // 奇数宽高多出的一行或一列留给上方或右侧，不让其余像素错位。
    int panel=side.x+2*(1-side.y);
#ifdef PRISM_PANEL_VIEW
    if(panel!=int(Lighting.w)) discard;
#endif
    pixel=vec2(p-side*halfSize+size/4)+0.5;
#endif
    // HDR 和输出同尺寸，直接取原像素。插值坐标的细小误差会把高亮点混进邻格。
    vec2 uv=pixel*Frame.xy;
    vec3 hdr=safeHdr(texelFetch(Scene,ivec2(pixel),0).rgb);
    if(Lighting.z>0.5) { fragColor=vec4(clamp(hdr,0.0,1.0),1.0); return; }
#ifdef PRISM_PANEL_VIEW
    float exposure=1.0;
#else
    vec3 glow=textureLod(Bloom,uv,0.0).rgb*0.24+textureLod(Halo,uv,0.0).rgb*0.76;
    float bloom=Tuning.w;
    float exposure=texture(Exposure,vec2(0.5)).r*Tuning.z;
#ifdef PRISM_POST_VIEW
    if(side.x==0) exposure=1.0;
    if(side.y==1) bloom=0.0;
#endif
    hdr+=glow*(0.09+0.055*Frame.z)*bloom;
#endif
    vec3 c=film(hdr*exposure);
    float y=luma(c);
    vec3 shadows=vec3(0.93,0.99,1.08);
    vec3 highlights=vec3(1.04,1.01,0.96);
    c*=mix(shadows,highlights,smoothstep(0.02,0.64,y));
    c=mix(vec3(luma(c)),c,1.055*Finish.x);
    vec2 v=uv*(1.0-uv);
    float peripheral=1.0-sat(16.0*v.x*v.y);
    c*=1.0-peripheral*peripheral*(Frame.z>2.5?0.18:0.075)*Finish.y;
    c=pow(max(vec3(0.0),c),vec3(1.0/2.2));
    c+=(noise(pixel)-0.5)/255.0;
    fragColor=vec4(clamp(c,0.0,1.0),1.0);
}
#endif

#ifdef PRISM_FXAA
// Directional filter on display-referred colour, before GUI composition.
vec3 sampleAA(vec2 p) { return textureLod(Scene,p,0.0).rgb; }
void main() {
    vec2 h=Frame.xy;
    vec3 center=sampleAA(texCoord);
    float nw=luma(sampleAA(texCoord-h));
    float ne=luma(sampleAA(texCoord+vec2(h.x,-h.y)));
    float sw=luma(sampleAA(texCoord+vec2(-h.x,h.y)));
    float se=luma(sampleAA(texCoord+h));
    float low=min(luma(center),min(min(nw,ne),min(sw,se)));
    float high=max(luma(center),max(max(nw,ne),max(sw,se)));
    if(high-low<max(0.04,high*0.125)) { fragColor=vec4(center,1.0); return; }
    vec2 dir=vec2(sw+se-nw-ne,nw+sw-ne-se);
    float damping=max((nw+ne+sw+se)/32.0,1.0/128.0);
    dir=clamp(dir/(min(abs(dir.x),abs(dir.y))+damping),vec2(-6.0),vec2(6.0))*h;
    vec3 nearColor=0.5*(sampleAA(texCoord-dir/6.0)+sampleAA(texCoord+dir/6.0));
    vec3 wideColor=nearColor*0.5+0.25*(sampleAA(texCoord-dir*0.5)+sampleAA(texCoord+dir*0.5));
    float y=luma(wideColor);
    vec3 filtered=(y<low || y>high)?nearColor:wideColor;
    fragColor=vec4(mix(center,filtered,Finish.z),1.0);
}
#endif
