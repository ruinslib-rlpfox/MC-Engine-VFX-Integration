#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) in vec2 texCoord;
layout(location=0) out vec4 color;
layout(std140) uniform Projection { mat4 ProjMat; };
layout(std140) uniform PrismFrame { mat4 WorldToView; vec4 Sun; vec4 Aerial; vec4 Frame; vec4 Timing; };
layout(std140) uniform LocalScene { vec4 GridOrigin; uvec4 Cells[686]; };
uniform sampler2D WorldDepth;
uniform sampler2D SunMap;
void main() {
    float raw=textureLod(WorldDepth,texCoord,0.0).r;
    float ndc=mix(2.0*raw-1.0,raw,Frame.w);
    float z=ProjMat[3][2]/max(0.000001,ndc+ProjMat[2][2]);
    vec2 xy=(2.0*texCoord-1.0+ProjMat[2].xy)/vec2(ProjMat[0][0],ProjMat[1][1]);
    vec3 p=GridOrigin.xyz-7.0+transpose(mat3(WorldToView))*vec3(xy,-1.0)*z;
    vec3 n=cross(dFdx(p),dFdy(p));
    n*=inversesqrt(max(dot(n,n),1e-16));
    if(dot(n,p+7.0-GridOrigin.xyz)>0.0) n=-n;
    float light=smoothstep(0.02,0.25,Sun.y)*Sun.w*smoothstep(0.0,0.3,dot(n,Sun.xyz));
    if(raw<=0.0 || light<=0.0 || GridOrigin.w<0.5 || any(greaterThan(abs(p),vec3(6.8)))) discard;
    ivec3 cell=ivec3(floor(p+7.0+0.06*n));
    int i=cell.x+14*(cell.y+14*cell.z);
    light*=smoothstep(6.0,15.0,float(Cells[i/4][i%4]&15u));
    vec2 st=vec2(dot(p.xy,vec2(Sun.y,-Sun.x)),p.z)/12.0+0.5;
    if(light<=0.0 || any(greaterThan(abs(st-0.5),vec2(0.49)))) discard;
    float receiver=dot(p,Sun.xyz);
    float blocked=0.0,contact=0.0;
    bool closeShadow=fract(GridOrigin.w)>=0.5;
    vec2 uv=st*vec2(textureSize(SunMap,0))-0.5;
    for(int y=-1;y<=2;y++) for(int x=-1;x<=2;x++) {
        vec2 weight=max(vec2(0.0),2.0-abs(vec2(x,y)-fract(uv)));
        vec2 caster=texelFetch(SunMap,ivec2(floor(uv))+ivec2(x,y),0).rg;
        if(caster.r<=0.0) continue;
        float gap=(caster.r-0.5)*16.0-receiver;
        if(closeShadow && gap>0.0) {
            float separation=(0.5-caster.g)*16.0-receiver;
            vec2 sharp=max(weight-1.0,vec2(0.0));
            contact+=sharp.x*sharp.y*(1.0-smoothstep(0.025,0.38,abs(separation)));
        }
        blocked+=weight.x*weight.y*smoothstep(0.008,0.05,gap)*(1.0-smoothstep(4.5,7.0,gap));
    }
    color=vec4(0.0,0.0,0.0,light*(0.46*blocked/16.0+0.26*contact));
}
