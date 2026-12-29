#version 330
#extension GL_ARB_separate_shader_objects : require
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
#ifdef PARTICLE_LIST
uniform sampler2D LiveList;
#endif
#ifdef PARTICLE_TRACK
uniform sampler2D PastPosition;
layout(std140) uniform ParticleCamera { mat4 LastView; mat4 LastProjection; vec4 HistoryInfo; };
layout(location=5) out vec4 oldClip;
#endif
uniform sampler2D PositionAge;
#ifndef PARTICLE_DEMAND
uniform sampler2D VelocityMeta;
#endif
uniform sampler2D EventAge;
uniform sampler2D LaunchType;
layout(std140) uniform PrismFrame {
    mat4 WorldToView;
    vec4 Sun;
    vec4 Aerial;
    vec4 Frame;
    vec4 Timing;
};
layout(std140) uniform Projection { mat4 ProjMat; };
layout(std140) uniform Emitter {
    vec4 OriginCount;
    vec4 StepInfo;
    vec4 Spawn;
    vec4 Forces;
    vec4 Shape;
    vec4 InitialVelocity;
    vec4 AccelerationCount;
    vec4 StartColor;
    vec4 EndColor;
    vec4 Evolution;
    vec4 Contact;
    vec4 GridOffset;
    vec4 Fields[24];
    uvec4 Solid[32];
    vec4 VmHeader;
    vec4 VmCode[96];
    vec4 EventConfig;
    vec4 EventMotion;
    vec4 EventColor;
};
// 两条通道在直径 4 像素处使用相同的滤波半径，避免切换时亮度阶跃。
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
const vec2 corners[6] = vec2[6](vec2(-1,-1), vec2(1,-1), vec2(1,1), vec2(-1,-1), vec2(1,1), vec2(-1,1));
void main() {
    particleEvent = 0.0;
#ifdef PARTICLE_DEMAND
    gl_PointSize=1.0;
    int quad=gl_VertexIndex;
#else
    int quad = gl_VertexIndex / 6;
#endif
#ifdef PARTICLE_LIST
    if((int(ParticleFilter.w)&1)!=0) quad=int(texelFetch(LiveList,ivec2(quad%1024,quad/1024),0).r);
#endif
    int slot = quad % int(OriginCount.w);
    int child = quad / int(OriginCount.w) - 1;
    int width = child < 0 ? textureSize(PositionAge,0).x : textureSize(EventAge,0).x;
    int lanes = max(1,int(Forces.w));
    int index = child < 0 ? slot : slot*lanes + child%lanes;
    if (child >= 0) child /= lanes;
    ivec2 cell = ivec2(index % width, index / width);
    vec4 state = child < 0 ? texelFetch(PositionAge,cell,0) : texelFetch(EventAge,cell,0);
    uv = corners[gl_VertexIndex % 6];
    float lifetime = child < 0 ? Spawn.x : EventConfig.z;
    relativeAge = clamp(state.w / lifetime, 0.0, 1.0);
    if (state.w < 0.0 || state.w >= lifetime) {
        emission = vec4(0.0);
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        return;
    }
#ifdef PARTICLE_TRACK
    float dt=HistoryInfo.w;
    vec4 prior=child<0?texelFetch(PastPosition,cell,0):vec4(state.xyz,state.w-dt);
    bool valid=dt>=0.0 && prior.w>=0.0 && abs(prior.w+dt-state.w)<0.0001;
#endif
    float t = relativeAge;
    float angle = Shape.y * state.w + float(slot % 128) * 2.399963;
    float radius;
    if (child >= 0) {
        vec4 launch = texelFetch(LaunchType,cell,0);
        particleEvent = abs(launch.w);
        if (VmHeader.w==1.0) {
            if (particleEvent!=4.0) { emission=vec4(0); gl_Position=vec4(2,2,2,1); return; }
            launch.xyz=vec3(0,EventMotion.x,0);
        }
        float phase = float(slot % 128)*2.399963 + float(child)*6.2831853/EventConfig.y;
        vec3 axis = dot(launch.xyz,launch.xyz) > 1e-8 ? normalize(launch.xyz) : vec3(0,1,0);
        vec3 side = normalize(cross(axis,abs(axis.y) < 0.9 ? vec3(0,1,0) : vec3(1,0,0)));
        vec3 drift = (side*cos(phase)+cross(axis,side)*sin(phase))*EventMotion.y;
#ifdef PARTICLE_TRACK
        prior.xyz+=(launch.xyz+drift)*prior.w;
        prior.y+=0.5*EventMotion.z*prior.w*prior.w;
        if(dt>0.0 && state.w<=dt+0.00001) valid=false;
#endif
        state.xyz += (launch.xyz+drift)*state.w;
        state.y += 0.5*EventMotion.z*state.w*state.w;
        radius = EventMotion.w*(1.0-0.75*t);
        emission = EventColor;
        emission.a *= 1.0-smoothstep(0.1,1.0,t);
    } else {
#ifndef PARTICLE_DEMAND
        if (Shape.z > 0.0) particleEvent = float(int(texelFetch(VelocityMeta,cell,0).w) >> 18);
#endif
        radius = Shape.x*mix(1.0,Evolution.x,t);
        emission = mix(StartColor,EndColor,t);
        emission.a *= smoothstep(0.0,0.06,t)*(1.0-smoothstep(0.58,1.0,t));
    }
    float c = cos(angle), s = sin(angle);
    vec3 view = mat3(WorldToView) * (OriginCount.xyz + state.xyz);
    areaScale = 1.0;
#ifdef PARTICLE_DEMAND
    vec4 clip=ProjMat*vec4(view,1);
    bool hit=clip.w>0.0 && abs(radius)*abs(ProjMat[1][1])<=4.25*Frame.y*clip.w
        && all(lessThanEqual(abs(clip.xy),clip.w*(vec2(1)+10.0*Frame.xy)));
    float bin=min(64.0,floor(clip.w));
    ivec2 size=ivec2(round(1.0/Frame.xy));
    vec2 pixel=(clip.xy/max(clip.w,1e-7)*0.5+0.5)*vec2(size);
    ivec2 bucket=clamp(ivec2(floor(pixel/vec2((size+3)/4))),ivec2(0),ivec2(3));
    bin+=65.0*float(bucket.x+4*bucket.y);
    gl_Position=hit?vec4((bin+0.5)*2.0/1040.0-1.0,0,0.5,1):vec4(2,2,2,1);
#else
    int flags=int(ParticleFilter.w);
    int channel=flags&6;
    vec4 centerClip=ProjMat*vec4(view,1);
    float centerW=centerClip.w;
    int tile=tileAt(centerClip);
    float lower=float(int(Program.w)&127),upper=float((int(Program.w)>>7)&127);
    bool smallSprite=(Page.z&(1<<tile))!=0 && abs(radius)*abs(ProjMat[1][1])<=4.0*Frame.y*max(centerW,0.0);
    if(((flags&1)==0 && channel!=0 && smallSprite!=(channel==4)) ||
       ((flags&8)==0 && (centerW<lower || (upper>0.0 && centerW>=upper)))) {
        gl_Position=vec4(2,2,2,1);
        return;
    }
    float pixelHeight=Frame.y;
#ifdef PARTICLE_HALF
    pixelHeight=1.0/ceil(0.5/Frame.y-0.001);
#endif
    if (ParticleFilter.z > 0.5) {
        // 投影半径太小时扩展采样足迹，按面积抵消亮度增益。
        float w = (ProjMat * vec4(view,1)).w;
        float floorRadius=footprint(radius,ProjMat[1][1],w,pixelHeight,channel);
        float filtered = sqrt(radius*radius + floorRadius*floorRadius);
        areaScale = radius*radius/max(filtered*filtered,1e-16);
        radius = filtered;
    }
    view.xy += mat2(c, s, -s, c) * uv * radius;
    gl_Position = ProjMat * vec4(view, 1.0);
#ifdef PARTICLE_TRACK
    oldClip=vec4(0);
    if(valid){
        vec3 past=(LastView*vec4(OriginCount.xyz+prior.xyz,1)).xyz;
        float r=child<0?Shape.x*mix(1.0,Evolution.x,prior.w/lifetime):EventMotion.w*(1.0-0.75*prior.w/lifetime);
        float priorW=(LastProjection*vec4(past,1)).w;
        float minimum=footprint(r,LastProjection[1][1],priorW,pixelHeight,channel);
        float a=Shape.y*prior.w+float(slot%128)*2.399963;
        past.xy+=mat2(cos(a),sin(a),-sin(a),cos(a))*uv*sqrt(r*r+minimum*minimum);
        oldClip=LastProjection*vec4(past,1);
    }
    gl_Position.xy+=2.0*ParticleFilter.xy*gl_Position.w;
#endif
    packSprite(tile,channel);
#endif
}
