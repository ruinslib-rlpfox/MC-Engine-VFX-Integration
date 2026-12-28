package dev.rlpfox.prismweave;

import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

final class SkinPreview {
    private static final net.minecraft.resources.Identifier MODEL=PrismWeave.id("meshes/manta.skin.json");
    private record Preview(Vec3 origin,float yaw) {}
    private volatile Preview current;
    boolean playing() { return current!=null; }
    void stop() { current=null; }
    String toggle(Minecraft mc) {
        if(current!=null) { stop(); return "星潮鳐已关闭"; }
        if(!SkeletalMeshes.available(MODEL,"swim") || !SkeletalMeshes.available(MODEL,"glide")) return "未加载星潮鳐模型或动作，请检查资源包";
        if(SkeletalMeshes.failed()) return "骨骼绘制已暂停，请重载资源后重试";
        Vec3 target=PreviewControls.target(mc,4);
        if(target==null) return PreviewControls.BLOCKED;
        current=new Preview(target,(float)Math.toRadians(180-mc.player.getYRot()));
        return "星潮鳐  ·  游动与滑翔  ·  " + PreviewControls.Action.MANTA.shortcut() + " 停止";
    }
    void collect(SkeletalMeshes.Scene scene) {
        var preview=current;
        if(preview==null) return;
        double t=(scene.level().gameTime+(double)scene.level().worldPartialTicks)/20;
        var q=new Quaternionf().rotationYXZ(preview.yaw+(float)Math.sin(t*.8)*.35f,.34f,.08f*(float)Math.sin(t));
        scene.submit(MODEL,preview.origin.add(0,.14*Math.sin(t*1.6),0),q,1.26f,
            new SkeletalMeshes.Animation("swim",t,true),new SkeletalMeshes.Animation("glide",t,true),
            (float)(.5-.5*Math.cos(t*Math.PI/4)));
    }
}
