#version 330
#extension GL_ARB_separate_shader_objects : require
layout(location = 0) in vec2 texCoord;
uniform sampler2D OldPosition;
uniform sampler2D OldVelocity;
#ifdef EVENT_POOL
layout(location = 0) out vec4 nextEvent;
layout(location = 1) out vec4 nextLaunch;
uniform sampler2D PublishedEvent;
uniform sampler2D PublishedLaunch;
#else
layout(location = 0) out vec4 nextPosition;
layout(location = 1) out vec4 nextVelocity;
#ifdef MOTION_ONLY
vec4 nextEvent, nextLaunch;
#else
layout(location = 2) out vec4 nextEvent;
layout(location = 3) out vec4 nextLaunch;
#endif
#endif
#if !defined(MOTION_ONLY) && !defined(STAGE_EVENTS)
uniform sampler2D OldEvent;
uniform sampler2D OldLaunch;
#endif
uniform sampler2D SourceEvent;
uniform sampler2D SourceLaunch;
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

vec3 fieldForce(vec3 p) {
    vec3 sum = AccelerationCount.xyz;
    for (int i = 0; i < int(AccelerationCount.w); ++i) {
        vec4 center = Fields[3*i], axis = Fields[3*i+1], mode = Fields[3*i+2];
        vec3 d = p - center.xyz;
        float t = length(d) / center.w;
        if (t >= 1.0) continue;
        // UE axes are left handed; invert the cross product after conversion.
        vec3 dir = mode.x < 0.5 ? -d : (mode.x < 1.5 ? cross(d,axis.xyz) : axis.xyz);
        sum += dir * inversesqrt(max(dot(dir,dir),1e-8)) * axis.w * pow(1.0-t,mode.y);
    }
    return sum;
}
bool solid(ivec3 cell) {
    if (any(lessThan(cell,ivec3(0))) || any(greaterThan(cell,ivec3(15)))) return false;
    int bit = cell.x + 16*cell.y + 256*cell.z;
    return (Solid[bit >> 7][(bit >> 5) & 3] & (1u << uint(bit & 31))) != 0u;
}
// Sweep the leading face through every crossed voxel slab, even at high speed.
// Radius <= 0.45: at most two occupied cells along either transverse axis.
void advanceAxis(inout vec3 p, inout vec3 v, int axis, float dt, inout vec4 impact) {
    float delta = v[axis]*dt, radius = Contact.x;
    float next = p[axis]+delta;
    bool hit = false;
    if (Contact.w > 0.5 && abs(delta) > 0.0) {
        vec3 q = p + GridOffset.xyz;
        int dir = delta > 0.0 ? 1 : -1;
        float lead = q[axis] + float(dir)*radius;
        int first = dir > 0 ? max(0,int(ceil(lead))) : min(15,int(floor(lead))-1);
        int last = dir > 0 ? min(15,int(floor(lead+delta))) : max(0,int(ceil(lead+delta))-1);
        int j = (axis+1)%3, k = (axis+2)%3;
        ivec3 lo = ivec3(floor(q-radius)), hi = ivec3(floor(q+radius));
        for (int n = first; (n-last)*dir <= 0; n += dir) {
            ivec3 cell = lo;
            cell[axis] = n;
            bool blocked = solid(cell);
            if (lo[j] != hi[j]) { cell[j] = hi[j]; blocked = blocked || solid(cell); }
            if (lo[k] != hi[k]) {
                cell[k] = hi[k]; blocked = blocked || solid(cell);
                cell[j] = lo[j]; blocked = blocked || solid(cell);
            }
            if (blocked) {
                next = float(n) + (dir < 0 ? 1.0 : 0.0) - float(dir)*(radius+0.0001) - GridOffset[axis];
                hit = true;
                break;
            }
        }
    }
    if (axis == 1 && Evolution.y > 0.5 && next < Evolution.z+radius) {
        next = Evolution.z+radius;
        hit = v.y < 0.0;
    }
    p[axis] = next;
    if (hit) {
        float vn = v[axis];
        if (abs(vn) > impact.w) {
            impact = vec4(0.0,0.0,0.0,abs(vn));
            impact[axis] = -sign(vn);
        }
        v *= 1.0-Contact.z;
        v[axis] = abs(vn) < 0.08 ? 0.0 : -vn*Contact.y;
    }
}

