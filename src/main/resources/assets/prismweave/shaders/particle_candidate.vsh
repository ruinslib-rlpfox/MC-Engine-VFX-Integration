#version 330
#extension GL_ARB_separate_shader_objects : require
layout(std140) uniform PrismFrame { mat4 WorldToView; vec4 Sun; vec4 Aerial; vec4 Frame; vec4 Timing; };
layout(std140) uniform Projection { mat4 ProjMat; };
layout(std140) uniform BlockLight { vec4 Settings; vec4 LightTint; vec4 Jitter; };
uniform sampler2D Depth;
layout(location=0) flat out vec4 sphere;
layout(location=1) flat out vec4 energy;
#ifdef LIGHT_GPU
uniform sampler2D PositionAge;
layout(std140) uniform Emitter {
    vec4 OriginCount; vec4 StepInfo; vec4 Spawn; vec4 Forces; vec4 Shape; vec4 InitialVelocity;
    vec4 AccelerationCount; vec4 StartColor; vec4 EndColor; vec4 Evolution; vec4 Contact; vec4 GridOffset;
    vec4 Fields[24]; uvec4 Solid[32]; vec4 VmHeader; vec4 VmCode[96]; vec4 EventConfig; vec4 EventMotion; vec4 EventColor;
};
#else
layout(location=0) in vec4 Center;
layout(location=2) in vec4 Tint;
layout(location=3) in vec4 PriorCenter;
#ifdef CSV_INSTANCE
layout(location=1) in vec4 Axes;
layout(location=4) in vec4 PriorAxes;
#else
layout(location=1) in vec4 Corner;
layout(location=4) in vec2 PriorCorner;
#endif
#endif
void main() {
    gl_PointSize=1.0;
    gl_Position=vec4(2,2,2,1);
#ifdef LIGHT_GPU
    int index=gl_VertexIndex, width=textureSize(PositionAge,0).x;
    // 小批全查，大批保留起步阶段的前 64 个槽，余下 192 个等距覆盖到末槽。
    int slot=index<64?index:64+(index-64)*(int(OriginCount.w)-65)/191;
    if (OriginCount.w<=256.0) slot=index;
    vec4 state=texelFetch(PositionAge,ivec2(slot%width,slot/width),0);
    if (!(state.w>=0.0 && state.w<Spawn.x)) return;
    float age=state.w/Spawn.x;
    vec4 tint=mix(StartColor,EndColor,age);
    tint.a*=smoothstep(0.0,0.06,age)*(1.0-smoothstep(0.58,1.0,age));
    vec3 center=OriginCount.xyz+state.xyz;
#else
#ifdef CSV_INSTANCE
    int index=gl_InstanceIndex;
#else
    if (gl_VertexIndex%6!=0) return;
    int index=gl_VertexIndex/6;
#endif
    vec4 tint=Tint;
    vec3 center=Center.xyz;
#endif
    vec3 p=mat3(WorldToView)*center;
    float z=-p.z, radius=Settings.x;
    float fade=(1.0-smoothstep(24.0,32.0,length(p)))*smoothstep(0.08,0.30,z);
    if (!(fade>0.0 && tint.a>0.0)) return;
    vec3 rgb=LightTint.rgb*(Settings.w>1.5?vec3(1):tint.rgb);
    vec3 power=clamp(rgb,0.0,8.0)*(fade*Settings.y*Settings.z*clamp(tint.a,0.0,1.0));
    vec2 scale=vec2(ProjMat[0][0],ProjMat[1][1]);
    // 光心出屏不等于光球出屏。用四个侧平面的球距裁掉完全无贡献者。
    vec2 margin=z+radius*sqrt(1.0+scale*scale)-abs(scale*p.xy);
    if (any(lessThanEqual(margin,vec2(0)))) return;
    vec2 uv=0.5+0.5*scale*p.xy/z+Jitter.xy;
    float raw=textureLod(Depth,uv,0).r;
    float ndc=mix(raw*2.0-1.0,raw,Frame.w);
    float gap=ProjMat[3][2]/max(1e-6,ndc+ProjMat[2][2])-z;
    // 中心没有接收面时降低优先级，但保留照到邻近墙角或地面的可能。
    float receiver=raw>0.0?0.20+0.80*smoothstep(-0.10,0.0,gap)*(1.0-smoothstep(0.80*radius,radius,gap)):0.20;
    float area=radius*radius/(radius*radius+dot(p,p));
    vec2 edge=clamp(margin/(2.0*radius*sqrt(1.0+scale*scale)),0.0,1.0);
    float score=dot(power,vec3(0.28,0.49,0.23))*area*receiver*edge.x*edge.y;
    if (!(score>0.0) || isinf(score)) return;
    // 保留连续分数，上一帧的优先权只在预选时计入，不影响实际投光。
    energy=vec4(power,score);
    sphere=vec4(p,radius);
    int dst=int(Jitter.z)+index;
    gl_Position=vec4((vec2(dst%256,dst/256)+0.5)*2.0/vec2(256,Jitter.w)-1.0,0.5,1.0);
}
