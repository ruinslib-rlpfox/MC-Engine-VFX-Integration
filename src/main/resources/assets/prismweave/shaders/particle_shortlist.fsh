#version 330
#extension GL_ARB_separate_shader_objects : require
layout(std140) uniform BlockLight { vec4 Settings; vec4 LightTint; vec4 Jitter; };
layout(std140) uniform PrismFrame { mat4 WorldToView; vec4 Sun; vec4 Aerial; vec4 Frame; vec4 Timing; };
uniform sampler2D Energy;
uniform sampler2D Spheres;
uniform sampler2D Previous;
layout(location=0) out vec4 winners;
void main() {
    // 每组最多两个老名额。组内先比较索引，再校验空间连续性，避免把复用槽视作旧灯。
    int lane=int(gl_FragCoord.x);
    vec4 a=texelFetch(Previous,ivec2(lane,0),0), b=texelFetch(Previous,ivec2(lane,1),0);
    bool keep=Settings.x>0.5 && Timing.y<0.5;
    winners=vec4(0);
    for (int i=lane;i<int(Jitter.z);i+=64) {
        ivec2 cell=ivec2(i%256,i/256);
        float score=texelFetch(Energy,cell,0).a;
        if (score<=0.0) continue;
        float key=float(i+1);
        if (keep && (a.w==key || b.w==key)) {
            vec3 old=a.w==key?a.xyz:b.xyz;
            vec4 lamp=texelFetch(Spheres,cell,0);
            vec3 delta=lamp.xyz-old;
            float tolerance=clamp(0.5*lamp.w,0.25,1.5);
            if (dot(delta,delta)<tolerance*tolerance) score*=1.15;
        }
        if (score>winners.x) {
            winners.zw=winners.xy;
            winners.xy=vec2(score,float(i));
        } else if (score>winners.z) winners.zw=vec2(score,float(i));
    }
}
