#version 330
#extension GL_ARB_separate_shader_objects : require
// 每个实例对应一个原始槽。运动只写一次，队列阶段按通道分别写回。
uniform sampler2D WorkList;
uniform sampler2D OldPosition;
#ifdef EVENT_POOL
uniform sampler2D OldEvent;
layout(std140) uniform Emitter {
    vec4 OriginCount; vec4 StepInfo; vec4 Spawn; vec4 Forces; vec4 Shape;
    vec4 InitialVelocity; vec4 AccelerationCount; vec4 StartColor; vec4 EndColor; vec4 Evolution;
    vec4 Contact; vec4 GridOffset; vec4 Fields[24]; uvec4 Solid[32]; vec4 VmHeader; vec4 VmCode[96];
    vec4 EventConfig; vec4 EventMotion; vec4 EventColor;
};
#endif
layout(location=0) out vec2 texCoord;
void main(){
    gl_PointSize=1.0;
    texCoord=vec2(0);
    int i=gl_InstanceIndex;
    int slot=int(texelFetch(WorkList,ivec2(i%1024,i/1024),0).r);
#ifdef EVENT_POOL
    ivec2 size=textureSize(OldEvent,0);
    slot=slot*int(Forces.w)+gl_VertexIndex;
#else
    if(gl_VertexIndex!=0){gl_Position=vec4(2,2,2,1);return;}
    ivec2 size=textureSize(OldPosition,0);
#endif
    gl_Position=vec4((vec2(slot%size.x,slot/size.x)+0.5)*2.0/vec2(size)-1.0,0,1);
}
