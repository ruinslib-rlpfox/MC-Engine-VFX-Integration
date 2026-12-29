package dev.rlpfox.prismweave;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.Commands;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import org.joml.Quaternionf;
import org.slf4j.LoggerFactory;
import java.nio.ByteBuffer;
import java.util.*;

/** 两个预览槽各自持有历史。主模型完成提交后才允许捕获，后处理不再解算骨骼。 */
final class MotionFx {
    record State(Vec3 origin,float yaw,float scale,Vec3 center,TrailFlow.Span span) implements TrailFlow.Anchor {}
    private static TrailFlow.V pos(Vec3 p) { return new TrailFlow.V(p.x,p.y,p.z); }
    private record Saved(int layers,boolean ribbon,boolean sway,Warp warp,int strength,int length,Binding[] bindings,boolean physics,boolean fast) {}
    private static volatile Saved beforeEclipse,beforeDomain;
    private static volatile int replay;
    private static volatile boolean physics;
    private static volatile boolean inspect;
    private static boolean sampling() { return inspect || ribbon || warp==Warp.ECLIPSE || beforeDomain!=null; }
    enum Warp {
        OFF("关"), WAVE("冲击波"), LENS("引力"), HEAT("热浪"), MIX("组合"), ECLIPSE("月蚀");
        final String title;
        Warp(String title) { this.title=title; }
    }
    private static volatile int layers;
    private static volatile boolean ribbon,sway,fast;
    private static String tailMode() { return !sway?"关":fast && physics?"高速甩尾":"普通摆尾"; }
    private static volatile Warp warp=Warp.OFF;
    private static volatile int strength=100,trailMillis=180;
    // 性能偏好不随神域开关还原，重新进入预设时也尊重手动降档。
    private static volatile boolean layered=true;
    private static volatile int volume=100;
    static volatile DomainBudget.Profile profile=DomainBudget.Profile.AUTO;
    static float scattering() { return volume*.01f; }
    static boolean moonShadows() { return beforeDomain!=null && warp==Warp.ECLIPSE; }
    private static Object world,eye,perspective;
    private static Vec3 camera;
    private static boolean limited;
    private static final ParticleResourceScheduler.PreviewGuard guard=new ParticleResourceScheduler.PreviewGuard();
    private static volatile int epoch;
    private static final Track[] tracks={new Track(),new Track()};
    private static final EnumSet<Part> broken=EnumSet.noneOf(Part.class);
    private enum Part { ECHO, RIBBON, WARP }
    private record Binding(String root,String tip) {}
    private static volatile Binding[] bindings=new Binding[2];
    static final class Track {
        Identifier key;
        GlbAsset.Model model;
        GlbAsset.Dynamics dynamics;
        GlbAsset owner;
        int springEpoch=-1;
        volatile boolean domainDrawn;
        final EclipseDomain.Clock show=new EclipseDomain.Clock();
        volatile EclipseDomain.Cue cue;
        float light() { return cue==null?1:cue.light(); }
        final PoseHistory<State> history=new PoseHistory<>();
        final PoseEcho echo=new PoseEcho();
        int version=-1,root=-1,tip=-1;
        volatile int drawn,segments;
        volatile TrailFlow.Motion motion=TrailFlow.REST;
        void cut() { history.reset(); motion=TrailFlow.REST; }
        GlbAsset.Anchors first,second;
        GlbAsset.Anchors anchors(GlbAsset asset,String name,SkinAsset.Clip clip,int row) {
            if(first!=null && first.row()==row) return first;
            if(second!=null && second.row()==row) return second;
            first=second;
            return second=asset.anchors(name,clip,row,root,tip);
        }
        boolean active,autoTail;
        double distance;
        String clip;
        double lastPhase;
        float lastBaked=Float.NaN;
        void release() {
            echo.close(); history.clear(); motion=TrailFlow.REST; model=null; active=false; version=-1; drawn=segments=0; first=second=null;
            owner=null; dynamics=null; domainDrawn=false; show.reset(); cue=null;
        }
        void bind(GlbAsset asset,Binding requested) {
            root=tip=-1; autoTail=false;
            if(requested!=null) {
                root=asset.bone(requested.root); tip=asset.bone(requested.tip); return;
            }
            var chain=asset.tailChain();
            if(chain.length>=4) { autoTail=true; root=chain[chain.length*2/3]; tip=chain[chain.length-1]; return; }
            for(String name:List.of("rightTip","weapon_tip","blade_tip","hand_r","RightHand","tail")) {
                tip=asset.bone(name);
                if(tip>=0 && (root=asset.parentOf(tip))>=0) return;
            }
            for(int bone:asset.bones()) if(asset.parentOf(bone)>=0) { root=asset.parentOf(bone); tip=bone; return; }
        }
    }
    static void register(RegisterRenderPipelinesEvent e) {
        e.registerOptionalPipeline(PoseEcho.PIPE); e.registerOptionalPipeline(BoneRibbon.PIPE); e.registerOptionalPipeline(SpaceWarp.PIPE); e.registerOptionalPipeline(SpaceWarp.AIR);
    }
    static void reset() { epoch++; }
    static void release() {
        for(var t:tracks) t.release();
        SpaceWarp.release();
        broken.clear(); guard.idle(); world=eye=perspective=camera=null;
    }
    static void begin(PrismGraph.Frame frame) {
        for(var t:tracks) { t.active=t.domainDrawn=false; t.drawn=t.segments=0; }
        if(!enabled(0)) { guard.idle(); return; }
        var mc=net.minecraft.client.Minecraft.getInstance();
        var pos=frame.level().cameraRenderState.pos;
        if(world!=mc.level || eye!=mc.getCameraEntity() || perspective!=mc.options.getCameraType()
            || camera==null || pos.distanceToSqr(camera)>36) reset();
        world=mc.level; eye=mc.getCameraEntity(); perspective=mc.options.getCameraType(); camera=pos;
        long time=System.nanoTime();
        if(guard.frame(time,(tracks[0].model!=null || tracks[1].model!=null) && mc.isWindowActive()
            && (mc.gui.screen()==null || mc.gui.screen() instanceof EffectScreen))) {
            stop(); PreviewControls.warn("连续严重掉帧，已关闭动作特效，模型继续播放");
        }
        limited=guard.limited() || guard.cooling(time);
    }
    static boolean enabled(double distance) { return distance<=40 && (layers>0 || sampling() || warp!=Warp.OFF || sway || physics); }
    static GlbAsset.Dynamics dynamics(int side,GlbAsset asset,double now,String clip,double phase) {
        var t=tracks[side];
        if(!physics || limited || !asset.flexible()) { t.dynamics=null; t.owner=null; return null; }
        if(t.owner!=asset || t.springEpoch!=epoch || !clip.equals(t.clip) || phase<t.lastPhase-1e-4 && asset.modified(clip)) {
            t.dynamics=new GlbAsset.Dynamics(asset); t.owner=asset; t.springEpoch=epoch;
        }
        t.dynamics.now=now;
        t.dynamics.layered=layered;
        t.dynamics.domain=beforeDomain==null?null:t.show.at(now,replay);
        t.dynamics.strike=!fast || !sway?Double.NaN:t.dynamics.domain!=null?t.dynamics.domain.age()-6:now-2*Math.floor(now/2)-.78;
        return t.dynamics;
    }
    static double sway(double now) { return sway?now:Double.NaN; }
    private static Vec3 point(org.joml.Vector3f local,Quaternionf rotation,float scale,Vec3 origin) {
        var p=rotation.transform(local.mul(scale));
        if(!p.isFinite()) throw new IllegalArgumentException("挂点坐标无效");
        return origin.add(p.x,p.y,p.z);
    }
    static void capture(int side,Identifier key,GlbAsset.Model model,GlbAsset asset,double now,SkeletalMeshes.Animation main,double phase,int tier,
                        Vec3 origin,float yaw,Quaternionf rotation,ByteBuffer pose,double distance) {
        var t=tracks[side];
        try { sample(t,side,key,model,asset,now,main,phase,tier,origin,yaw,rotation,pose,distance); }
        catch(RuntimeException bad) {
            t.active=false; stop();
            LoggerFactory.getLogger("PrismMotion").warn("挂点采样失败",bad);
            PreviewControls.warn("动作特效已关闭，原模型继续播放");
        }
    }
    private static void sample(Track t,int side,Identifier key,GlbAsset.Model model,GlbAsset asset,double now,SkeletalMeshes.Animation main,double phase,int tier,
                               Vec3 origin,float yaw,Quaternionf rotation,ByteBuffer pose,double distance) {
        String clip=main.clip();
        if(t.model!=model) { if(t.model!=null) t.release(); t.key=key; t.model=model; }
        if(t.version!=epoch) {
            t.cut(); t.first=t.second=null; t.version=epoch;
            if(layers==0) { t.echo.close(); t.history.clear(); }
            t.bind(asset,bindings[side]);
        }
        if(t.history.size()>0 && (!clip.equals(t.clip) || phase<t.lastPhase-1e-4 && asset.modified(clip)
            || t.history.back(0).state().origin.distanceToSqr(origin)>.64 || t.history.back(0).state().yaw!=yaw)) t.cut();
        float scale=model.previewScale();
        var c=rotation.transform(new org.joml.Vector3f(model.center()).mul(scale));
        var center=origin.add(c.x,c.y,c.z);
        Vec3 root=center,tip=center;
        var anim=model.skin().clips().get(clip);
        float row=anim.frame(main.seconds(),false);
        if(tier>=2) row=(float)Math.floor(row+.5f);
        boolean analyze=sampling() && t.root>=0 && t.tip>=0;
        if(analyze) {
            if(pose!=null) {
                root=point(asset.posedBone(t.root),rotation,scale,origin);
                tip=point(asset.posedBone(t.tip),rotation,scale,origin);
            } else {
                var a=t.anchors(asset,clip,anim,(int)row);
                float mix=row-(int)row;
                var b=mix==0?a:t.anchors(asset,clip,anim,(int)row+1);
                root=point(new org.joml.Vector3f(a.root()).lerp(b.root(),mix),rotation,scale,origin);
                tip=point(new org.joml.Vector3f(a.tip()).lerp(b.tip(),mix),rotation,scale,origin);
            }
        }
        // 自动尾链的末节通常埋在毛束内，沿尾段方向将亮边移到毛束外；手动选点仍精确贴骨。
        if(t.autoTail && analyze) tip=tip.add(tip.subtract(root).scale(.45));
        var span=new TrailFlow.Span(pos(root),pos(tip));
        var state=new State(origin,yaw,scale,center,span);
        if(t.history.size()>0) {
            var sample=t.history.back(0);
            var old=sample.state().span;
            if(now-sample.time()>.11 || now<sample.time()-1e-6 || old.tip().sub(span.tip()).square()>2.25
                || old.root().sub(span.root()).square()>2.25 || old.axis().dot(span.axis())<0) t.cut();
        }
        var last=t.history.size()==0?null:t.history.back(0);
        // 暂停时复用同一份显存行；编辑器在原时间上修改关节时仍立即刷新。
        boolean frozen=last!=null && now==last.time() && state.equals(last.state())
            && (layers==0 || (pose==null ? row==t.lastBaked : pose.equals(last.pose())));
        if(!frozen) {
            if(layers>0 && pose==null) t.history.appendBaked(now,state,model.skin().poses(),model.skin().width()*16,row);
            else t.history.append(now,state,layers>0?pose:null);
            t.motion=analyze?TrailFlow.analyze(t.history,t.motion,beforeDomain!=null):TrailFlow.REST;
        }
        t.cue=beforeDomain==null?null:t.show.at(now,replay);
        t.lastBaked=pose==null?row:Float.NaN;
        t.active=true; t.distance=distance; t.clip=clip; t.lastPhase=phase;
    }
    private static void safe(Part part,Runnable draw) {
        if(broken.contains(part)) return;
        try { draw.run(); }
        catch(RuntimeException error) {
            broken.add(part);
            LoggerFactory.getLogger("PrismMotion").warn("暂停动作特效 {}",part,error);
            PreviewControls.warn(switch(part) { case ECHO->"动作残影"; case RIBBON->"动态拖尾"; case WARP->"空间扭曲"; }+"不可用，重载资源后重试");
        }
    }
    private static volatile String warpWait="待预览";
    static void draw(PrismGraph.Frame frame,TemporalView temporal,boolean resolved) {
        for(var t:tracks) if(!t.active && (t.model!=null || t.owner!=null)) t.release();
        if(!tracks[0].active && !tracks[1].active) { warpWait="待入镜"; return; }
        if(warp!=Warp.OFF) {
            // 短时卡顿只切换采样预算。神域仍按原时钟绘制，不能只剩一轮月亮。
            boolean allow=!limited || moonShadows();
            warpWait=allow?"暂不可用":"掉帧保护";
            if(allow) safe(Part.WARP,()->warpWait=SpaceWarp.draw(frame,temporal,resolved,tracks,warp,strength,limited));
        }
        int far=tracks[0].distance>tracks[1].distance?0:1;
        for(int i=0;i<2;i++) {
            var t=tracks[far^i]; if(!t.active || t.history.size()==0) continue;
            if(t.light()<=0) continue;
            if(layers>0 && t.history.size()>=2) safe(Part.ECHO,()->t.echo.draw(frame,t,limited?1:layers));
            boolean domain=t.cue!=null;
            if(ribbon || domain) safe(Part.RIBBON,()->t.segments=BoneRibbon.draw(frame,t,trailMillis*.001,
                beforeEclipse!=null || domain,limited || t.distance>18,ribbon,domain));
        }
    }
    static void stop() { eclipse(false); layers=0; inspect=ribbon=sway=physics=fast=false; warp=Warp.OFF; reset(); }
    private static Saved save() { return new Saved(layers,ribbon,sway,warp,strength,trailMillis,bindings,physics,fast); }
    private static void restore(Saved prior) {
        layers=prior.layers; ribbon=prior.ribbon; sway=prior.sway; warp=prior.warp;
        strength=prior.strength; trailMillis=prior.length; bindings=prior.bindings; physics=prior.physics; fast=prior.fast;
    }
    private static void preset() {
        bindings=new Binding[2]; layers=2; ribbon=sway=true; warp=Warp.ECLIPSE; strength=100; trailMillis=320;
    }
    private static void domain(boolean on) {
        if(on) {
            if(beforeDomain==null) beforeDomain=save();
            preset(); physics=fast=true; replay++;
        } else if(beforeDomain!=null) { restore(beforeDomain); beforeDomain=null; }
    }
    private static void eclipse(boolean on) {
        domain(false);
        if(on) {
            if(beforeEclipse==null) beforeEclipse=save();
            preset();
        } else if(beforeEclipse!=null) { restore(beforeEclipse); beforeEclipse=null; }
    }
    private static String analysis() {
        if(!sampling()) return "请先开启动态拖尾，或输入 /prismweave model fx analyze on";
        var text=new StringBuilder();
        for(int i=0;i<tracks.length;i++) {
            var t=tracks[i]; if(!t.active) continue;
            var m=t.motion;
            text.append(String.format(Locale.ROOT,"%s %s %.2f 格/动作秒 · 转角 %.0f° · 能量 %.0f%% %s ",
                i==0?"UE":"Unity",m.label(),m.speed(),Math.toDegrees(Math.acos(1-m.turn())),100*m.energy(),m.pulse()!=null?"涟漪":""));
            var d=t.dynamics;
            if(d!=null && d.offsets!=null && d.fur!=null) {
                text.append("尾毛 12 束 · ");
                if(d.cloth!=null) text.append("毛布接触 ").append(d.fur.clothHits).append(d.fur.limited?" 已达上限 · ":" · ")
                    .append("挂住 ").append(d.fur.wrapped()).append(" · 累计解缠 ").append(d.fur.released).append(" · ");
            }
            if(t.cue!=null) text.append(String.format(Locale.ROOT,"引力半径 %.1f 格 · ",EclipseDomain.field(t.cue)));
            if(d!=null && d.offsets!=null && d.cloth!=null && d.cloth.self!=null) {
                var self=d.cloth.self;
                text.append("衣摆接触 ").append(self.hits).append(" · 边缘 ").append(self.rimHits)
                    .append(self.limited?" · 已达上限 ":" ");
            }
        }
        return text.isEmpty()?"等待模型入镜":text.toString();
    }
    private static String status() {
        return (beforeDomain!=null?"月蚀星河神域 · ":beforeEclipse!=null?"月蚀星河 · ":"")+"残影 "+layers+" 层 · 拖尾"+(ribbon?"开":"关")+" · 扭曲"+warp.title+" · 尾部"+tailMode()+" · 骨骼物理"+(physics?"开":"关")+(GlbPreview.previewMask()==0?" · 请先预览模型":"");
    }
    private static String set(String key,int value) {
        switch(key) {
            case "demo" -> { eclipse(false); layers=2; ribbon=true; warp=Warp.MIX; sway=true; }
            case "eclipse" -> eclipse(value!=0);
            case "domain" -> domain(value!=0);
            case "physics" -> physics=value!=0;
            case "analyze" -> { inspect=value!=0; reset(); return inspect?"动作分析已开启，输入 /prismweave model fx analyze 查看":"独立分析已关；拖尾仍会自动分析动作"; }
            case "echo" -> layers=value;
            case "trail" -> ribbon=value!=0;
            case "tail" -> { sway=value!=0; fast=value==2; if(fast) physics=true; }
            case "warp" -> { boolean prior=sampling(); warp=Warp.values()[value]; if(prior!=sampling()) reset(); return status(); }
            case "fabric" -> {
                if(layered!=(value!=0)) { layered=value!=0; reset(); }
                return layered?"近景衣摆 · 多层自碰撞":"近景衣摆 · 轻量模式，保留骨骼和网格";
            }
            case "volume" -> { volume=value; return "神域体积光 "+volume+"%"; }
            case "strength" -> { strength=value; return "扭曲强度 "+value+"%"; }
            case "length" -> { trailMillis=value; return "拖尾时长 "+value+" 毫秒"; }
            case "auto" -> bindings=new Binding[2];
            case "off" -> stop();
        }
        reset(); return status();
    }
    private static int command(String key,int value) { PreviewControls.warn(set(key,value)); return 1; }
    private static String cycle(String key) {
        return switch(key) {
            case "tail" -> { set(key,fast && physics?1:2); yield tailMode(); }
            case "echo" -> { set(key,layers%3+1); yield "残影上限 "+layers+" 层"; }
            case "trail" -> {
                if(!ribbon) set(key,1);
                yield set("length",trailMillis<180?180:trailMillis<300?300:100);
            }
            case "warp" -> { set(key,warp.ordinal()%(Warp.values().length-1)+1); yield "扭曲 · "+warp.title; }
            default -> throw new IllegalArgumentException(key);
        };
    }
    static EffectPanel.Row row(String title,int tint,String key) {
        if(key.equals("physics")) return new EffectPanel.Row(title,tint,()->{
            if(!physics) return EffectPanel.Status.OFF;
            if(GlbPreview.previewMask()==0) return EffectPanel.Status.waiting("待预览");
            if(!GlbPreview.hasDynamics()) return EffectPanel.Status.waiting("无匹配骨链");
            if(limited) return EffectPanel.Status.waiting("掉帧保护");
            for(var track:tracks) {
                var d=track.dynamics;
                if(d!=null && d.offsets!=null) return EffectPanel.Status.live(layered?"多层衣摆碰撞":"轻量网格衣摆");
            }
            return tracks[0].dynamics!=null || tracks[1].dynamics!=null?EffectPanel.Status.live("惯性跟随"):EffectPanel.Status.waiting("待入镜");
        },()->set(key,1),()->set(key,0),()->{
            if(!physics) set(key,1);
            return set("fabric",layered?0:1);
        });
        if(key.equals("domain")) return new EffectPanel.Row(title,tint,()->{
            if(beforeDomain==null) return EffectPanel.Status.OFF;
            if(GlbPreview.previewMask()==0) return EffectPanel.Status.waiting("待预览");
            for(var t:tracks) {
                var q=t.cue;
                if(q!=null && (t.domainDrawn || t.active && q.light()==0))
                    return EffectPanel.Status.live((limited || t.distance>18?"精简 · ":"")+q.stage());
            }
            return EffectPanel.Status.waiting("待入镜或拉远");
        },()->set(key,1),()->set(key,0));
        if(key.equals("eclipse")) return new EffectPanel.Row(title,tint,()->{
            if(beforeEclipse==null || beforeDomain!=null) return EffectPanel.Status.OFF;
            if(GlbPreview.previewMask()==0) return EffectPanel.Status.waiting("待预览");
            if(!ribbon) return EffectPanel.Status.waiting("拖尾已关");
            if(limited) return EffectPanel.Status.live("精简模式");
            var t=tracks[0].segments>=tracks[1].segments?tracks[0]:tracks[1];
            if(t.segments==0) return EffectPanel.Status.waiting(GlbPreview.hasTail()?"待摆尾":"待骨骼移动");
            return EffectPanel.Status.live(t.motion.label()+" · "+Math.round(t.motion.energy()*100)+"%");
        },()->set(key,1),()->set(key,0));
        return new EffectPanel.Row(title,tint,()->{
            int value=switch(key) { case "echo"->layers; case "trail"->ribbon?1:0; case "tail"->sway?1:0; default->warp.ordinal(); };
            if(value==0) return EffectPanel.Status.OFF;
            if(GlbPreview.previewMask()==0) return EffectPanel.Status.waiting("待预览");
            if(key.equals("tail") && !GlbPreview.hasTail()) return EffectPanel.Status.waiting("无尾骨链");
            String wait=warpWait;
            if(key.equals("warp") && wait!=null) return EffectPanel.Status.waiting(wait);
            int segments=tracks[0].segments+tracks[1].segments;
            if(key.equals("trail") && segments==0) return EffectPanel.Status.waiting("待骨骼移动");
            return EffectPanel.Status.live(switch(key) {
                case "echo" -> (tracks[0].drawn+tracks[1].drawn)+" 个残影";
                case "trail" -> segments+" 段 · "+trailMillis+"ms";
                case "warp" -> warp.title+" · "+strength+"%";
                case "tail" -> fast && limited?"精简摆尾":tailMode();
                default -> "已开启";
            });
        },()->set(key,key.equals("warp")?4:key.equals("echo")?2:1),()->set(key,0),()->cycle(key));
    }
    static void commands(RegisterClientCommandsEvent e) {
        var fx=Commands.literal("fx").executes(c->{ PreviewControls.warn(status()); return 1; });
        for(String key:List.of("demo","off","auto")) fx.then(Commands.literal(key).executes(c->command(key,0)));
        for(String key:List.of("eclipse","domain","physics")) fx.then(Commands.literal(key).executes(c->command(key,1))
            .then(Commands.literal("on").executes(c->command(key,1)))
            .then(Commands.literal("off").executes(c->command(key,0))));
        fx.then(Commands.literal("analyze").executes(c->{ PreviewControls.warn(analysis()); return 1; })
            .then(Commands.literal("on").executes(c->command("analyze",1)))
            .then(Commands.literal("off").executes(c->command("analyze",0))));
        for(String key:List.of("trail","tail")) {
            var toggle=Commands.literal(key).then(Commands.literal("on").executes(c->command(key,1)))
                .then(Commands.literal("off").executes(c->command(key,0)));
            if(key.equals("tail")) toggle.then(Commands.literal("fast").executes(c->command(key,2)));
            fx.then(toggle);
        }
        fx.then(Commands.literal("fabric").then(Commands.literal("full").executes(c->command("fabric",1)))
            .then(Commands.literal("lite").executes(c->command("fabric",0))));
        var budget=Commands.literal("budget").executes(c->{
            PreviewControls.warn("神域光雾 · "+(beforeDomain==null?"请先开启神域":SpaceWarp.budgetStatus())); return 1;
        });
        for(var option:DomainBudget.Profile.values()) budget.then(Commands.literal(option.name().toLowerCase(Locale.ROOT)).executes(c->{
            profile=option;
            PreviewControls.warn("神域预算 · "+switch(option) { case AUTO->"自动识别"; case DESKTOP->"电脑"; case MOBILE->"手机"; });
            return 1;
        }));
        fx.then(budget);
        fx.then(Commands.literal("volume").then(Commands.argument("percent",IntegerArgumentType.integer(0,150)).executes(c->command("volume",IntegerArgumentType.getInteger(c,"percent")))));
        fx.then(Commands.literal("echo").then(Commands.argument("layers",IntegerArgumentType.integer(0,3)).executes(c->command("echo",IntegerArgumentType.getInteger(c,"layers")))));
        fx.then(Commands.literal("strength").then(Commands.argument("percent",IntegerArgumentType.integer(10,200)).executes(c->command("strength",IntegerArgumentType.getInteger(c,"percent")))));
        fx.then(Commands.literal("length").then(Commands.argument("ms",IntegerArgumentType.integer(50,350)).executes(c->command("length",IntegerArgumentType.getInteger(c,"ms")))));
        var lens=Commands.literal("warp");
        for(var w:Warp.values()) lens.then(Commands.literal(w.name().toLowerCase(Locale.ROOT)).executes(c->command("warp",w.ordinal())));
        fx.then(lens);
        var bind=Commands.literal("bind");
        for(String side:List.of("unreal","unity")) bind.then(Commands.literal(side).then(Commands.argument("root",StringArgumentType.string())
            .then(Commands.argument("tip",StringArgumentType.string()).executes(c->{
                int index=side.equals("unreal")?0:1;
                var pair=new Binding(StringArgumentType.getString(c,"root"),StringArgumentType.getString(c,"tip"));
                if(!GlbPreview.validPair(index,pair.root,pair.tip)) { PreviewControls.warn("请选择已加载模型中两根不同的骨骼，名称区分大小写"); return 0; }
                var next=bindings.clone(); next[index]=pair; bindings=next; ribbon=true; reset();
                PreviewControls.warn("拖尾："+pair.root+" → "+pair.tip); return 1;
            }))));
        fx.then(bind);
        e.getDispatcher().register(Commands.literal(PrismWeave.MOD_ID).then(Commands.literal("model").then(fx)));
    }
}
