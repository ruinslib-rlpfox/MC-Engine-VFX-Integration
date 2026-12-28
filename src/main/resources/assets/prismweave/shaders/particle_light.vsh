#version 330
#extension GL_ARB_separate_shader_objects : require
layout(std140) uniform PrismFrame { mat4 WorldToView; vec4 Sun; vec4 Aerial; vec4 Frame; vec4 Timing; };
layout(std140) uniform Projection { mat4 ProjMat; };
layout(std140) uniform BlockLight { vec4 Settings; vec4 LightTint; vec4 Jitter; };
layout(location=0) flat out vec4 lamp;
layout(location=1) flat out vec3 powerRGB;
uniform sampler2D Winners;
uniform sampler2D Spheres;
uniform sampler2D Energy;
const vec2 corners[6]=vec2[6](vec2(-1,-1),vec2(1,-1),vec2(1,1),vec2(-1,-1),vec2(1,1),vec2(-1,1));
void main() {
    gl_Position=vec4(2,2,2,1);
    int index=gl_VertexIndex/6;
    int id=int(texelFetch(Winners,ivec2(index%64,index/64),0).w)-1;
    if (id<0) return;
    ivec2 cell=ivec2(id%256,id/256);
    lamp=texelFetch(Spheres,cell,0);
    powerRGB=texelFetch(Energy,cell,0).rgb;
    vec3 p=lamp.xyz;
    float z=-p.z, radius=lamp.w;
    vec2 corner=corners[gl_VertexIndex%6];
    vec2 bounds=vec2(1);
    vec2 middle=vec2(0);
    if (z>radius+0.01) {
        vec2 scale=vec2(ProjMat[0][0],ProjMat[1][1]);
        // 取观察点到球面的切线，靠近镜头时也不必处理整个外接立方体的投影。
        float denom=z*z-radius*radius;
        middle=scale*p.xy*z/denom;
        bounds=abs(scale)*radius*sqrt(p.xy*p.xy+denom)/denom+Frame.xy;
    }
    gl_Position=vec4(middle+corner*bounds,0.5,1.0);
}
