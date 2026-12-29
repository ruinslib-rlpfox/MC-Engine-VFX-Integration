#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location = 0) in vec3 MeshPosition;
layout(location = 1) in vec2 MeshUV;
layout(location = 2) in vec3 MeshNormal;
layout(location = 3) in vec4 MeshTint;
layout(location = 4) in vec4 ColumnX;
layout(location = 5) in vec4 ColumnY;
layout(location = 6) in vec4 ColumnZ;
layout(location = 7) in vec4 Origin;
layout(std140) uniform Projection { mat4 ProjMat; };
layout(location = 0) out vec3 viewPos;
layout(location = 1) out vec3 viewNormal;
layout(location = 2) out vec2 uv;
layout(location = 3) out vec4 tint;
void main() {
    mat4 modelView = mat4(ColumnX, ColumnY, ColumnZ, Origin);
    vec4 view = modelView * vec4(MeshPosition, 1.0);
    gl_Position = ProjMat * view;
    viewPos = view.xyz;
    viewNormal = normalize(mat3(modelView) * MeshNormal);
    uv = MeshUV;
    tint = MeshTint;
}
