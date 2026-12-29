#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location = 0) in vec4 Center;
layout(location = 2) in vec4 Tint;
#ifdef CSV_INSTANCE
layout(location=1) in vec4 Axes;
layout(location=3) in vec4 PriorCenter;
layout(location=4) in vec4 PriorAxes;
const vec2 corners[6]=vec2[6](vec2(-1,-1),vec2(1,-1),vec2(1,1),vec2(-1,-1),vec2(1,1),vec2(-1,1));
#else
layout(location = 1) in vec4 Corner;
#if defined(CSV_HISTORY) || defined(PARTICLE_DEMAND)
layout(location=3) in vec4 PriorCenter;
layout(location=4) in vec2 PriorCorner;
#endif
#endif
#ifdef PARTICLE_TRACK
layout(std140) uniform ParticleCamera { mat4 LastView; mat4 LastProjection; vec4 HistoryInfo; };
layout(location=5) out vec4 oldClip;
#endif
layout(location = 0) out vec2 uv;
layout(location = 1) out vec4 emission;
layout(location = 2) out float relativeAge;
layout(location = 3) out float particleEvent;
layout(location = 4) out float areaScale;
#ifndef PARTICLE_DEMAND
layout(std140) uniform ParticleMaterial {
    vec4 TintColor; vec4 Response; vec4 Mapping; vec4 Program; vec4 Code[64]; vec4 ParticleFilter; ivec4 Page;
};
int tileAt(vec4 clip) {
    vec2 pixel=(clip.xy/max(clip.w,1e-7)*0.5+0.5)*vec2(Page.xy);
    ivec2 cell=clamp(ivec2(floor(pixel/vec2((Page.xy+3)/4))),ivec2(0),ivec2(3));
    return cell.x+cell.y*4;
}
int countBits(int x) {
    x=x-((x>>1)&0x5555);
    x=(x&0x3333)+((x>>2)&0x3333);
    x=(x+(x>>4))&0x0f0f;
    return (x+(x>>8))&255;
}
layout(location=6) flat out ivec2 atlasShift;
void packSprite(int tile,int channel) {
    atlasShift=ivec2(0);
    int cols=Page.z>>16;
    if(channel!=4 || cols==0) return;
    int mask=Page.z&65535;
    int slot=countBits(mask&((1<<tile)-1));
    ivec2 stepSize=(Page.xy+3)/4;
    ivec2 pitch=stepSize+16;
    ivec2 extent=pitch*ivec2(cols,(countBits(mask)+cols-1)/cols);
    atlasShift=ivec2(slot%cols,slot/cols)*pitch+8-ivec2(tile%4,tile/4)*stepSize;
    vec2 edge=(gl_Position.xy+gl_Position.w)*vec2(Page.xy)+2.0*vec2(atlasShift)*gl_Position.w;
    gl_Position.xy=edge/vec2(extent)-gl_Position.w;
}

