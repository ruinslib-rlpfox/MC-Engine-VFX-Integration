#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) in vec2 texCoord;
layout(location=0) out vec4 result;
layout(std140) uniform Projection { mat4 ProjMat; };
layout(std140) uniform PrismFrame { mat4 WorldToView; vec4 Sun; vec4 Aerial; vec4 Frame; vec4 Timing; };
uniform sampler2D Glow0;
#ifndef PROBE_SINGLE
uniform sampler2D Glow1;
#endif
#ifdef PROBE_THIRD
uniform sampler2D Glow2;
#endif
#ifdef PROBE_FOURTH
uniform sampler2D Glow3;
#endif
#ifdef PROBE_FINE
uniform sampler2D Fine0;
layout(std140) uniform ProbePages { ivec4 Pages; };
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
float samplePage(sampler2D image,int code) {
    if(code==0) return 0.0;
    ivec2 size=ivec2(round(1.0/Frame.xy));
    ivec2 stepSize=(size+3)/4;
    for(int i=0;i<16;i++) {
        vec2 st=(floor(gl_FragCoord.xy)+(vec2(i%4,i/4)+0.5)*0.25)/vec2(64,36);
        ivec2 p=min(ivec2(st*vec2(size)),size-1);
        ivec2 fp=(code>>16)==0?p:pageAt(p,p/stepSize,stepSize,code);
        if(fp.x<0) continue;
        float z=texelFetch(image,fp,0).a;
        if(z>0.0) return z;
    }
    return 0.0;
}
#ifndef PROBE_SINGLE
uniform sampler2D Fine1;
#endif
#ifdef PROBE_THIRD
uniform sampler2D Fine2;
#endif
#ifdef PROBE_FOURTH
uniform sampler2D Fine3;
#endif
#endif
// 每格每层一票；两个通道同时有样本时交错选取，避免对重叠区域重复计票。
float sampleDepth(sampler2D image, bool reduced) {
    ivec2 size=textureSize(image,0);
    float a=0.0;
    for(int i=0;i<16;i++) {
        vec2 st=(floor(gl_FragCoord.xy)+(vec2(i%4,i/4)+0.5)*0.25)/vec2(64,36);
        a=texelFetch(image,min(ivec2(st*vec2(size)),size-1),0).a;
        if(a>0.0) break;
    }
    if(!reduced || a<=0.0) return a;
    float raw=1.0/(a*a);
    return ProjMat[3][2]/max(1e-6,mix(2.0*raw-1.0,raw,Frame.w)+ProjMat[2][2]);
}
void main() {
    bool reduced=any(notEqual(textureSize(Glow0,0),ivec2(round(1.0/Frame.xy))));
    result=vec4(sampleDepth(Glow0,reduced),0,0,0);
#ifndef PROBE_SINGLE
    result.y=sampleDepth(Glow1,reduced);
#endif
#ifdef PROBE_THIRD
    result.z=sampleDepth(Glow2,reduced);
#endif
#ifdef PROBE_FOURTH
    result.w=sampleDepth(Glow3,reduced);
#endif
#ifdef PROBE_FINE
    // 只在逻辑屏幕坐标取样，不让图集空位参与投票。
    vec4 detail=vec4(0);
    detail.x=samplePage(Fine0,Pages[0]);
#ifndef PROBE_SINGLE
    detail.y=samplePage(Fine1,Pages[1]);
#endif
#ifdef PROBE_THIRD
    detail.z=samplePage(Fine2,Pages[2]);
#endif
#ifdef PROBE_FOURTH
    detail.w=samplePage(Fine3,Pages[3]);
#endif
    bool alternate=((int(gl_FragCoord.x)+int(gl_FragCoord.y))&1)==0;
    for(int i=0;i<4;i++) if(detail[i]>0.0 && (alternate || result[i]<=0.0)) result[i]=detail[i];
#endif
}
