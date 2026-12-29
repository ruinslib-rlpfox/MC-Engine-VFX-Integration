#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location = 0) in vec3 CurrentPosition;
layout(location = 1) in vec3 PreviousPosition;
layout(location = 2) in float PartTag;
layout(std140) uniform MotionFrame {
    mat4 ShiftedProjection;
    mat4 ViewRotation;
    mat4 PreviousStable;
    vec4 PixelJitter;
};
layout(location = 0) out vec4 oldClip;
layout(location = 1) flat out float tag;
void main() {
    gl_Position=ShiftedProjection*(ViewRotation*vec4(CurrentPosition,1.0));
    // 每帧的部件坐标已经相对于各自相机，不能再加一次相机位移。
    oldClip=PreviousStable*vec4(PreviousPosition,1.0);
    tag=PartTag;
}
