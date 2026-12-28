#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location=0) in vec3 MeshPosition;
layout(location=1) in vec2 MeshUV;
layout(location=2) in vec3 MeshNormal;
layout(location=3) in vec4 MeshTint;
#ifdef GLB_CAST
layout(std140) uniform PrismFrame { mat4 WorldToView; vec4 Sun; vec4 Aerial; vec4 Frame; vec4 Timing; };
layout(std140) uniform LocalScene { vec4 GridOrigin; uvec4 Cells[686]; };
#else
layout(std140) uniform Projection { mat4 ProjMat; };
#endif
#ifdef SKINNED
layout(location=4) in vec4 Joints;
layout(location=5) in vec4 Weights;
uniform sampler2D Poses;
// Each joint occupies three affine rows. The two neighbouring frames stay within the clip.
vec3 poseRow(int x, int y, float f, vec4 p, vec4 n) {
#ifdef GLB_LEVELS
    vec4 a = texelFetch(Poses,ivec2(x,y),0);
    if(f>0.0) a=mix(a,texelFetch(Poses,ivec2(x,y+1),0),f);
#else
    vec4 a = mix(texelFetch(Poses,ivec2(x,y),0),texelFetch(Poses,ivec2(x,y+1),0),f);
#endif
    return vec3(dot(a,p),dot(a,n),0.0);
}
void deform(float frame, out vec3 pos, out vec3 normal) {
    int y = int(floor(frame));
    float f = fract(frame);
    vec4 p = vec4(MeshPosition,1), n = vec4(MeshNormal,0);
    pos = normal = vec3(0);
    for(int i=0;i<4;i++) {
        if(Weights[i]<=0.0) continue;
        int x = int(Joints[i])*3;
        vec3 a = poseRow(x,y,f,p,n), b = poseRow(x+1,y,f,p,n), c = poseRow(x+2,y,f,p,n);
        pos += Weights[i]*vec3(a.x,b.x,c.x);
        normal += Weights[i]*vec3(a.y,b.y,c.y);
    }
    if(dot(normal,normal)<1e-10) normal = MeshNormal;
}
#endif
#ifdef SKIN_ACTOR
layout(location=6) in vec4 ColumnX;
layout(location=7) in vec4 ColumnY;
layout(location=8) in vec4 ColumnZ;
layout(location=9) in vec4 Origin;
layout(location=10) in vec4 Playback;
layout(location=0) out vec3 viewPos;
layout(location=1) out vec3 viewNormal;
layout(location=2) out vec2 uv;
layout(location=3) out vec4 tint;
#ifdef GLB_LEVELS
layout(location=4) flat out float materialTier;
vec3 tuft(int ring,int strand) {
    ivec2 dim=textureSize(Poses,0);
    int offset=dim.x*dim.y-240+min(19,ring)*12+strand%12;
    return texelFetch(Poses,ivec2(offset%dim.x,offset/dim.x),0).xyz;
}
#endif
void main() {
    vec3 p,n;
    vec2 frames=Playback.xy;
#ifdef GLB_LEVELS
    materialTier=Playback.w;
    if(mod(materialTier,4.0)>1.5) frames=floor(frames+0.5);
#endif
    deform(frames.x,p,n);
    if (Playback.z>0.0) {
        vec3 q,m;
        deform(frames.y,q,m);
        p=mix(p,q,Playback.z); n=mix(n,m,Playback.z);
    }
#if defined(GLB_LEVELS) && !defined(FX_ECHO)
    // 细网格只在近景实时行生效。位移和法线增量各占一个像素，可跨行。
    if (Playback.z<0.0 && fract(Joints.x)>0.0) {
        int index=2*(int(fract(Joints.x)*8192.0)-1);
        int width=textureSize(Poses,0).x, row=int(frames.x)+1;
        p+=texelFetch(Poses,ivec2(index%width,row+index/width),0).xyz;
        index++;
        vec3 delta=texelFetch(Poses,ivec2(index%width,row+index/width),0).xyz;
        n+=delta*min(1.0,.48/max(1e-6,length(delta)));
    }
    if (Playback.z<0.0 && fract(Joints.w)>0.0) {
        vec2 grid=fract(Joints.yz)*vec2(16.0,32.0);
        int strand=int(grid.x), ring=int(grid.y);
        vec2 t=fract(grid);
        vec3 a=mix(tuft(ring,strand),tuft(ring,strand+1),t.x);
        vec3 b=mix(tuft(ring+1,strand),tuft(ring+1,strand+1),t.x);
        p+=fract(Joints.w)*mix(a,b,t.y);
    }
#endif
    mat4 mv = mat4(ColumnX,ColumnY,ColumnZ,Origin);
    viewPos = (mv*vec4(p,1)).xyz;
#ifdef GLB_CAST
    vec3 world=GridOrigin.xyz-7.0+transpose(mat3(WorldToView))*viewPos;
    vec3 sunSpace=vec3(dot(world.xy,vec2(Sun.y,-Sun.x)),world.z,dot(world,Sun.xyz));
    gl_Position=vec4(sunSpace.xy/6.0,0.5,1.0);
    viewPos=sunSpace;
#else
    gl_Position = ProjMat*vec4(viewPos,1);
#endif
    viewNormal = mat3(mv)*n;
    uv = MeshUV;
    tint = MeshTint;
#ifdef FX_ECHO
    // 历史行和本帧分开取，静止的身体不叠加一层白雾。Origin.w 仅在本管线存当前行号。
    vec3 live,unusedNormal;
    deform(Origin.w,live,unusedNormal);
    tint.a *= smoothstep(0.002,0.045,length(mat3(mv)*(p-live)));
#endif
}
#else
layout(location=0) out vec2 uv;
layout(location=1) out vec4 emission;
layout(location=2) out float relativeAge;
layout(location=3) out float particleEvent;
layout(location=4) out vec3 viewNormal;
#ifdef PARTICLE_LIST
uniform sampler2D LiveList;
layout(std140) uniform ParticleMaterial {
    vec4 TintColor; vec4 Response; vec4 Mapping; vec4 Program; vec4 Code[64]; vec4 ParticleFilter;
};
#endif
#ifdef PARTICLE_TRACK
uniform sampler2D PastPosition;
layout(std140) uniform ParticleCamera { mat4 LastView; mat4 LastProjection; vec4 HistoryInfo; };
layout(location=5) out vec4 oldClip;
#endif
uniform sampler2D PositionAge;
uniform sampler2D VelocityMeta;
layout(std140) uniform PrismFrame { mat4 WorldToView; vec4 Sun; vec4 Aerial; vec4 Frame; vec4 Timing; };
layout(std140) uniform Emitter {
    vec4 OriginCount; vec4 StepInfo; vec4 Spawn; vec4 Forces; vec4 Shape;
    vec4 InitialVelocity; vec4 AccelerationCount; vec4 StartColor; vec4 EndColor; vec4 Evolution;
    vec4 Contact; vec4 GridOffset; vec4 Fields[24]; uvec4 Solid[32]; vec4 VmHeader; vec4 VmCode[96];
    vec4 EventConfig; vec4 EventMotion; vec4 EventColor;
};
layout(std140) uniform MeshParams { vec4 Appearance; vec4 Animation; };
void main() {
    int slot = gl_InstanceIndex;
#ifdef PARTICLE_LIST
    if(ParticleFilter.w>0.5) slot=int(texelFetch(LiveList,ivec2(slot%1024,slot/1024),0).r);
#endif
    int index = slot;
    int width = textureSize(PositionAge,0).x;
    ivec2 cell = ivec2(index%width,index/width);
    vec4 state = texelFetch(PositionAge,cell,0);
    if (state.w<0.0 || state.w>=Spawn.x) {
        gl_Position = vec4(2,2,2,1); return;
    }
    vec4 velocity = texelFetch(VelocityMeta,cell,0);
    particleEvent = Shape.z>0.0 ? float(int(velocity.w)>>18) : 0.0;
    float t = state.w/Spawn.x;
    relativeAge = t;
    vec3 p=MeshPosition, n=MeshNormal;
#ifdef SKINNED
    float time = state.w*Animation.z + Animation.w*fract(float(slot)*0.618034);
    float phase = Appearance.w>0.5 ? fract(time) : min(time,1.0);
    deform(Animation.x+phase*Animation.y,p,n);
#endif
    mat3 basis = mat3(1.0);
    if (Appearance.y>1.5) basis = transpose(mat3(WorldToView));
    else if (Appearance.y>0.5 && dot(velocity.xyz,velocity.xyz)>1e-8) {
        vec3 z = normalize(velocity.xyz);
        vec3 x = normalize(cross(abs(z.y)<0.999 ? vec3(0,1,0) : vec3(0,0,1),z));
        basis = mat3(x,cross(z,x),z);
    }
    float angle=Appearance.z+Shape.y*state.w;
    float c=cos(angle),s=sin(angle);
    mat3 rot=mat3(WorldToView)*basis*mat3(c,s,0,-s,c,0,0,0,1);
    float scale=2.0*Shape.x*Appearance.x*mix(1.0,Evolution.x,t);
    vec3 center=mat3(WorldToView)*(OriginCount.xyz+state.xyz);
    gl_Position=ProjMat*vec4(center+rot*p*scale,1);
#ifdef PARTICLE_TRACK
    oldClip=vec4(0);
    vec4 prior=texelFetch(PastPosition,cell,0);
    if(HistoryInfo.w>=0.0 && prior.w>=0.0 && abs(prior.w+HistoryInfo.w-state.w)<0.0001){
        vec3 q=MeshPosition;
#ifdef SKINNED
        float lastTime=prior.w*Animation.z+Animation.w*fract(float(slot)*0.618034);
        vec3 unusedNormal;
        deform(Animation.x+(Appearance.w>0.5?fract(lastTime):min(lastTime,1.0))*Animation.y,q,unusedNormal);
#endif
        float a=Appearance.z+Shape.y*prior.w;
        mat3 prevBasis=Appearance.y>1.5?mat3(1.0):mat3(LastView)*basis;
        q.xy=mat2(cos(a),sin(a),-sin(a),cos(a))*q.xy;
        vec3 oldCenter=(LastView*vec4(OriginCount.xyz+prior.xyz,1)).xyz;
        oldClip=LastProjection*vec4(oldCenter+prevBasis*q*(2.0*Shape.x*Appearance.x*mix(1.0,Evolution.x,prior.w/Spawn.x)),1);
    }
    gl_Position.xy+=2.0*ParticleFilter.xy*gl_Position.w;
#endif
    viewNormal=rot*n;
    uv=MeshUV;
    emission=mix(StartColor,EndColor,t)*MeshTint;
    emission.a*=smoothstep(0.0,0.06,t)*(1.0-smoothstep(0.58,1.0,t));
}
#endif
