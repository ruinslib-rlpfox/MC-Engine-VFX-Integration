package dev.rlpfox.prismweave;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import net.neoforged.fml.loading.FMLPaths;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import static dev.rlpfox.prismweave.PrismWeave.id;

/** One world-space playback instance per registration. The preview is not required by the API. */
public final class NiagaraBridge implements AutoCloseable {
    static final int STRIDE = 80; // 一颗粒子只上传一次。当前与上一帧各两个半轴，另含中心和颜色。
    private Map<Long,NiagaraClip.Sprite> prior=new HashMap<>(), pending=new HashMap<>();
    private int submittedMask;
    private double submittedDrift;
    static long historyKey(int anchor,int id) { return ((long)anchor<<32) | Integer.toUnsignedLong(id); }
    private double last=-1;

    /** 按连续播放秒数提供局部粒子，单位和轴向同 NiagaraClip；每帧编号唯一，跨帧稳定。
     * 在绘制线程同步调用，不得保留输出端。单帧最多 8192 颗，另受全局预算限制。 */
    @FunctionalInterface
    public interface SpriteSource {
        void sample(double seconds, Consumer<NiagaraClip.Sprite> output);
    }
    private record Playback(SpriteSource source, double duration, Vec3 origin, boolean loop, UeMaterial material) {}
    private volatile Playback requested;
    private Playback current;
    private double start;
    private ByteBuffer vertices;
    private final PrismGraph.Registration registration;

    public NiagaraBridge(Identifier name, int order) {
        registration = PrismGraph.HDR_EFFECTS.register(name, order, this::render);
    }
    // 模型专用通道：每帧只消费这帧成功提交的骨骼实例，不启动独立计时器。
    NiagaraBridge(Identifier name,int order,int side) {
        registration=PrismGraph.HDR_EFFECTS.register(name,order,frame->renderLinked(frame,side));
    }
    private GlbPreview.Linked lastLink;
    private void renderLinked(PrismGraph.Frame frame,int side) {
        var link=GlbPreview.linked(side);
        if(link==null) { lastLink=null; return; }
        if(lastLink==null || link.take()!=lastLink.take() || link.cue()!=lastLink.cue() || !link.clip().equals(lastLink.clip())
            || !link.center().equals(lastLink.center()) || link.yaw()!=lastLink.yaw()) prior.clear();
        lastLink=link;
        var take=link.take();
        double seconds=link.sample().seconds(take.clip());
        // 使用固定的双槽中心作为原点，上一帧位置因此包含骨骼自身的移动。
        int count=draw(frame,link.center(),seconds,take.material(),take.clip()::sample,link);
        GlbPreview.submitted(side,link,submittedMask,count,submittedDrift);
    }
    static NiagaraClip.Sprite attach(NiagaraClip.Sprite p,org.joml.Vector3f offset,float c,float s,float weight) {
        return new NiagaraClip.Sprite(p.id(),c*p.x()+s*p.y()-100*offset.z,c*p.y()-s*p.x()+100*offset.x,
            p.z()+100*offset.y,p.width(),p.height(),p.degrees(),p.r(),p.g(),p.b(),p.alpha()*weight);
    }
    public void play(NiagaraClip clip, Vec3 origin, boolean loop) {
        play(clip, origin, loop, UeMaterial.DEFAULT);
    }
    public void play(NiagaraClip clip, Vec3 origin, boolean loop, UeMaterial material) {
        begin(clip::sample,clip.duration(),origin,loop,material);
    }
    /** 由程序生成的连续轨迹自行处理周期，折返和跨周期时仍能匹配上一帧。 */
    public void playSource(SpriteSource source, Vec3 origin, UeMaterial material) {
        begin(source,0,origin,false,material);
    }
    private void begin(SpriteSource source, double duration, Vec3 origin, boolean loop, UeMaterial material) {
        requested = new Playback(Objects.requireNonNull(source), duration, Objects.requireNonNull(origin), loop, Objects.requireNonNull(material));
        registration.setEnabled(true);
    }
    public void stop() { requested = null; }
    public void close() { registration.close(); stop(); }

