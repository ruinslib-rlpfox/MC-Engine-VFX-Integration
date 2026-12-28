#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) in vec2 texCoord;
layout(location=0) out vec4 fragColor;
uniform sampler2D Accum;
uniform sampler2D Density;
uniform sampler2D Glow;
#ifdef PARTICLE_FINE
uniform sampler2D FineAccum;
uniform sampler2D FineDensity;
uniform sampler2D FineGlow;
vec4 fineSum;
float fineDensity;
vec3 fineGlow;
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
void loadFine(ivec2 at,float weight) {
    ivec2 stepSize=(Page.xy+3)/4;
    int cols=Page.z>>16;
    ivec2 low=cols==0?ivec2(0):max(at-8,ivec2(0))/stepSize;
    ivec2 high=cols==0?ivec2(0):min((at+8)/stepSize,ivec2(3));
    for(int y=low.y;y<=high.y;y++) for(int x=low.x;x<=high.x;x++) {
        ivec2 fp=cols==0?at:pageAt(at,ivec2(x,y),stepSize,Page.z);
        if(fp.x<0) continue;
        vec2 optical=texelFetch(FineDensity,fp,0).rg;
        fineSum+=weight*vec4(texelFetch(FineAccum,fp,0).rgb,optical.g);
        fineDensity+=weight*optical.r;
        fineGlow+=weight*texelFetch(FineGlow,fp,0).rgb;
    }
}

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
vec4 sampleLayer(ivec2 p,vec3 glow) {
    vec2 optical=texelFetch(Density,p,0).rg;
    return combine(vec4(texelFetch(Accum,p,0).rgb,optical.g),optical.r,glow);
}
#ifdef PARTICLE_HALF
uniform sampler2D Depth;
void main() {
    ivec2 size=textureSize(Accum,0), world=textureSize(Depth,0);
#ifdef PARTICLE_FINE
    fineSum=vec4(0); fineDensity=0.0; fineGlow=vec3(0);
    loadFine(ivec2(gl_FragCoord.xy),1.0);
#endif
    vec2 pos=gl_FragCoord.xy*vec2(size)/vec2(world)-0.5;
    vec2 t=fract(pos);
    float center=texelFetch(Depth,ivec2(gl_FragCoord.xy),0).r;
    vec4 sum=vec4(0);
    float total=0.0;
    for(int i=0;i<4;i++) {
        ivec2 offset=ivec2(i%2,i/2);
        ivec2 p=clamp(ivec2(floor(pos))+offset,ivec2(0),size-1);
        ivec2 source=((2*p+1)*world)/(2*size);
        float z=texelFetch(Depth,source,0).r;
        vec2 bilinear=mix(1.0-t,t,vec2(offset));
        vec4 glow=texelFetch(Glow,p,0);
        float matchDepth=1.0-smoothstep(0.025,0.12,abs(z-center)/max(max(z,center),1e-7));
        // 新像素的墙更近：只有最远贡献也在墙前才放行。0.2% 余量覆盖半精度舍入。
        if(center>z && glow.a>0.0) matchDepth=center*glow.a*glow.a<0.998?1.0:0.0;
        float w=bilinear.x*bilinear.y*matchDepth;
        if(w<=0.0) continue;
        sum+=w*sampleLayer(p,glow.rgb);
        total+=w;
    }
    fragColor=total<1e-5?combine(vec4(0),0.0,vec3(0)):sum/total;
}
#else
void main() {
    ivec2 p=ivec2(gl_FragCoord.xy);
    fragColor=sampleLayer(p,texelFetch(Glow,p,0).rgb);
}
#endif
