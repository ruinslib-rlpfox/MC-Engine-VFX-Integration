#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) in vec2 texCoord;
layout(location=0) out vec4 color;
layout(location=1) out vec4 history;
layout(std140) uniform ParticleCamera { mat4 LastView; mat4 LastProjection; vec4 HistoryInfo; };
uniform sampler2D Accum;
uniform sampler2D Density;
uniform sampler2D Glow;
uniform sampler2D Flow;
uniform sampler2D Moments;
uniform sampler2D Past;
uniform sampler2D Past1;
uniform sampler2D Past2;
uniform sampler2D Past3;
float moment;
#ifdef PARTICLE_HALF
uniform sampler2D Depth;
#endif
#ifdef PARTICLE_FINE
uniform sampler2D FineAccum;
uniform sampler2D FineDensity;
uniform sampler2D FineGlow;
vec4 fineSum;
float fineDensity;
vec3 fineGlow;
#endif
vec4 combine(vec4 sum,float density,vec3 glow) {
#ifdef PARTICLE_FINE
    sum+=fineSum;
    density+=fineDensity;
    glow+=fineGlow;
#endif
    float a=1.0-exp(-min(16.0,density));
    vec3 light=clamp(min(sum.rgb,vec3(65504))/max(sum.a,1e-6),0.0,256.0);
    return vec4(mix(min(glow,vec3(60000)),light,a),a);
}
#ifdef PARTICLE_FINE
uniform sampler2D FineFlow;
uniform sampler2D FineMoments;
layout(std140) uniform PageInfo { ivec4 Page; };
int countBits(int x) {
    x=x-((x>>1)&0x5555);
    x=(x&0x3333)+((x>>2)&0x3333);
    x=(x+(x>>4))&0x0f0f;
    return (x+(x>>8))&255;
}
ivec2 pageAt(ivec2 p,ivec2 cell,ivec2 stepSize,int code) {
    int tile=cell.x+4*cell.y;
    if((code&(1<<tile))==0) return ivec2(-1);
    int cols=code>>16;
    int slot=countBits(code&((1<<tile)-1));
    return p-cell*stepSize+8+ivec2(slot%cols,slot/cols)*(stepSize+16);
}
vec4 fineFlow;
void loadFine(ivec2 at,float weight) {
    ivec2 stepSize=(Page.xy+3)/4;
    int cols=Page.z>>16;
    ivec2 low=cols==0?ivec2(0):max(at-8,ivec2(0))/stepSize;
    ivec2 high=cols==0?ivec2(0):min((at+8)/stepSize,ivec2(3));
    for(int y=low.y;y<=high.y;y++) for(int x=low.x;x<=high.x;x++) {
        ivec2 fp=cols==0?at:pageAt(at,ivec2(x,y),stepSize,Page.z);
        if(fp.x<0) continue;
        vec2 optical=texelFetch(FineDensity,fp,0).rg;
        vec2 moments=texelFetch(FineMoments,fp,0).rg;
        fineSum+=weight*vec4(texelFetch(FineAccum,fp,0).rgb,optical.g);
        fineDensity+=weight*optical.r;
        moment+=weight*moments.r;
        fineGlow+=weight*texelFetch(FineGlow,fp,0).rgb;
        fineFlow+=weight*vec4(texelFetch(FineFlow,fp,0).rgb,moments.g);
    }
}

