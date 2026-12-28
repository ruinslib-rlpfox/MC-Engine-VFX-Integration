package dev.rlpfox.prismweave;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import java.nio.ByteBuffer;
import java.util.function.BooleanSupplier;
import static dev.rlpfox.prismweave.PrismSettings.Key.*;

/** 单个主世界视口，历史相机和历史图像只在整帧成功后一起提交。 */
public final class TemporalView {
    private static volatile TemporalView instance;
    private final PrismSettings settings;
    private final BooleanSupplier available;
    private record Sample(Object world, Object eye, Object perspective, Object fog, Vec3 position,
                          float yaw, float pitch, float lens, long time, int signature,
                          Matrix4f stable, Matrix4f inverse, Matrix4f projection,
                          int phase, float dx, float dy, PrismSettings.Snapshot options) {}
    private Sample pending, previous;
    private final EntityMotion motion=new EntityMotion();
    private Matrix4f shiftedProjection;
    private final Matrix4f assetProjection=new Matrix4f();
    private boolean assetCaptured,worldCaptured;
    Matrix4f worldProjection(boolean resolved) {
        if(!worldCaptured) return null;
        return pending!=null && !resolved?shiftedProjection:assetProjection;
    }
    Matrix4f assetProjection() { return assetCaptured ? assetProjection : null; }
    private boolean motionWritten;
    private int phase;
    private volatile boolean reloaded;

    TemporalView(PrismSettings settings,BooleanSupplier available) {
        this.settings=settings;
        this.available=available;
        instance=this;
    }
    void invalidate() { reloaded=true; }
    void reset() {
        previous=null; settings.historyReady=false; phase=0;
        if (pending==null) motion.reset(); // 调整窗口时，本帧的模型已提交，保留它们给下一帧。
    }
    void endFrame() {
        worldCaptured=assetCaptured=false;
        motion.stop();
        if (pending!=null) { pending=null; reset(); }
    }
    static float halton(int index,int base) {
        float f=1, result=0;
        for (;index>0;index/=base) { f/=base; result+=f*(index%base); }
        return result;
    }
    public static Matrix4f capture(Matrix4f projection) {
        var v=instance;
        if (v==null || !v.available.getAsBoolean() || ShadowPass.active()) return projection;
        var s=v.settings.snapshot();
        v.assetCaptured=!s.on(QUALITY);
        v.worldCaptured=true;
        v.assetProjection.set(projection);
        if (v.assetCaptured || !s.temporal() || s.on(DIFF)) return projection;
        var mc=Minecraft.getInstance();
        var target=mc.gameRenderer.mainRenderTarget();
        var level=mc.gameRenderer.gameRenderState().levelRenderState;
        var c=level.cameraRenderState;
        if (mc.level==null || c.isPanoramicMode || !target.hasDepth() || target.width<8 || target.height<8) return projection;
        if (v.reloaded) { v.reloaded=false; v.reset(); }
        int i=v.phase;
        // 8 点序列去掉重心偏移。左乘平移：在透视除法之后恰好移动指定的像素数。
        float dx=(halton(i+1,2)-0.4453125f)/target.width;
        float dy=(halton(i+1,3)-0.5f)/target.height;
        Matrix4f shifted=new Matrix4f().translation(2*dx,2*dy,0).mul(projection);
        Matrix4f inverse=new Matrix4f(shifted).mul(c.viewRotationMatrix).invert();
        if (!inverse.isFinite()) return projection;
        int signature=s.get(QUALITY)+4*s.get(FULL)+8*s.get(LIGHTING)+16*s.get(PREFILTER)+32*s.get(CONTACT)+64*s.get(OCCLUSION)+128*s.get(ENTITY_MOTION);
        v.pending=new Sample(mc.level,mc.getCameraEntity(),mc.options.getCameraType(),c.fogType,c.pos,c.yRot,c.xRot,
            c.projectionMatrix.m11(),System.nanoTime(),signature,new Matrix4f(projection).mul(c.viewRotationMatrix),
            inverse,new Matrix4f(projection),i,dx,dy,s);
        v.shiftedProjection=shifted;
        v.motionWritten=false;
        if (s.on(ENTITY_MOTION)) v.motion.begin(v.compatible(v.pending,v.previous));
        else v.motion.reset();
        return shifted;
    }
    void drawMotion(PrismGraph.Frame frame,com.mojang.renderpearl.api.textures.GpuTextureView target) {
        motion.draw(frame,target,shiftedProjection,previous==null?pending.stable:previous.stable,pending.dx,pending.dy);
        motionWritten=true;
    }
    void cancelMotion() { motion.reset(); motionWritten=false; }
    boolean captured() { return pending!=null; }
    PrismSettings.Snapshot snapshot() { return captured()?pending.options:settings.snapshot(); }
    Matrix4f projection() { return pending.projection; }
    static Matrix4f modelProjection(PrismGraph.Frame frame) {
        var v=instance;
        if(v!=null && v.captured()) return new Matrix4f(v.projection());
        if(v!=null && v.assetCaptured) return new Matrix4f(v.assetProjection);
        return new Matrix4f(frame.level().cameraRenderState.projectionMatrix);
    }
    boolean particleCamera(ByteBuffer b) {
        boolean ok=pending!=null && compatible(pending,previous);
        var view=new Matrix4f();
        if (ok) {
            Vec3 d=pending.position.subtract(previous.position);
            view.set(previous.projection).invert().mul(previous.stable).translate((float)d.x,(float)d.y,(float)d.z);
        }
        view.get(0,b);
        (ok?previous.projection:new Matrix4f()).get(64,b);
        return ok;
    }
    float jitterX() { return pending.dx; }
    float jitterY() { return pending.dy; }
    private boolean compatible(Sample c,Sample p) {
        return p!=null && !reloaded && c.time-p.time<350_000_000L && c.world==p.world && c.eye==p.eye
            && c.perspective==p.perspective && c.fog==p.fog && c.signature==p.signature
            && Math.abs(c.lens-p.lens)<0.02f*Math.abs(p.lens) && c.position.distanceToSqr(p.position)<36
            && Math.abs(Math.IEEEremainder(c.yaw-p.yaw,360))<50 && Math.abs(c.pitch-p.pitch)<45;
    }
    void write(ByteBuffer b,PrismSettings.Snapshot s) {
        Sample c=pending, p=previous;
        boolean valid=c!=null && compatible(c,p);
        b.putFloat(s.get(PREFILTER)).putFloat(c==null?0:((c.phase*5)%8)/8f)
            .putFloat(c==null?0:c.dx).putFloat(c==null?0:c.dy);
        b.putFloat(s.get(CONTACT)).putFloat(s.get(OCCLUSION)).putFloat(s.get(DIFF)).putFloat(0);
        b.putFloat(valid?s.ratio(HISTORY):0).putFloat(s.ratio(REJECTION)).putFloat(s.ratio(SHARPEN)).putFloat(0);
        Matrix4f prev=new Matrix4f();
        if (valid) {
            Vec3 d=c.position.subtract(p.position);
            prev.set(p.stable).translate((float)d.x,(float)d.y,(float)d.z);
        }
        prev.get(b.position(),b); b.position(b.position()+64);
        (c==null?prev:c.inverse).get(b.position(),b); b.position(b.position()+64);
    }
    void commit() {
        if (motionWritten) motion.commit();
        else motion.reset();
        settings.historyReady=compatible(pending,previous);
        previous=pending; phase=(pending.phase+1)%8; pending=null;
    }
}