// Integer hashing keeps each slot independent of draw order and frame rate.
float random01(uint x) {
    x ^= x >> 16u;
    x *= 0x7feb352du;
    x ^= x >> 15u;
    x *= 0x846ca68bu;
    x ^= x >> 16u;
    return float(x >> 8u) / 16777216.0;
}
vec3 ue(vec3 v) { return vec3(-v.z,v.x,v.y); }
// Programs only reference earlier registers. All scalar operands are splatted.
vec3 executeVm(int stage, vec4 p, vec4 v, float dt, uint seed, int slot, vec3 normal, int kind) {
    int header = int(VmHeader[stage]);
    vec3 r[16];
    r[0] = vec3(0.0);
    for (int i=0; i<header/16; ++i) {
        int pc = 32*stage+2*i;
        ivec4 inst = ivec4(VmCode[pc]);
        vec3 a = r[inst.y], b = r[inst.z], c = r[inst.w];
        vec3 x = vec3(0.0);
        switch (inst.x) {
            case 0: x = VmCode[pc+1].xyz; break;
            case 1: x = ue(p.xyz)*100.0; break;
            case 2: x = ue(v.xyz)*100.0; break;
            case 3: x = vec3(p.w); break;
            case 4: x = vec3(clamp(p.w/Spawn.x,0.0,1.0)); break;
            case 5: x = vec3(dt); break;
            case 6: x = vec3(random01(seed + uint(v.w)*2654435761u + uint(pc+17))); break;
            case 7: x = a+b; break;
            case 8: x = a-b; break;
            case 9: x = a*b; break;
            case 10: x = a*sign(b)/max(abs(b),vec3(0.000001)); break;
            case 11: x = min(a,b); break;
            case 12: x = max(a,b); break;
            case 13: x = vec3(dot(a,b)); break;
            case 14: x = a*inversesqrt(max(dot(a,a),1e-12)); break;
            case 15: x = sin(a*6.2831853); break;
            case 16: x = clamp(a,0.0,1.0); break;
            case 17: x = mix(a,b,c); break;
            case 18: x = vec3(length(a)); break;
            case 19: x = vec3(lessThan(a,b)); break;
            case 20: x = mix(c,b,greaterThan(a,vec3(0.0))); break;
            case 21: x = ue(normal); break;
            case 22: x = vec3(float(kind)); break;
            case 23: x = vec3(float(slot)); break;
            case 24: x = vec3(v.w); break;
            case 25: x = a.xxx; break;
            case 26: x = a.yyy; break;
            case 27: x = a.zzz; break;
            case 28: x = vec3(a.x,b.x,c.x); break;
            case 29: x = a*b+c; break;
            case 30: x = -a; break;
            case 31: x = abs(a); break;
        }
        r[i] = clamp(x,-1000000.0,1000000.0);
    }
    vec3 result = r[header%16];
    return vec3(result.y,result.z,-result.x)*0.01;
}
void spawnParticle(uint seed, int slot, float generation, vec3 origin, vec3 inherited, inout vec4 p, out vec4 v) {
    uint k = seed + uint(generation) * 2654435761u;
    float angle = 6.2831853 * random01(k);
    vec2 dir = vec2(cos(angle), sin(angle));
    p.xz = dir * Spawn.y * sqrt(random01(k + 1u));
    p.y = 0.0;
    v.xz = dir * Spawn.w * (0.15 + 0.85 * random01(k + 2u));
    v.y = Spawn.z * mix(1.0, 0.68 + 0.45 * random01(k + 3u), InitialVelocity.w);
    p.xyz += origin;
    v.xyz += InitialVelocity.xyz + inherited;
    v.w = generation;
    if (VmHeader.x > 0.0) v.xyz = executeVm(0,vec4(p.xyz,0.0),v,0.0,seed,slot,vec3(0.0),1);
}
// 只在同一批内发生多次发布时，事件池才需要从只读的旧状态重放该槽。
// 暂存区中负类型表示多次发布，0 表示没有事件；最终队列的负类型仍表示旧记录。
int cursor, lane, lanes;
void publish(int kind, vec4 p, vec4 v, vec3 normal, uint seed, int slot, float elapsed) {
    if ((int(EventConfig.x) & kind) == 0) return;
    int target = cursor;
    cursor = (cursor+1)%lanes;
#ifdef STAGE_EVENTS
    if (nextLaunch.w != 0.0) { nextLaunch.w = -1.0; return; }
#else
    if (target != lane) return;
#endif
    nextEvent = vec4(p.xyz,elapsed);
    // 工作台订阅的是实际入射速度，死亡火花的初速在绘制阶段单独还原。
    vec3 launch = VmHeader.w==1.0 ? v.xyz : normal*EventMotion.x;
    if (VmHeader.z > 0.0) launch = executeVm(2,p,v,StepInfo.x,seed,slot,normal,kind);
    nextLaunch = vec4(launch,float(kind));
}
// Integrate exactly the live segment; a fixed tick may straddle a death and a new birth.
void integrate(inout vec4 p, inout vec4 v, float dt, float remaining, uint seed, int slot) {
    if (dt <= 0.0) return;
    p.w += dt;
    if (VmHeader.y > 0.0) v.xyz += executeVm(1,p,v,dt,seed,slot,vec3(0.0),0)*dt;
    vec2 tangent = vec2(-p.z, p.x) * inversesqrt(dot(p.xz, p.xz) + 0.04);
    v.xz += tangent * Forces.z * dt;
    v.y += Forces.x * dt;
    v.xyz += fieldForce(p.xyz)*dt;
    if (VmHeader.w>0.0 && VmCode[95].w>0.0) {
        // 连续、无散度的交叉正弦场；按槽与代次错开相位，不依赖显示帧率。
        vec3 q=p.xyz*3.7+p.w*vec3(3.1,4.7,2.9)+6.2831853*random01(seed+uint(v.w));
        v.xyz += (sin(q.yzx)-cos(q.zxy*1.73))*(0.5*VmCode[95].w*dt);
    }
    v.xyz *= exp(-Forces.y * dt);
    if (Contact.w > 0.5 || Evolution.y > 0.5) {
        vec4 incoming = v, impact = vec4(0.0);
        advanceAxis(p.xyz,v.xyz,1,dt,impact);
        advanceAxis(p.xyz,v.xyz,0,dt,impact);
        advanceAxis(p.xyz,v.xyz,2,dt,impact);
        if (impact.w > 0.0 && impact.w >= EventConfig.w)
            publish(2,p,incoming,impact.xyz,seed,slot,remaining);
    } else p.xyz += v.xyz * dt;
}
void main() {
    nextEvent = vec4(0.0,0.0,0.0,-1.0);
    nextLaunch = vec4(0.0);
    ivec2 cell = ivec2(gl_FragCoord.xy);
    int width = textureSize(OldPosition,0).x;
    lanes = max(1,int(Forces.w));
#ifdef EVENT_POOL
    int index = cell.x + textureSize(OldEvent,0).x * cell.y;
    int slot = index / lanes;
    lane = index % lanes;
    if (slot >= int(OriginCount.w)) return;
    ivec2 parent = ivec2(slot%width,slot/width);
#else
    int slot = cell.x + width * cell.y;
    lane = 0;
    if (slot >= int(OriginCount.w)) {
        nextPosition = vec4(0.0);
        nextVelocity = vec4(0.0);
        return;
    }
    ivec2 parent = cell;
#endif
    uint seed = uint(slot) * 747796405u + uint(StepInfo.w);
    vec4 p = texelFetch(OldPosition, parent, 0);
    vec4 v = texelFetch(OldVelocity, parent, 0);
    bool receiver = Shape.z > 0.0;
    bool reset = StepInfo.z > 0.5;
    int meta = reset ? 0 : int(v.w);
    cursor = (meta >> 16) & 3;
    int incomingKind = meta >> 18;
    v.w = float(meta & 65535);
    float catchUp = -1.0;
#if !defined(MOTION_ONLY) && !defined(STAGE_EVENTS)
    if (!reset && EventConfig.y > 0.0) {
        nextEvent = texelFetch(OldEvent,cell,0);
        nextLaunch = texelFetch(OldLaunch,cell,0);
        nextLaunch.w = -abs(nextLaunch.w);
        if (nextEvent.w >= 0.0) {
            nextEvent.w += StepInfo.y*StepInfo.x;
            if (nextEvent.w >= EventConfig.z) { nextEvent.w = -1.0; nextLaunch = vec4(0); }
        }
    }
#endif
#ifdef EVENT_POOL
    vec4 posted = texelFetch(PublishedLaunch,parent,0);
    if (posted.w >= 0.0) {
        if (posted.w > 0.0 && lane == cursor) {
            nextEvent = texelFetch(PublishedEvent,parent,0);
            nextLaunch = posted;
        }
        return;
    }
#endif
    float period = max(Spawn.x,Evolution.w);
    if (receiver) {
        // One upstream lane maps to one logical slot, even when the new queue has another width.
        int width = textureSize(SourceLaunch,0).x;
        ivec2 src = ivec2(slot%width,slot/width);
        vec4 launch = texelFetch(SourceLaunch,src,0);
        if (reset) { p = vec4(0,0,0,-1); v = vec4(0); }
        if (launch.w > 0.0 && (int(launch.w) & int(Shape.z)) != 0) {
            vec4 event = texelFetch(SourceEvent,src,0);
            catchUp = event.w;
            p.w = 0.0;
            float generation = mod(v.w+1.0,65536.0);
            spawnParticle(seed,slot,generation,event.xyz,launch.xyz*Shape.w,p,v);
            incomingKind = int(launch.w);
            publish(1,p,v,vec3(0,1,0),seed,slot,catchUp);
        }
    } else if (reset || p.w < -512.0) {
        // 延迟初始化的行从本批开始时间恢复年龄，不让未出生槽每步自增。
        p.w = GridOffset.w - period * float(slot) / OriginCount.w;
        // 时间轴跳转只回算仍可能可见的一段。保留槽相位和随机代次，不把全部粒子重置到第一代。
        float generation = reset && GridOffset.w > 0.0 ? max(0.0,ceil(p.w / period)) : 0.0;
        p.w -= generation * period;
        spawnParticle(seed, slot, generation, vec3(0), vec3(0), p, v);
        if (slot == 0 && generation == 0.0) publish(1,p,v,vec3(0,1,0),seed,slot,StepInfo.x*StepInfo.y);
    }
    for (int i = 0; i < 8; ++i) {
        if (i >= int(StepInfo.y)) break;
        float dt = StepInfo.x;
        float remaining = (StepInfo.y-1.0-float(i))*dt;
        if (receiver) {
            if (p.w < 0.0) break;
            if (catchUp >= 0.0) {
                dt = clamp(catchUp - float(int(StepInfo.y)-1-i)*dt,0.0,dt);
                if (dt <= 0.0) continue;
            }
        }
        if (p.w < 0.0) {
            p.w += dt;
            if (p.w < 0.0) continue;
            dt = p.w;
            p.w = 0.0;
            publish(1,p,v,vec3(0,1,0),seed,slot,remaining+dt);
        }
        if (p.w+dt < Spawn.x) {
            integrate(p,v,dt,remaining,seed,slot);
            continue;
        }
        float last = clamp(Spawn.x-p.w,0.0,dt);
        float rest = dt-last;
        integrate(p,v,last,remaining+rest,seed,slot);
        publish(4,vec4(p.xyz,Spawn.x),v,vec3(0,1,0),seed,slot,remaining+rest);
        if (receiver) {
            p.w = -1.0;
            incomingKind = 0;
            break;
        }
        float generation = mod(v.w + 1.0, 65536.0);
        p.w = rest-(period-Spawn.x);
        spawnParticle(seed,slot,generation,vec3(0),vec3(0),p,v);
        if (p.w < 0.0) continue;
        dt = p.w;
        p.w = 0.0;
        if (lanes > 1 || (int(EventConfig.x) & 4) == 0)
            publish(1,p,v,vec3(0,1,0),seed,slot,remaining+dt);
        integrate(p,v,dt,remaining,seed,slot);
    }
#ifndef EVENT_POOL
    nextPosition = p;
    nextVelocity = vec4(v.xyz,float(int(v.w) | (cursor << 16) | (incomingKind << 18)));
#endif
}