    private record Loaded(ParticleTake first,ParticleTake second) {}
    private CompletableFuture<Loaded> loading;
    private Vec3 previewOrigin,offset;
    private NiagaraBridge partner;
    private ParticlePresets.Data presets;
    private String previewError;
    EffectPanel.Status previewStatus() {
        if (loading!=null) return EffectPanel.Status.waiting("读取中");
        if (requested!=null) {
            if (!playing() || partner!=null && !partner.playing()) return EffectPanel.Status.waiting("绘制暂停");
            return EffectPanel.Status.live(partner==null?"循环中":"同步中");
        }
        return previewError==null?EffectPanel.Status.OFF:EffectPanel.Status.fault(previewError);
    }

    private static Loaded readPreview(ParticlePresets.Data data,boolean pair) {
        var dir=FMLPaths.CONFIGDIR.get().resolve("prismweave");
        try {
            if(!pair) return new Loaded(ParticleTake.load(dir,"preview",data.clip(),data.material()),null);
            return new Loaded(ParticleTake.load(dir,"unreal_preview",null,data.material()),
                              ParticleTake.load(dir,"unity_preview",null,data.material()));
        } catch (IOException ex) { throw new java.util.concurrent.CompletionException(ex); }
    }
    void cancelPreview() {
        previewError=null;
        if (loading!=null) loading.cancel(false);
        loading=null;
        presets=null;
        previewOrigin=offset=null;
        if(partner!=null) partner.stop();
        partner=null;
        stop();
    }
    String toggle(Minecraft mc) { return toggle(mc,null); }
    String toggle(Minecraft mc,NiagaraBridge other) {
        if (loading!=null || requested!=null) { cancelPreview(); return "粒子预览已关闭"; }
        previewError=null;
        var origin=PreviewControls.target(mc,4);
        if (origin==null) return PreviewControls.BLOCKED;
        var data=ParticlePresets.current();
        presets=data;
        previewOrigin=origin;
        partner=other;
        boolean pair=other!=null;
        double yaw=Math.toRadians(mc.player.getYRot());
        offset=pair?new Vec3(-Math.cos(yaw)*1.15,0,-Math.sin(yaw)*1.15):Vec3.ZERO;
        loading=CompletableFuture.supplyAsync(()->readPreview(data,pair));
        return "正在准备粒子，按 "+(pair?PreviewControls.Action.PAIR:PreviewControls.Action.CLIP).shortcut()+" 取消";
    }
    // 只在客户端检查已完成的任务，不等待读盘。取消或切换世界后丢弃结果。
    void pollPreview(Minecraft mc) {
        var task=loading;
        if (task==null) return;
        if (mc.player==null || mc.level==null || presets!=ParticlePresets.current()) { cancelPreview(); return; }
        if (!task.isDone()) return;
        loading=null;
        String message;
        try {
            var loaded=task.getNow(null);
            var first=loaded.first();
            var second=loaded.second();
            // 两份数据都准备好才提交，下一次世界绘制用同一游戏时间起播。
            play(first.clip(),previewOrigin.subtract(offset),true,first.material());
            if(second==null) {
                message=(first.local()?"本地 ":"资源包 ")+first.clip().sourceSpace()+" 粒子已放在前方  ·  "+PreviewControls.Action.CLIP.shortcut()+" 停止";
            } else {
                partner.play(second.clip(),previewOrigin.add(offset),true,second.material());
                message="左 UE"+(first.local()?" 本地":" 样例")+"  /  右 Unity"+(second.local()?" 本地":" 样例")+"  ·  "+PreviewControls.Action.PAIR.shortcut()+" 停止";
            }
        } catch (RuntimeException ex) {
            LoggerFactory.getLogger("PrismGraph").warn("粒子预览读取失败",ex);
            var cause=ex.getCause()==null?ex:ex.getCause();
            cancelPreview(); // 双路中任一路提交失败，都不能留下半组回放。
            previewError="读取失败";
            message="粒子预览读取失败："+cause.getMessage();
        } finally { presets=null; previewOrigin=null; }
        mc.player.sendOverlayMessage(net.minecraft.network.chat.Component.literal(message));
        LoggerFactory.getLogger("PrismPreview").info("CLIP: {}",message);
    }

