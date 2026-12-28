#version 330
#extension GL_ARB_separate_shader_objects : require
#ifdef LIST_SCATTER
layout(location=0) flat in float source;
layout(location=0) out float result;
void main(){result=source;}
#else
layout(location=0) in vec2 texCoord;
layout(std140) uniform ListInfo { ivec4 Range;
#ifdef LIST_MASK
    ivec4 Pages;
#endif
}; // 起点、候选数、扫描步长、每实例顶点数（0 为平面）
#if defined(LIST_MASK) || defined(LIST_WORK)
#ifdef LIST_MASK
layout(std140) uniform PrismFrame { mat4 WorldToView; vec4 Sun; vec4 Aerial; vec4 Frame; vec4 Timing; };
layout(std140) uniform Projection { mat4 ProjMat; };
#endif
layout(std140) uniform Emitter {
    vec4 OriginCount; vec4 StepInfo; vec4 Spawn; vec4 Forces; vec4 Shape;
    vec4 InitialVelocity; vec4 AccelerationCount; vec4 StartColor; vec4 EndColor; vec4 Evolution;
    vec4 Contact; vec4 GridOffset; vec4 Fields[24]; uvec4 Solid[32]; vec4 VmHeader; vec4 VmCode[96];
    vec4 EventConfig; vec4 EventMotion; vec4 EventColor;
};
uniform sampler2D PositionAge;
uniform sampler2D EventAge;
uniform sampler2D LaunchType;
layout(location=0) out vec4 result;
layout(location=1) out vec4 masks;
int lane=0;
#ifdef LIST_WORK
// 模拟不能按相机裁剪。已死亡的接收器仍可能有余焰，或在本步被上游再次点燃。
bool visible(int q) {
    int w=textureSize(PositionAge,0).x;
    if(texelFetch(PositionAge,ivec2(q%w,q/w),0).w>=0.0) return true;
    w=textureSize(LaunchType,0).x;
    int kind=int(texelFetch(LaunchType,ivec2(q%w,q/w),0).w);
    if(kind>0 && (kind & int(Shape.z))!=0) return true;
    if(EventConfig.y>0.0){
        w=textureSize(EventAge,0).x;
        for(int k=0;k<int(Forces.w);k++){
            int i=q*int(Forces.w)+k;
            if(texelFetch(EventAge,ivec2(i%w,i/w),0).w>=0.0) return true;
        }
    }
    return false;
}
#else

bool visible(int q) {
    int slots=int(OriginCount.w), slot=q%slots, child=q/slots-1;
    int lanes=max(1,int(Forces.w));
    int i=child<0?slot:slot*lanes+child%lanes;
    int width=child<0?textureSize(PositionAge,0).x:textureSize(EventAge,0).x;
    ivec2 cell=ivec2(i%width,i/width);
    vec4 p=child<0?texelFetch(PositionAge,cell,0):texelFetch(EventAge,cell,0);
    float life=child<0?Spawn.x:EventConfig.z;
    if (!(p.w>=0.0 && p.w<life)) return false;
    if (Range.x>=0 && Range.w>0) return true; // 未烘焙包围球的网格不能按精灵半径裁剪。
    float r=Shape.x*mix(1.0,Evolution.x,p.w/life);
    if (child>=0) {
        vec3 launch=texelFetch(LaunchType,cell,0).xyz;
        if(Range.x<0) {
            // 与绘制共用相同的环形偏移，否则同一事件的子粒子会被分到错误的深度。
            float phase=float(slot%128)*2.399963+float(child/lanes)*6.2831853/EventConfig.y;
            vec3 axis=dot(launch,launch)>1e-8?normalize(launch):vec3(0,1,0);
            vec3 side=normalize(cross(axis,abs(axis.y)<0.9?vec3(0,1,0):vec3(1,0,0)));
            launch+=(side*cos(phase)+cross(axis,side)*sin(phase))*EventMotion.y;
        }
        p.xyz+=launch*p.w;
        p.y+=0.5*EventMotion.z*p.w*p.w;
        // 一圈子粒子共享保守包围球，不必重复求三角函数。
        r=Range.x<0?EventMotion.w*(1.0-0.75*p.w/life):EventMotion.w+abs(EventMotion.y)*p.w;
    }
    vec4 clip=ProjMat*vec4(mat3(WorldToView)*(OriginCount.xyz+p.xyz),1);
    lane=0;
    if(Range.x<0) {
        for(int k=0;k<3;k++) {
            int edge=(Range.w>>(7*k))&127;
            if(edge>0 && clip.w>=float(edge)) lane++;
        }
        if((Range.w&(1<<21))!=0) {
            if((lane>=2)!=((Range.w&(1<<22))!=0)) return false;
            ivec2 size=ivec2(round(1.0/Frame.xy));
            vec2 pixel=(clip.xy/max(clip.w,1e-7)*0.5+0.5)*vec2(size);
            ivec2 cell=clamp(ivec2(floor(pixel/vec2((size+3)/4))),ivec2(0),ivec2(3));
            bool allocated=(Pages[lane]&(1<<(cell.x+4*cell.y)))!=0;
            lane=lane%2;
            if(allocated && abs(r)*abs(ProjMat[1][1])<=4.0*Frame.y*max(clip.w,0.0)) lane+=2;
        }
    }
    float radius=1.415*abs(r);
    if(clip.w+radius<=0.0) return false;
    vec2 pad=abs(vec2(ProjMat[0][0],ProjMat[1][1]))*radius+vec2(radius)+8.0*Frame.xy*max(clip.w,0.0);
    return all(lessThanEqual(abs(clip.xy),vec2(clip.w)+pad));
}
#endif
void main(){
    int base=(int(gl_FragCoord.x)+int(gl_FragCoord.y)*256)*16;
    ivec4 bits=ivec4(0), counts=ivec4(0);
    int first=Range.x<0?~Range.x:Range.x;
    for(int i=0;i<16 && base+i<Range.y;i++) {
        if(!visible(first+base+i)) continue;
        bits[lane]|=1<<i;
        counts[lane]++;
    }
    masks=vec4(bits);
    result=vec4(counts);
}
#else
uniform sampler2D Prefix;
vec4 entry(int i){return texelFetch(Prefix,ivec2(i%256,i/256),0);}
#ifdef LIST_SCAN
layout(location=0) out vec4 result;
void main(){
    int i=int(gl_FragCoord.x)+int(gl_FragCoord.y)*256;
    result=entry(i);
    for(int j=1;j<16 && i>=Range.z*j;j++) result+=entry(i-Range.z*j);
}
#else
layout(location=0) out uvec4 result;
void main(){
    vec4 last=entry((Range.y-1)/16);
    uint n=uint(last.x);
    if(Range.x<0) {
        int channel=int(gl_FragCoord.x);
        uint offset=0u;
        for(int k=0;k<channel;k++) offset+=uint(last[k]);
        result=uvec4(6u*uint(last[channel]),1u,6u*offset,0u);
        return;
    }
    result=Range.w!=0?uvec4(uint(abs(Range.w)),n,0u,0u):uvec4(n*6u,1u,0u,0u);
}
#endif
#endif
#endif
