#version 330
#extension GL_ARB_separate_shader_objects : require
layout(std140) uniform PrismFrame { mat4 WorldToView; vec4 Sun; vec4 Aerial; vec4 Frame; vec4 Timing; };
layout(std140) uniform Projection { mat4 ProjMat; };
layout(std140) uniform BlockLight { vec4 Settings; vec4 LightTint; vec4 Jitter; };
uniform sampler2D Scene;
uniform sampler2D Receivers;
void unpackReceiver(vec4 data,out vec3 normal,out vec3 surface) {
    vec2 oct=(data.xy*255.0-128.0)/127.0;
    normal=vec3(oct,1.0-abs(oct.x)-abs(oct.y));
    if (normal.z<0.0) normal.xy=(1.0-abs(oct.yx))*mix(vec2(-1),vec2(1),greaterThanEqual(oct,vec2(0)));
    normal=normalize(normal);
    ivec2 parts=ivec2(data.zw*255.0+0.5);
    int code=parts.x|(parts.y<<8);
    surface=vec3(code>>11,(code>>5)&63,code&31)/vec3(31,63,31);
}
uniform sampler2D Depth;
layout(location=0) flat in vec4 lamp;
layout(location=1) flat in vec3 powerRGB;
layout(location=0) out vec4 color;
float distanceAt(float raw) {
    float ndc=mix(2.0*raw-1.0,raw,Frame.w);
    return ProjMat[3][2]/max(0.000001,ndc+ProjMat[2][2]);
}
vec3 point(vec2 uv,vec2 scale) {
    float d=distanceAt(textureLod(Depth,uv,0).r);
    return vec3(((uv-Jitter.xy)*2.0-1.0)/scale,-1)*d;
}
void main() {
    vec2 uv=gl_FragCoord.xy*Frame.xy+Jitter.xy;
    vec2 scale=vec2(ProjMat[0][0],ProjMat[1][1]);
    if (textureLod(Depth,uv,0).r<=0.0) discard;
    vec3 p=point(uv,scale), delta=lamp.xyz-p;
    float d2=dot(delta,delta), cutoff=1.0-d2/(lamp.w*lamp.w);
    if (cutoff<=0.0) discard;
    vec2 h=vec2(Frame.x,0),v=vec2(0,Frame.y);
    vec3 a=point(uv+h,scale)-p,b=p-point(uv-h,scale);
    vec3 c=point(uv+v,scale)-p,d=p-point(uv-v,scale);
    vec3 normal=cross(abs(a.z)<abs(b.z)?a:b,abs(c.z)<abs(d.z)?c:d);
    normal*=inversesqrt(max(dot(normal,normal),1e-18));
    if (dot(normal,p)>0.0) normal=-normal;
    // 遮挡仍用几何平面；只替换受光朝向和底色，不能拿背景场景给模型染色。
    vec3 shading=normal, surface;
    vec4 data=Settings.y>0.5?textureLod(Receivers,uv,0):vec4(0);
    if (data.r>0.0) unpackReceiver(data,shading,surface);
    else surface=textureLod(Scene,uv,0).rgb;
    float facing=dot(shading,delta)*inversesqrt(max(d2,0.0025));
    if (facing<=0.0) discard;
    // 沿表面到光心取四个深度样本。跳过同一平面，墙前景不能被后面的点照亮。
    float visibility=1.0;
    for (int i=1;i<=4;i++) {
        vec3 q=p+delta*(0.25*float(i));
        vec2 st=0.5+Jitter.xy+0.5*scale*q.xy/(-q.z);
        if (any(lessThan(st,vec2(0))) || any(greaterThanEqual(st,vec2(1)))) break;
        vec2 tap=(floor(st/Frame.xy)+0.5)*Frame.xy;
        vec3 hit=point(tap,scale);
        float bias=0.012-0.001*p.z;
        if (dot(hit-p,normal)>bias) visibility=min(visibility,1.0-smoothstep(bias,bias+0.06,hit.z-q.z));
    }
    if (data.r>0.0) visibility*=1.0-0.72*smoothstep(26.0,128.0,length(p));
    color=vec4(powerRGB*(0.06+surface*surface)*(visibility*facing*cutoff*cutoff/(1.0+d2)),0.0);
}