    void render(PrismGraph.Frame frame) {
        Playback effect = requested;
        if (effect == null) {
            if (current != null) { current = null; prior.clear(); pending.clear(); }
            return;
        }
        var state = frame.level();
        double now = (state.gameTime + (double)state.worldPartialTicks) / 20d;
        if (effect != current || now < start) { current = effect; start = now; prior.clear(); }
        double t = now - start;
        double length = effect.duration;
        if (length > 0 && effect.loop) t %= length;
        else if (length > 0 && t > length) return;
        draw(frame,effect.origin,t,effect.material,effect.source,null);
    }
    @FunctionalInterface interface Anchored { void accept(int anchor,NiagaraClip.Sprite sprite); }
    // 同一时段只插值一次。按粒子轮流分给各挂点，保留原有的全局预算与运动记录。
    static double distribute(GlbPreview.Linked link,double seconds,Anchored out) {
        float c=(float)Math.cos(link.yaw()),s=(float)Math.sin(link.yaw());
        var clip=link.take().clip();
        var effects=link.cue().effects();
        var streams=new java.util.EnumMap<ActionCues.Window,java.util.Iterator<NiagaraClip.Sprite>>(ActionCues.Window.class);
        var current=new java.util.EnumMap<ActionCues.Window,NiagaraClip.Sprite>(ActionCues.Window.class);
        double drift=link.driftMillis(seconds);
        double segment=link.sample().progress();
        for(var fx:effects) {
            double progress=fx.progress(segment);
            if(progress<0 || streams.containsKey(fx.window())) continue;
            double t=fx.window()==ActionCues.Window.FULL?seconds:progress*clip.duration();
            streams.put(fx.window(),clip.sprites(t));
            double expected=fx.progress(link.cue().window().progress(link.posePhase()));
            drift=Math.max(drift,Math.abs(t-expected*clip.duration())*1000);
        }
        while(true) {
            current.clear();
            for(var stream:streams.entrySet()) if(stream.getValue().hasNext()) current.put(stream.getKey(),stream.getValue().next());
            if(current.isEmpty()) return drift;
            for(int i=0;i<effects.size();i++) {
                var fx=effects.get(i);
                var p=current.get(fx.window());
                if(!fx.on() || p==null) continue;
                var sprite=stylize(p,fx,fx.progress(segment));
                out.accept(i,attach(sprite,link.offsets().get(i),c,s,link.sample().weight()));
            }
        }
    }
    // 在挂点局部空间内改变轨迹和色光；完全由动作相位和粒子编号驱动，倒放也可复现。
    private static NiagaraClip.Sprite stylize(NiagaraClip.Sprite p,ActionCues.PointFx fx,double t) {
        if(fx.effect()==ActionCues.Effect.ORIGINAL && fx.size()==ActionCues.Size.NORMAL) return p;
        float x=p.x(),y=p.y(),z=p.z(),w=p.width(),h=p.height(),angle=p.degrees();
        float r=p.r(),g=p.g(),b=p.b(),light=Math.max(r,Math.max(g,b));
        double phase=2*Math.PI*t+p.id()*2.39996323;
        switch(fx.effect()) {
            case FROST -> {
                x=x*.22f+32*(float)Math.cos(phase); y=y*.22f+32*(float)Math.sin(phase);
                z=z*.12f+6*(float)Math.sin(phase*2); angle+=(float)(360*t);
                r=.08f*light; g=.8f*light; b=2.5f*light;
            }
            case SPARK -> {
                x=x*.35f+9*(float)Math.sin(phase); y*=.45f; z=z*.2f+55-95*(float)t;
                w*=.48f; angle=12*(float)Math.sin(phase);
                r=2*light; g=.42f*light; b=.04f*light;
            }
            case VORTEX -> {
                float radius=12+22*(float)Math.sin(Math.PI*t);
                x=x*.15f+radius*(float)Math.cos(phase*2); y=y*.15f+radius*(float)Math.sin(phase*2);
                z=z*.15f+85*(float)t-35; angle-=(float)(720*t);
                r=1.1f*light; g=.18f*light; b=2.8f*light;
            }
            default -> { }
        }
        return new NiagaraClip.Sprite(p.id(),x,y,z,w*fx.size().scale,h*fx.size().scale,angle,r,g,b,p.alpha());
    }
    private int draw(PrismGraph.Frame frame,Vec3 origin,double t,UeMaterial material,SpriteSource source,GlbPreview.Linked link) {
        var state=frame.level();
        Vec3 local = origin.subtract(state.cameraRenderState.pos);
        if (vertices == null) vertices = ByteBuffer.allocateDirect(STRIDE * 128).order(ByteOrder.nativeOrder());
        vertices.clear();
        if (t<last || t-last>.35) prior.clear();
        last=t; pending.clear();
        var camera=state.cameraRenderState;
        clipPlanes.set(viewProjection.set(camera.projectionMatrix).mul(camera.viewRotationMatrix));
        var lamp=material.blockLight();
        lightRadius=lamp.enabled()?lamp.radius():0;
        maxVisible=ParticleResourceScheduler.clipLimit();
        submittedMask=0;
        if(link==null) source.sample(t,p->append(local,0,p));
        else submittedDrift=distribute(link,t,(anchor,p)->append(local,anchor,p));
        var swap=prior; prior=pending; pending=swap;
        int count = vertices.position() / STRIDE;
        if (count == 0) return 0;
        var encoder = frame.encoder();
        var buffer = encoder.transientMemory().uploadGpu(vertices.flip(), 16, GpuBuffer.USAGE_VERTEX);
        ParticleRenderer.draw(frame,material,count,buffer);
        return count;
    }
    boolean playing() { return requested!=null && registration.enabled(); }
    private final org.joml.Matrix4f viewProjection=new org.joml.Matrix4f();
    private final org.joml.FrustumIntersection clipPlanes=new org.joml.FrustumIntersection();
    private float lightRadius;
    private int maxVisible;
    private void append(Vec3 local,int anchor,NiagaraClip.Sprite p) {
        long key=historyKey(anchor,p.id());
        if (pending.size() >= maxVisible || pending.containsKey(key) || !(p.alpha()>0 && p.alpha()<=1)
            || !(p.width()>0 && p.width()<=1e5f && p.height()>0 && p.height()<=1e5f)
            || !(Math.abs(p.x())<=1e7f && Math.abs(p.y())<=1e7f && Math.abs(p.z())<=1e7f)
            || !Float.isFinite(p.degrees()) || !Float.isFinite(p.r()) || !Float.isFinite(p.g()) || !Float.isFinite(p.b())) return;
        // 包围球保留旋转后的四角和屏幕外仍能照亮方块的光源。裁掉后不占上传额度。
        float radius=Math.max(lightRadius,.005f*(float)Math.sqrt(p.width()*p.width()+p.height()*p.height()));
        if (!clipPlanes.testSphere((float)(local.x+p.y()*.01),(float)(local.y+p.z()*.01),
                (float)(local.z-p.x()*.01),radius+.1f) || !ParticleResourceScheduler.sprite()) return;
        submittedMask|=1<<anchor;
        pending.put(key,p);
        var previous=prior.get(key);
        var old=previous==null?p:previous;
        float ox=(float)(local.x+old.y()*.01),oy=(float)(local.y+old.z()*.01),oz=(float)(local.z-old.x()*.01);
        double rotation=Math.toRadians(-old.degrees());
        float oc=(float)Math.cos(rotation),os=(float)Math.sin(rotation);
        if (vertices.remaining() < STRIDE) {
            var larger = ByteBuffer.allocateDirect(vertices.capacity() * 2).order(ByteOrder.nativeOrder());
            vertices = larger.put(vertices.flip());
        }
        // UE +X forward, +Y right, +Z up -> MC north, east, up. Subtract camera in double precision.
        float x = (float)(local.x + p.y() * 0.01), y = (float)(local.y + p.z() * 0.01), z = (float)(local.z - p.x() * 0.01);
        double angle = Math.toRadians(-p.degrees());
        float c = (float)Math.cos(angle), s = (float)Math.sin(angle);
        float u=p.width()*.005f, v=p.height()*.005f, ou=old.width()*.005f, ov=old.height()*.005f;
        vertices.putFloat(x).putFloat(y).putFloat(z).putFloat(1);
        vertices.putFloat(c*u).putFloat(s*u).putFloat(-s*v).putFloat(c*v);
        vertices.putFloat(p.r()).putFloat(p.g()).putFloat(p.b()).putFloat(p.alpha());
        vertices.putFloat(ox).putFloat(oy).putFloat(oz).putFloat(previous==null?0:1);
        vertices.putFloat(oc*ou).putFloat(os*ou).putFloat(-os*ov).putFloat(oc*ov);
    }
}
