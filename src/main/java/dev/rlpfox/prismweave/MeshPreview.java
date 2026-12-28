package dev.rlpfox.prismweave;

import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.slf4j.LoggerFactory;
import java.util.Locale;

/** 纯客户端预览，不生成实体，也不改变世界存档。 */
final class MeshPreview {
    private int mode;
    private Vec3 center, right, forward;
    private float yaw;
    private long initialUpload;
    private boolean report;

    String toggle(Minecraft mc) {
        if (mode == 2) { stop(); return "潮汐剑  ·  已收起"; }
        return show(mc,mode+1);
    }
    int mode() { return mode; }
    String show(Minecraft mc,int requested) {
        if (!StaticMeshes.available(StaticMeshes.TIDEBLADE)) return "潮汐剑加载失败，请查看日志中的 PrismMesh";
        if (StaticMeshes.stats().fault()) return "静态网格已暂停，请重载资源";
        Vec3 target = PreviewControls.target(mc, requested == 1 ? 5 : 10);
        if (target == null) return PreviewControls.BLOCKED;
        mode=requested;
        yaw = (float)Math.toRadians(-mc.player.getYRot());
        forward = new Vec3(Math.sin(yaw), 0, Math.cos(yaw));
        right = new Vec3(-forward.z, 0, forward.x);
        center = target.add(0, mode == 1 ? .22 : .5, 0);
        report = true;
        String key = PreviewControls.Action.SWORD.shortcut();
        return mode == 1 ? "潮汐剑  ·  按 " + key + " 切换剑阵" : "潮汐剑  ·  20 把剑  ·  按 " + key + " 收起";
    }
    void stop() {
        mode = 0;
        report = false;
        initialUpload = 0;
        center = right = forward = null;
    }
    void collect(StaticMeshes.Scene scene) {
        if (mode == 0) return;
        var level = scene.level();
        float t = (level.gameTime % 24000 + level.worldPartialTicks) / 20f;
        int count = mode == 1 ? 1 : 20;
        for (int i = 0; i < count; i++) {
            int row = i / 10;
            float phase = t * 1.4f + .65f*i;
            double lift = .09*Math.sin(phase);
            Vec3 pos = mode == 1 ? center : center.add(right.scale((i%10 - 4.5)*1.65))
                .add(forward.scale(row * 1.15)).add(0, row * 3.85, 0);
            var rotation = new Quaternionf().rotationY(yaw + (float)Math.PI + .45f*(float)Math.sin(phase*.54f))
                .rotateZ(.08f*(float)Math.sin(phase*.7f));
            scene.submit(StaticMeshes.TIDEBLADE, Long.MIN_VALUE + i, pos.add(0, lift, 0), rotation, 1);
        }
    }
    void afterDraw() {
        var s = StaticMeshes.stats();
        if (s.staticUploadBytes() > 0) initialUpload = s.staticUploadBytes();
        if (!report || s.visible() == 0) return;
        report = false;
        LoggerFactory.getLogger("PrismMesh").info("潮汐剑预览：{}", s);
    }
    String statistics() {
        var data = StaticMeshes.stats();
        if (data.fault()) return "静态网格异常，重载资源后重试，详情见 PrismMesh";
        if (mode == 0 && data.visible() == 0) return "请先在棱光菜单里选择潮汐剑，再查看统计";
        var text = String.format(Locale.ROOT, "近中远 %d/%d/%d · %d 次绘制 · %d 面 · 顶点上传 %d B · 矩阵 %d B · 常驻 %.1f KiB",
            data.near(), data.mid(), data.far(), data.calls(), data.triangles(), data.staticUploadBytes(),
            data.matrixBytes(), data.residentBytes()/1024.0);
        LoggerFactory.getLogger("PrismMesh").info("静态网格：{}；最近一次上传 {} B；{} 份缓存，{} 个不可见或无效实例", text,
            initialUpload, data.buffers(), data.culled());
        return text;
    }
}