#endif
vec4 compose(ivec2 p,vec3 glow){
    vec2 optical=texelFetch(Density,p,0).rg;
    return combine(vec4(texelFetch(Accum,p,0).rgb,optical.g),optical.r,glow);
}
vec4 current(ivec2 p){ return compose(p,texelFetch(Glow,p,0).rgb); }
void main(){
    ivec2 size=textureSize(Flow,0);
    color=history=vec4(0);
    moment=0.0;
#ifdef PARTICLE_HALF
    ivec2 world=textureSize(Depth,0);
    vec2 uvNow=gl_FragCoord.xy/vec2(world)+HistoryInfo.zw;
#ifdef PARTICLE_FINE
    ivec2 centerPixel=ivec2(gl_FragCoord.xy);
    vec2 displacement=HistoryInfo.zw*vec2(world);
    vec2 fraction=clamp(abs(displacement),0.0,1.0);
    float surface=texelFetch(Depth,centerPixel,0).r;
    fineSum=vec4(0); fineDensity=0.0; fineGlow=vec3(0);
    fineFlow=vec4(0);
    float accepted=0.0;
    // 直接插值会将墙后的光点和速度带到前景。逐点验深度，所有属性共用同一组权重。
    for(int j=0;j<4;j++) {
        ivec2 side=ivec2(j%2,j/2);
        vec2 axis=mix(1.0-fraction,fraction,vec2(side));
        float weight=axis.x*axis.y;
        if(weight<=0.0) continue;
        ivec2 at=clamp(centerPixel+side*ivec2(sign(displacement)),ivec2(0),world-1);
        float zFine=texelFetch(Depth,at,0).r;
        if(surface>zFine && surface-zFine>max(1e-8,surface*0.002)) continue;
        loadFine(at,weight);
        accepted+=weight;
    }
    float normalizer=1.0/max(accepted,1e-6);
    moment*=normalizer;
    fineSum*=normalizer; fineDensity*=normalizer; fineGlow*=normalizer; fineFlow*=normalizer;
#endif
    vec2 pos=uvNow*vec2(size)-0.5;
    vec2 t=fract(pos);
    ivec2 p=clamp(ivec2(floor(pos+0.5)),ivec2(0),size-1);
    float center=texelFetch(Depth,clamp(ivec2(uvNow*vec2(world)),ivec2(0),world-1),0).r;
    vec4 flow=vec4(0),now=vec4(0);
    vec4 lo=vec4(65504),hi=vec4(0);
    float total=0.0,baseMoment=0.0;
    for(int i=0;i<4;i++) {
        ivec2 offset=ivec2(i%2,i/2);
        ivec2 tap=clamp(ivec2(floor(pos))+offset,ivec2(0),size-1);
        ivec2 source=((2*tap+1)*world)/(2*size);
        float z=texelFetch(Depth,source,0).r;
        vec2 bilinear=mix(1.0-t,t,vec2(offset));
        vec4 glow=texelFetch(Glow,tap,0);
        float matchDepth=1.0-smoothstep(0.025,0.12,abs(z-center)/max(max(z,center),1e-7));
        // 颜色、运动、历史裁剪共用遮挡检查，不能借用墙后粒子的速度。
        if(center>z && glow.a>0.0) matchDepth=center*glow.a*glow.a<0.998?1.0:0.0;
        float w=bilinear.x*bilinear.y*matchDepth;
        if(w<=0.0) continue;
        vec2 moments=texelFetch(Moments,tap,0).rg;
        flow+=w*vec4(texelFetch(Flow,tap,0).rgb,moments.g);
        baseMoment+=w*moments.r;
        vec4 c=compose(tap,glow.rgb);
        lo=min(lo,c);hi=max(hi,c);
        now+=w*c;
        total+=w;
    }
    if(total<1e-5) {
        now=combine(vec4(0),0.0,vec3(0));
        lo=hi=now;
        flow=vec4(0);
    } else {
        now/=total;
        flow/=total;
        moment+=baseMoment/total;
    }
#ifdef PARTICLE_FINE
    flow+=fineFlow;
#endif
    if(!(flow.w>0.0)) return;
#else
    ivec2 p=ivec2(gl_FragCoord.xy);
    vec2 moments=texelFetch(Moments,p,0).rg;
    vec2 shift=HistoryInfo.zw*vec2(size);
    if(moments.g<=0.0 && all(equal(shift,vec2(0)))) return;
    ivec2 q=clamp(p+ivec2(sign(shift)),ivec2(0),size-1);
    vec2 a=abs(shift);
    // 抖动会将细光点的覆盖推入邻格。颜色与运动按同一组权重重建，不能只看中心。
    ivec2 px=ivec2(q.x,p.y), py=ivec2(p.x,q.y);
    moments=mix(mix(moments,texelFetch(Moments,px,0).rg,a.x),
                mix(texelFetch(Moments,py,0).rg,texelFetch(Moments,q,0).rg,a.x),a.y);
    if(!(moments.g>0.0)) return;
    moment=moments.r;
    vec4 flow=mix(mix(texelFetch(Flow,p,0),texelFetch(Flow,px,0),a.x),
                  mix(texelFetch(Flow,py,0),texelFetch(Flow,q,0),a.x),a.y);
    flow.w=moments.g;
    vec4 now=mix(mix(current(p),current(px),a.x),mix(current(py),current(q),a.x),a.y);
#endif
    color=history=now;
    if(HistoryInfo.x<=0.0 || flow.w<1e-5 || any(isinf(flow)) || any(isnan(flow)) || isnan(moment) || isinf(moment)) return;
    float mean=flow.z/flow.w;
    int src=int(floor(mean+0.5))-1;
    if(src<0 || src>=4 || abs(mean-float(src+1))>0.06) return;
    if((int(LastView[0].x)&(1<<src))==0) return;
    // 一、二阶矩共同拒绝重叠来源，防止层 1 和层 3 的平均值误命中层 2。
    float variance=moment/flow.w-mean*mean;
    if(abs(variance)>0.065) return;
    bool migrated=src!=int(LastView[0].y) || LastView[0].z>0.5;
    vec2 delta=flow.xy/flow.w, uv=texCoord+delta;
    if(any(lessThan(uv,vec2(0))) || any(greaterThan(uv,vec2(1)))) return;
    vec4 old;
    if(src==0) old=textureLod(Past,uv,0.0);
    else if(src==1) old=textureLod(Past1,uv,0.0);
    else if(src==2) old=textureLod(Past2,uv,0.0);
    else old=textureLod(Past3,uv,0.0);
    if(any(isnan(old)) || any(isinf(old)) || dot(old,vec4(1))<=0.0) return;
#ifdef PARTICLE_FINE
    // 四个普通样本都混入同一个高清值，孤立光点会令 lo == hi，历史完全失效。
    // 只对有可靠运动且仍有当前覆盖的慢速细点放宽相对亮度区间，空通道不能凭空长出颜色。
    float speed=length(delta*vec2(world));
    float share=clamp(fineFlow.w/max(flow.w,1e-6),0.0,1.0);
    float stable=share*(1.0-smoothstep(0.5,4.0,speed));
    vec4 margin=now*(0.24*stable);
    lo=min(lo,now-margin);
    hi=max(hi,now+margin);
    hi.a=min(hi.a,1.0);
#endif
#ifndef PARTICLE_HALF
    vec4 lo=now,hi=now;
    for(int i=0;i<4;i++){
        ivec2 dir=(i<2?ivec2(1,0):ivec2(0,1))*(i%2==0?1:-1);
        vec4 c=current(clamp(p+dir,ivec2(0),size-1));
        lo=min(lo,c);hi=max(hi,c);
    }
#endif
    vec4 diff=abs(old-now)/(abs(old)+abs(now)+0.04);
    float reactive=max(diff.a,dot(diff.rgb,vec3(0.25,0.5,0.25)));
    if(migrated && reactive>0.45) return;
    float weight=min(migrated?0.50:0.82,HistoryInfo.x)*(1.0-smoothstep(0.1,0.85,reactive)*HistoryInfo.y);
    weight*=1.0-smoothstep(12.0,80.0,length(delta*vec2(textureSize(Past,0))));
    // 纯加色的 alpha 一直是零，不能用它判断亮点是否已熄灭。旧的绝对阈值还会
    // 把半尺寸摊薄后的暗部误判成稳定区域，反复插值使核心变暗、边缘残留。
    if (now.a==0.0 && HistoryInfo.y>0.0) {
        if (old.a>0.0) return;
        float strength=smoothstep(0.0,0.5,HistoryInfo.y);
        float peak=max(now.r,max(now.g,now.b));
        vec3 change=abs(old.rgb-now.rgb)/max(max(old.rgb,now.rgb),vec3(max(1e-6,peak*0.025)));
        float contrast=max(change.r,max(change.g,change.b));
        float trust=1.0-smoothstep(0.08,0.50,contrast);
        float speedPx=length(delta*vec2(textureSize(Past,0)));
        trust*=1.0-0.85*smoothstep(0.5,5.0,speedPx);
#ifdef PARTICLE_HALF
        // 采样足迹被墙边截断，不从无遮挡的旧画面补回光能。
        trust*=smoothstep(0.90,1.0,total);
#endif
        weight*=mix(1.0,trust,strength);
        vec3 safeOld=clamp(old.rgb,now.rgb*0.90,now.rgb*1.10);
        old.rgb=mix(old.rgb,safeOld,strength);
    }
    color=history=mix(now,clamp(old,lo,hi),weight);
}
