package dev.rlpfox.prismweave;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.Reader;
import java.util.Set;

/** Local-space fountain. Distances are UE centimetres, time is seconds. */
public record EmitterSettings(int capacity, int seed, float lifetime, float radius, float speed,
                              float spread, float gravity, float drag, float vortex, float size, float spin,
                              ParticlePhysics physics, NiagaraVm scripts, ParticleEvents events, MeshParticle mesh, float rate) {
    public EmitterSettings(int capacity, int seed, float lifetime, float radius, float speed, float spread,
                           float gravity, float drag, float vortex, float size, float spin, ParticlePhysics physics,
                           NiagaraVm scripts, ParticleEvents events, MeshParticle mesh) {
        this(capacity,seed,lifetime,radius,speed,spread,gravity,drag,vortex,size,spin,physics,scripts,events,mesh,0);
    }
    public EmitterSettings(int capacity, int seed, float lifetime, float radius, float speed, float spread,
                           float gravity, float drag, float vortex, float size, float spin, ParticlePhysics physics,
                           NiagaraVm scripts, ParticleEvents events) {
        this(capacity,seed,lifetime,radius,speed,spread,gravity,drag,vortex,size,spin,physics,scripts,events,null);
    }
    public static final int GPU_BYTES = 80 + ParticlePhysics.BYTES + NiagaraVm.BYTES + ParticleEvents.BYTES;
    public EmitterSettings(int capacity, int seed, float lifetime, float radius, float speed, float spread,
                           float gravity, float drag, float vortex, float size, float spin, ParticlePhysics physics) {
        this(capacity,seed,lifetime,radius,speed,spread,gravity,drag,vortex,size,spin,physics,NiagaraVm.EMPTY,ParticleEvents.OFF);
    }
    public EmitterSettings(int capacity, int seed, float lifetime, float radius, float speed, float spread,
                           float gravity, float drag, float vortex, float size, float spin) {
        this(capacity,seed,lifetime,radius,speed,spread,gravity,drag,vortex,size,spin,ParticlePhysics.DEFAULT);
    }
    public EmitterSettings {
        java.util.Objects.requireNonNull(physics);
        java.util.Objects.requireNonNull(scripts);
        java.util.Objects.requireNonNull(events);
        if (scripts.hasEvent() && events.count() == 0) throw new IllegalArgumentException("Event 脚本需要启用 Events");
        if (events.triggers().contains(ParticleEvents.Trigger.Collision) && !physics.collision().blocks() && physics.collision().floor() == null)
            throw new IllegalArgumentException("碰撞事件需要启用 Collision 模块");
        check("capacity", capacity, 1, 65536);
        check("seed", seed, 0, 16777215);
        check("lifetime", lifetime, 0.1f, 60);
        if (rate!=0 && ParticleSimulation.slots(rate,lifetime)!=capacity)
            throw new IllegalArgumentException("容量与发射速率不匹配");
        check("radius", radius, 0, 10000);
        check("speed", speed, -10000, 10000);
        check("spread", spread, 0, 10000);
        check("gravity", gravity, -10000, 10000);
        check("drag", drag, 0, 50);
        check("vortex", vortex, -10000, 10000);
        check("size", size, 0.01f, 1000);
        check("spin", spin, -3600, 3600);
    }
    public void writeGpu(java.nio.ByteBuffer buf, float x, float y, float z, int steps, boolean reset,
                         float gridX, float gridY, float gridZ, int[] grid) {
        if (steps < 0 || steps > ParticleSimulation.MAX_STEPS || grid.length != ParticlePhysics.GRID_WORDS) throw new IllegalArgumentException("模拟步数或碰撞网格错误");
        int start=buf.position();
        buf.putFloat(x).putFloat(y).putFloat(z).putFloat(capacity);
        buf.putFloat(1f/ParticleSimulation.HZ).putFloat(steps).putFloat(reset ? 1 : 0).putFloat(seed);
        buf.putFloat(lifetime).putFloat(radius * 0.01f).putFloat(speed * 0.01f).putFloat(spread * 0.01f);
        buf.putFloat(gravity * 0.01f).putFloat(drag).putFloat(vortex * 0.01f).putFloat(events.queueSize());
        buf.putFloat(size * 0.005f).putFloat((float)Math.toRadians(-spin)).putFloat(0).putFloat(0);
        physics.write(buf,gridX,gridY,gridZ,grid);
        // Evolution.w：每个槽位的完整周期，含死亡后到下一次发射之间的空档。
        buf.putFloat(start+156,rate==0 ? lifetime : Math.max(lifetime,capacity/rate));
        scripts.write(buf);
        events.write(buf);
    }
    private static void check(String key, float value, float min, float max) {
        if (!Float.isFinite(value) || value < min || value > max) throw new IllegalArgumentException(key + " 超出范围");
    }
    public static EmitterSettings read(Reader input) throws IOException {
        try {
            return parse(JsonParser.parseReader(input).getAsJsonObject());
        } catch (RuntimeException e) {
            throw new IOException("发射器参数错误：" + e.getMessage(), e);
        }
    }
    static EmitterSettings parse(com.google.gson.JsonObject j) throws IOException {
        try {
            if (j.has("Modules") || j.has("Format")) return NiagaraModules.compile(j);
            var keys = Set.of("capacity", "seed", "lifetime", "radius", "speed", "spread", "gravity", "drag", "vortex", "size", "spin");
            for (String key : keys) if (!j.has(key) || !j.get(key).isJsonPrimitive() || !j.getAsJsonPrimitive(key).isNumber())
                throw new IllegalArgumentException("缺少数字：" + key);
            for (String key : j.keySet()) if (!keys.contains(key)) throw new IllegalArgumentException("未知参数：" + key);
            return new EmitterSettings(j.get("capacity").getAsBigDecimal().intValueExact(), j.get("seed").getAsBigDecimal().intValueExact(),
                j.get("lifetime").getAsFloat(), j.get("radius").getAsFloat(), j.get("speed").getAsFloat(),
                j.get("spread").getAsFloat(), j.get("gravity").getAsFloat(), j.get("drag").getAsFloat(),
                j.get("vortex").getAsFloat(), j.get("size").getAsFloat(), j.get("spin").getAsFloat());
        } catch (RuntimeException e) {
            throw new IOException("发射器参数错误：" + e.getMessage(), e);
        }
    }
}
