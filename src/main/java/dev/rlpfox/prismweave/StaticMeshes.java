package dev.rlpfox.prismweave;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.model.standalone.StandaloneModelKey;
import org.joml.Matrix4f;
import org.joml.Quaternionfc;
import org.slf4j.LoggerFactory;

import java.util.*;
import static dev.rlpfox.prismweave.MeshLayout.*;

/** 客户端静态网格入口。模型注册一次；位置旋转通过 PrismGraph.MESHES 逐帧提交。 */
public final class StaticMeshes {
    private StaticMeshes() {}
    public static final Identifier TIDEBLADE = PrismWeave.id("meshes/tideblade.obj");
    public static final int LIMIT = 4096;
    private static final Map<Identifier, StandaloneModelKey<Optional<Baked>>> KEYS = new LinkedHashMap<>();
    static { register(TIDEBLADE); }
    private static volatile Map<Identifier, Baked> prepared = Map.of();
    private static final Map<Identifier, Resident> resident = new HashMap<>();
    private static Map<Key, Lod> history = Map.of();
    private static Map<Identifier, Baked> active = Map.of();
    private static boolean failed;
    private static volatile Stats last = Stats.EMPTY;

    public static synchronized void register(Identifier location) {
        if (!location.getPath().endsWith(".obj")) throw new IllegalArgumentException("需要 OBJ 资源路径");
        KEYS.computeIfAbsent(location, id -> new StandaloneModelKey<>(id::toString));
    }
    static synchronized void registerModels(ModelEvent.RegisterStandalone event) {
        KEYS.forEach((id, key) -> event.register(key, new ObjMesh(id)));
    }
    static synchronized void reloaded(ModelEvent.BakingCompleted event) {
        var next = new LinkedHashMap<Identifier, Baked>();
        var models = event.getBakingResult().standaloneModels();
        KEYS.forEach((id, key) -> {
            var baked = models.get(key);
            if (baked != null) baked.ifPresent(data -> next.put(id, data));
        });
        prepared = Collections.unmodifiableMap(next);
    }
    public static boolean available(Identifier model) { return prepared.containsKey(model); }
    public record Stats(int visible, int culled, int near, int mid, int far, int calls, long triangles,
                        long staticUploadBytes, int matrixBytes, long residentBytes, int buffers, boolean fault) {
        static final Stats EMPTY = new Stats(0,0,0,0,0,0,0,0,0,0,0,false);
    }
    public static Stats stats() { return last; }
    record Resident(GpuBuffer vertices, Map<Layer, Range> ranges) {}
    private record Key(Identifier model, long id) {}
    record Instance(Identifier model, Lod lod, float depth, Matrix4f transform, Bounds bounds) {}
    public static final class Scene {
        private final LevelRenderState level;
        private final List<Instance> visible = new ArrayList<>();
        private final Map<Key, Lod> selected = new HashMap<>();
        private int requested;
        private boolean open = true;
        private Scene(LevelRenderState level) { this.level = level; }
        public LevelRenderState level() { return level; }
        /** instanceId 对同一模型应跨帧稳定且本帧唯一。坐标是世界坐标，缩放为正数。 */
        public boolean submit(Identifier model, long instanceId, Vec3 position, Quaternionfc rotation, float scale) {
            if (!open) throw new IllegalStateException("网格收集阶段已结束");
            if (requested >= LIMIT) return false;
            requested++;
            var data = active.get(model);
            if (data == null || !(scale > 0 && scale <= 1024) || !rotation.isFinite()
                    || Math.abs(rotation.lengthSquared() - 1) > .001f) return false;
            var camera = level.cameraRenderState;
            var delta = position.subtract(camera.pos);
            double distance = delta.length();
            double r = data.radius() * scale;
            if (!Double.isFinite(distance) || distance > 65536 + r) return false;
            var key = new Key(model, instanceId);
            var lod = MeshLayout.choose(distance / scale, history.get(key));
            if (selected.putIfAbsent(key, lod) != null) throw new IllegalArgumentException("重复的静态网格实例：" + key);
            if (camera.cullFrustum != null && !camera.cullFrustum.isVisible(new AABB(position, position).inflate(r))) return false;
            var mv = new Matrix4f(camera.viewRotationMatrix).translate((float)delta.x, (float)delta.y, (float)delta.z)
                .rotate(rotation).scale(scale);
            visible.add(new Instance(model, lod, -mv.m32(), mv, data.bounds()));
            return true;
        }
    }
    // 仅在渲染线程访问；粒子和静态场景共享同一份顶点缓冲。
    static Resident acquire(Identifier id) {
        var data = active.get(id);
        if (data == null) return null;
        return resident.computeIfAbsent(id, key -> new Resident(RenderSystem.getDevice().createBuffer(() -> "Prism " + key,
            GpuBuffer.USAGE_VERTEX, data.data().duplicate().order(data.data().order())), data.ranges()));
    }
    static void draw(PrismGraph.Frame frame) {
        var latest = prepared;
        if (active != latest) {
            release();
            active = latest;
        }
        if (failed) return;
        var scene = new Scene(frame.level());
        try {
            try { PrismGraph.MESHES.run(scene); } finally { scene.open = false; }
            history = scene.selected;
            int near = 0, mid = 0, far = 0;
            long upload = 0;
            for (var instance : scene.visible) {
                switch (instance.lod) {
                    case NEAR -> near++;
                    case MID -> mid++;
                    case FAR -> far++;
                }
                var id = instance.model;
                if (resident.containsKey(id)) continue;
                upload += acquire(id).vertices.size();
            }
            int visible = scene.visible.size();
            var result = MeshRenderer.draw(frame, scene.visible, resident);
            long bytes = 0;
            for (var mesh : resident.values()) bytes += mesh.vertices.size();
            last = new Stats(visible, scene.requested - visible, near, mid, far, result.calls(), result.triangles(),
                upload, visible * 64, bytes, resident.size(), false);
        } catch (RuntimeException error) {
            failed = true;
            PreviewControls.warn("潮汐剑绘制失败，请重载资源。详情见日志 PrismMesh");
            last = new Stats(0,0,0,0,0,0,0,0,0,0,0,true);
            LoggerFactory.getLogger("PrismMesh").error("已暂停静态网格，不影响粒子与后处理。请重载资源或关闭后重新开启棱光。", error);
        }
    }
    static void release() {
        for (var mesh : resident.values()) mesh.vertices.close();
        resident.clear();
        history = Map.of();
        active = Map.of();
        failed = false;
        last = Stats.EMPTY;
    }
}
