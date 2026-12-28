#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) in vec2 texCoord;
layout(location=0) out vec4 snapshot;
layout(std140) uniform Projection { mat4 ProjMat; };
layout(std140) uniform PrismFrame { mat4 WorldToView; vec4 Sun; vec4 Aerial; vec4 Frame; vec4 Timing; };
uniform sampler2D Canvas;
uniform sampler2D WorldDepth;
uniform sampler2D LastScene;
layout(std140) uniform ReflectionCamera { mat4 PreviousClip; vec4 History; };
// 在反射射线命中的场景坐标上积累辐射亮度，绝不对模型轮廓或最终着色做拖尾混合。
vec3 accumulate(vec3 current,float z) {
    if(History.x<=0.0 || z<=0.0 || z>128.0) return current;
    vec2 ray=(2.0*texCoord-1.0+ProjMat[2].xy)/vec2(ProjMat[0][0],ProjMat[1][1]);
    vec3 p=transpose(mat3(WorldToView))*vec3(ray,-1.0)*z;
    vec4 old=PreviousClip*vec4(p,1.0);
    if(old.w<=0.05) return current;
    vec2 st=0.5+0.5*old.xy/old.w;
    if(any(greaterThanEqual(abs(st-0.5),vec2(0.5)))) return current;
    ivec2 size=textureSize(LastScene,0);
    vec2 q=st*vec2(size)-0.5;
    vec3 sum=vec3(0); float total=0.0;
    for(int i=0;i<4;i++) {
        ivec2 xy=ivec2(floor(q))+ivec2(i&1,i>>1);
        if(any(lessThan(xy,ivec2(0))) || any(greaterThanEqual(xy,size))) continue;
        vec4 hit=texelFetch(LastScene,xy,0);
        if(hit.a<=0.0) continue;
        vec2 w=1.0-abs(vec2(xy)-q);
        float dz=abs(hit.a-old.w)/(0.025+0.007*old.w);
        float weight=w.x*w.y*(1.0-smoothstep(0.4,1.0,dz));
        sum+=weight*hit.rgb; total+=weight;
    }
    if(total<0.1) return current;
    vec3 past=sum/total,lo=current,hi=current;
    vec2 pixel=1.0/vec2(textureSize(Canvas,0));
    for(int i=0;i<4;i++) {
        vec2 d=i<2?vec2(1,0):vec2(0,1);
        vec3 c=textureLod(Canvas,texCoord+d*pixel*(i%2==0?1.0:-1.0),0.0).rgb;
        lo=min(lo,c); hi=max(hi,c);
    }
    float change=length(past-current)/(0.18+length(current)+length(past));
    float trust=History.x*total*(1.0-smoothstep(0.12,0.55,change));
    return mix(current,clamp(past,lo-0.012,hi+0.012),trust);
}
void main() {
    float raw=textureLod(WorldDepth,texCoord,0.0).r;
    float ndc=mix(2.0*raw-1.0,raw,Frame.w);
    float z=raw<=0.0?0.0:min(2048.0,ProjMat[3][2]/max(0.000001,ndc+ProjMat[2][2]));
    snapshot=vec4(accumulate(textureLod(Canvas,texCoord,0.0).rgb,z),z);
}
