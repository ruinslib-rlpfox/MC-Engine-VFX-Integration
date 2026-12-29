#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location = 0) in vec4 oldClip;
layout(location = 1) flat in float tag;
layout(location = 0) out vec4 motion;
layout(std140) uniform MotionFrame {
    mat4 ShiftedProjection;
    mat4 ViewRotation;
    mat4 PreviousStable;
    vec4 PixelJitter;
};
uniform sampler2D Depth;
void main() {
    // 只保留与最终可见表面吻合的片元。背面、镂空区域和墙后的模型不能覆盖地形。
    float scene=texelFetch(Depth,ivec2(gl_FragCoord.xy),0).r;
    if(scene<=0.0 || abs(scene-gl_FragCoord.z)>max(0.00000018,scene*0.000035)) discard;
    motion=vec4(0.0,0.0,0.0,abs(tag));
    if(tag<0.0 || oldClip.w<=0.001) return;
    vec2 previous=oldClip.xy/oldClip.w*0.5+0.5;
    if(any(lessThan(previous,vec2(0.0))) || any(greaterThan(previous,vec2(1.0)))) return;
    vec2 current=gl_FragCoord.xy*PixelJitter.xy-PixelJitter.zw;
    motion=vec4(previous-current,min(oldClip.w,60000.0),tag);
}
