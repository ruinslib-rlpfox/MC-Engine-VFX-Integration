#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) in vec3 viewPos;
layout(location=1) in vec3 viewNormal;
layout(location=2) in vec2 uv;
layout(location=3) in vec4 tint;
layout(location=4) flat in float materialTier;
layout(location=0) out vec4 fragColor;
void main() {
    if(tint.a<0.006) discard;
    vec3 normal=normalize(viewNormal+vec3(0.0,0.0,1e-8));
    float rim=1.0-abs(dot(normal,normalize(viewPos)));
    float life=materialTier;
    vec3 hue=mix(vec3(0.48,0.17,1.06),vec3(0.06,0.87,1.16),smoothstep(0.51,1.0,life));
    float silk=0.92+0.08*cos(uv.y*51.0+14.0*life);
    vec3 rgb=mix(hue,hue+vec3(0.48,0.54,0.62),rim*rim);
    fragColor=vec4(rgb*silk,tint.a*life*(0.06+0.29*rim*rim));
}