#endif
layout(std140) uniform PrismFrame {
    mat4 WorldToView;
    vec4 Sun;
    vec4 Aerial;
    vec4 Frame;
    vec4 Timing;
};
layout(std140) uniform Projection { mat4 ProjMat; };
#ifndef PARTICLE_DEMAND
layout(std140) uniform ParticleLighting { vec4 LightMode; vec4 EmissiveColor; vec4 SpriteMotion; vec4 SpriteSheet; };
float footprint(float radius,float scale,float w,float pixelHeight,int channel) {
    float diameter=abs(radius*scale)/max(Frame.y*w,1e-8);
    float pitch=channel==0?pixelHeight:mix(Frame.y,1.0/ceil(0.5/Frame.y-0.001),smoothstep(2.0,5.0,diameter));
    // 仅收紧有四点覆盖的加色软圆。两条通道在分流边界共用半尺寸足迹。
    if (LightMode.x>0.5 && Program.w>=16384.0 && Program.z==0.0 && Mapping.y<0.5 && Response.w<0.0) {
        float compact=0.48*(1.0-smoothstep(4.0,8.0,Response.z))*(1.0-smoothstep(2.0,4.0,diameter));
        pitch=mix(pitch,Frame.y,compact);
    }
    return 3.0*pitch*max(w,0.0)/max(abs(scale),1e-6);
}
#endif
void main() {
#ifdef CSV_INSTANCE
    vec2 side=corners[gl_VertexIndex];
    vec4 Corner=vec4(Axes.xy*side.x+Axes.zw*side.y,side);
#ifdef PARTICLE_TRACK
    vec2 PriorCorner=PriorAxes.xy*side.x+PriorAxes.zw*side.y;
#endif
#endif
    vec3 view = mat3(WorldToView) * Center.xyz;
    areaScale=1.0;
#ifdef PARTICLE_DEMAND
    gl_PointSize=1.0;
    vec4 clip=ProjMat*vec4(view,1);
    float radius=sqrt(0.5*dot(Corner.xy,Corner.xy));
    bool hit=gl_VertexIndex%6==0 && clip.w>0.0 && radius*abs(ProjMat[1][1])<=4.25*Frame.y*clip.w
        && all(lessThanEqual(abs(clip.xy),clip.w*(vec2(1)+10.0*Frame.xy)));
    float bin=min(64.0,floor(clip.w));
    ivec2 size=ivec2(round(1.0/Frame.xy));
    vec2 pixel=(clip.xy/max(clip.w,1e-7)*0.5+0.5)*vec2(size);
    ivec2 cell=clamp(ivec2(floor(pixel/vec2((size+3)/4))),ivec2(0),ivec2(3));
    bin+=65.0*float(cell.x+4*cell.y);
    gl_Position=hit?vec4((bin+0.5)*2.0/1040.0-1.0,0,0.5,1):vec4(2,2,2,1);
#else
    int flags=int(ParticleFilter.w);
    int channel=flags&6;
    vec4 centerClip=ProjMat*vec4(view,1);
    float centerW=centerClip.w;
    int tile=tileAt(centerClip);
    float lower=float(int(Program.w)&127),upper=float((int(Program.w)>>7)&127);
    bool smallSprite=(Page.z&(1<<tile))!=0 && sqrt(0.5*dot(Corner.xy,Corner.xy))*abs(ProjMat[1][1])<=4.0*Frame.y*max(centerW,0.0);
    if((channel!=0 && smallSprite!=(channel==4)) ||
       centerW<lower || (upper>0.0 && centerW>=upper)) {
        gl_Position=vec4(2,2,2,1);
        return;
    }
    float pixelHeight=Frame.y;
#ifdef PARTICLE_HALF
    pixelHeight=1.0/ceil(0.5/Frame.y-0.001);
#endif
    if (ParticleFilter.z>0.5) {
        float w=(ProjMat*vec4(view,1)).w;
        float r2=dot(Corner.xy,Corner.xy)*0.5;
        float floorRadius=footprint(sqrt(r2),ProjMat[1][1],w,pixelHeight,channel);
        areaScale=r2/max(r2+floorRadius*floorRadius,1e-16);
    }
    view.xy += Corner.xy*inversesqrt(max(areaScale,1e-12));
    gl_Position = ProjMat * vec4(view, 1.0);
#ifdef PARTICLE_TRACK
    vec3 p=(LastView*vec4(PriorCenter.xyz,1)).xyz;
    float priorR2=dot(PriorCorner,PriorCorner)*0.5;
    float priorW=(LastProjection*vec4(p,1)).w;
    float floorR=footprint(sqrt(priorR2),LastProjection[1][1],priorW,pixelHeight,channel);
    p.xy+=PriorCorner*sqrt(1.0+floorR*floorR/max(priorR2,1e-16));
    oldClip=PriorCenter.w>0.5?LastProjection*vec4(p,1):vec4(0);
    gl_Position.xy+=2.0*ParticleFilter.xy*gl_Position.w;
#endif
    packSprite(tile,channel);
    uv = Corner.zw;
    emission = Tint;
    particleEvent = 0.0;
    relativeAge = 0.0; // Snapshot CSV does not contain a lifetime.
#endif
}
