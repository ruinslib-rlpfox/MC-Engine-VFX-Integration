#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) in vec3 Point;
layout(location=1) in vec4 TrailUV;
layout(location=2) in vec2 Decor;
layout(std140) uniform Projection { mat4 ProjMat; };
layout(std140) uniform PrismFrame { mat4 WorldToView; };
layout(location=0) out vec4 uv;
layout(location=1) flat out int kind;
void main() {
    vec3 view=mat3(WorldToView)*Point;
    view.xy+=TrailUV.xy*Decor.y;
    gl_Position=ProjMat*vec4(view,1.0);
    uv=TrailUV;
    kind=int(Decor.x);
}
