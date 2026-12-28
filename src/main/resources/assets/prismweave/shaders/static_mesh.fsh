#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location = 0) in vec3 viewPos;
layout(location = 1) in vec3 viewNormal;
layout(location = 2) in vec2 uv;
layout(location = 3) in vec4 tint;
layout(location = 0) out vec4 fragColor;
#ifdef MESH_RECEIVER
layout(location = 1) out vec4 receiver;
// 两字节八面体法线，另两字节存 RGB565 底色；第一通道为零只表示非模型。
vec4 packReceiver(vec3 n,vec3 albedo) {
    vec2 oct=n.xy/max(1e-7,abs(n.x)+abs(n.y)+abs(n.z));
    if (n.z<0.0) oct=(1.0-abs(oct.yx))*mix(vec2(-1),vec2(1),greaterThanEqual(oct,vec2(0)));
    ivec3 rgb=ivec3(clamp(albedo,0.0,1.0)*vec3(31,63,31)+0.5);
    int code=(rgb.r<<11)|(rgb.g<<5)|rgb.b;
    return vec4(128.0+127.0*oct,float(code&255),float(code>>8))/255.0;
}
#endif
layout(std140) uniform PrismFrame {
    mat4 WorldToView;
    vec4 Sun;
    vec4 Aerial;
    vec4 Frame;
    vec4 Timing;
};
const float TAU = 6.2831853;
void main() {
    vec3 eye = normalize(-viewPos);
    vec3 n = normalize(viewNormal + vec3(0.0, 0.0, 1e-7));
    if (dot(n, eye) < 0.0) n = -n;
    float rim = pow(1.0-clamp(dot(n, eye), 0.0, 1.0), 3.0);
    vec3 base = tint.rgb * tint.rgb;
    float time = Timing.z;
    vec3 rgb;
    float alpha = 1.0;
#ifdef MESH_BODY
    vec3 sun = mat3(WorldToView) * Sun.xyz;
    float daylight = smoothstep(-0.08, 0.22, Sun.y)*Sun.w;
    vec3 key = normalize(vec3(-0.4, 0.75, 0.52) + 0.55*sun*daylight);
    float diffuse = max(0.0, dot(n, key));
    float specular = pow(max(0.0, dot(n, normalize(eye + key))), 38.0);
    float sheen = 0.5 + 0.5*sin(uv.y*18.0 + n.x*3.0);
    rgb = base*(0.38 + diffuse*(0.75 + daylight*0.45) + 0.18*sheen)
        + mix(vec3(0.24,0.43,0.55),base,0.5)*(specular*1.4 + rim*0.42);
#elif defined(MESH_LIGHT)
    float pulse = 0.5 + 0.5*cos(TAU*(uv.y*1.75 - time*0.5));
    rgb = base*(1.28 + 1.08*pulse) + vec3(0.15,0.68,0.78)*rim;
#else
    // 两股反向水纹、窄流光和掠射光在同一片元中合成；滚动来自共享时钟。
    vec2 flow = uv + vec2(time*0.025, -time*0.20);
    float a = sin(TAU*(flow.y*4.0 + 0.22*sin(TAU*(uv.x*6.0+time*0.25))));
    float b = cos(TAU*(uv.y*8.0 + flow.x*5.0 + time*0.5) + a);
    float caustic = pow(max(0.0, 1.0-abs(a+b)*0.68), 4.0);
    float ribbon = pow(max(0.0, cos(TAU*(uv.y*1.5-time*0.75) + b*0.3)), 12.0);
    rgb = base*(0.48+0.32*a) + vec3(0.02,0.46,0.82)*(0.36+caustic)
        + vec3(0.36,0.97,1.0)*(ribbon + 1.15*rim);
    alpha = clamp(0.28 + 0.18*caustic + 0.23*ribbon + 0.26*rim, 0.0, 0.91)*tint.a;
#endif
    float haze = smoothstep(26.0,128.0,length(viewPos))*0.72;
    fragColor = vec4(mix(rgb,Aerial.rgb*Aerial.rgb,haze),alpha);
#ifdef MESH_RECEIVER
    receiver=packReceiver(n,tint.rgb);
#endif
}
