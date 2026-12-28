package dev.rlpfox.prismweave;

import java.nio.ByteBuffer;
import java.util.Set;
import java.util.Objects;

/** Per-slot GPU ring. Each lane retains a separate burst and drives one downstream slot. */
public record ParticleEvents(Set<Trigger> triggers, int count, float lifetime, float minSpeed,
                             float speed, float spread, float gravity, float size, ParticlePhysics.Color color, int queueSize, boolean publishOnly) {
    public ParticleEvents(Set<Trigger> triggers,int count,float lifetime,float minSpeed,float speed,float spread,float gravity,float size,ParticlePhysics.Color color,int queueSize){
        this(triggers,count,lifetime,minSpeed,speed,spread,gravity,size,color,queueSize,false);
    }
    public ParticleEvents(Set<Trigger> triggers, int count, float lifetime, float minSpeed,
                          float speed, float spread, float gravity, float size, ParticlePhysics.Color color) {
        this(triggers,count,lifetime,minSpeed,speed,spread,gravity,size,color,1);
    }
    public enum Trigger { Spawn, Collision, Death }
    static final int BYTES = 48;
    public static final ParticleEvents OFF = new ParticleEvents(Set.of(),0,1,0,0,0,0,1,new ParticlePhysics.Color(1,1,1,1));
    public ParticleEvents {
        if (queueSize < 1 || queueSize > 4) throw new IllegalArgumentException("QueueSize 需要 1–4 个事件槽");
        triggers = Set.copyOf(triggers);
        Objects.requireNonNull(color);
        if (publishOnly ? count!=0 || triggers.isEmpty() : count < 0 || count > 8 || triggers.isEmpty() != (count == 0)) throw new IllegalArgumentException("事件需要触发类型及 1–8 个子粒子");
        if (!(lifetime >= 0.02f && lifetime <= 10 && minSpeed >= 0 && minSpeed <= 100000 &&
            Math.abs(speed) <= 10000 && spread >= 0 && spread <= 10000 && Math.abs(gravity) <= 10000 && size >= 0.01f && size <= 1000))
            throw new IllegalArgumentException("事件粒子的时间、速度、重力或大小超出范围");
    }
    void write(ByteBuffer buf) {
        int mask = 0;
        for (var t : triggers) mask |= 1 << t.ordinal();
        buf.putFloat(mask).putFloat(count).putFloat(lifetime).putFloat(minSpeed*0.01f);
        buf.putFloat(speed*0.01f).putFloat(spread*0.01f).putFloat(gravity*0.01f).putFloat(size*0.005f);
        color.put(buf);
    }
}
