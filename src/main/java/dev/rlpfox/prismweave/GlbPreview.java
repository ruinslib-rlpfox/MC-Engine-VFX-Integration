package dev.rlpfox.prismweave;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.*;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.LoggerFactory;
import java.io.*;
import java.nio.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import static dev.rlpfox.prismweave.PrismWeave.id;

/** 双槽预览使用原有的骨骼实例队列，不开启或切换世界光影。 */
final class GlbPreview {
    private static final Identifier[] IDS={id("meshes/unreal.glb"),id("meshes/unity.glb")};
    private static final String[] LABEL={"UE","Unity"};
    private record Slot(GlbAsset.Model model,String source,List<String> local,Map<String,String> borrowed,int matched,GlbAsset asset,String identity,String config) {
        ModelMotion.Library library() { return model==null?null:new ModelMotion.Library(local,borrowed,model.skin().clips()); }
    }
    private record Playback(Vec3 center,float yaw,int mask,ModelMotion current,ModelMotion previous,float mix,ModelMotion.Clock clock) {}
    enum View {
        PBR("物理材质"), BASE("底色"), METAL("金属度"), ROUGH("粗糙度"), NORMAL("视角法线"), AO("环境遮蔽"), GLOW("自发光"),
        SPECULAR("高光强度"), SPECULARCOLOR("高光颜色"), COAT("清漆覆盖"), COATROUGH("清漆粗糙度"),
        REFLECTION("环境反射"), SHEEN("绒面颜色"), SHEENROUGH("绒面粗糙度"),
        GRAIN("拉丝强度"), LAMPS("配方灯光");
        final String label;
        View(String label) { this.label=label; }
    }
    private static volatile View view=View.PBR;
    private static final String[] LIGHTS={"天空","棚灯","关闭","场景","屏幕"};
    private static volatile int environment;
    static volatile int denoise=1,bounces=2;
    static volatile boolean contact=true;
    private static final List<String> FILTERS=List.of("关闭","标准","加强");
    static String environmentName() { return LIGHTS[environment]; }
    static void cycleEnvironment() { environment=(environment+1)%LIGHTS.length; }
    static String viewName() { return view.label; }
    static void toggleReflection() { view=view==View.REFLECTION?View.PBR:View.REFLECTION; }
    static boolean paused() { var p=playback; return p!=null && p.clock.paused(); }
    private static double seconds(Minecraft mc) {
        return (mc.level.getGameTime()+(double)mc.getDeltaTracker().getGameTimeDeltaPartialTick(false))/20;
    }
    static ModelMotion.Cursor cursor(Minecraft mc,int side) {
        var p=playback;
        if(mc.level==null || p==null || (p.mask&(1<<side))==0) return null;
        var track=p.current.track(side); var slot=slots.get(IDS[side]);
        if(track==null || slot==null || slot.model==null) return null;
        var clip=slot.model.skin().clips().get(track.name());
        if(clip==null) return null;
        return new ModelMotion.Cursor(track.name(),track.duration(),p.current.phase(side,p.clock.at(seconds(mc))),clip.intervals());
    }
    // 菜单内直接更新不可变的播放快照，不等待关闭菜单后的命令队列。
    static void transport(Minecraft mc,boolean freeze,Double fraction) {
        var old=playback;
        if(mc.level==null || old==null) return;
        double time=seconds(mc);
        var clock=old.clock.paused()==freeze?old.clock:old.clock.toggle(time);
        if(fraction!=null) { director.stop(); MotionFx.reset(); }
        var motion=fraction==null?old.current:old.current.seek(Math.clamp(fraction,0,1),clock.at(time));
        playback=new Playback(old.center,old.yaw,old.mask,motion,fraction!=null && old.mix<0?null:old.previous,old.mix,clock);
    }
    private static Path editPath(int side,String identity) {
        return FMLPaths.CONFIGDIR.get().resolve("prismweave/edits/"+(side==0?"unreal-":"unity-")+identity+".json");
    }
    static GlbAsset editor(int side) {
        var slot=slots.get(IDS[side]); var p=playback;
        return slot==null || p==null || p.current.borrow() && p.current.leader()!=side?null:slot.asset;
    }
    static String save(int side) {
        var slot=slots.get(IDS[side]);
        if(slot==null || slot.asset==null) return "请先加载模型";
        try {
            slot.asset.edits.save(editPath(side,slot.identity),slot.identity);
            return LABEL[side]+" 关键帧已保存";
        } catch(IOException | RuntimeException error) {
            LoggerFactory.getLogger("PrismMesh").warn("保存关键帧失败",error); return "保存失败，请检查配置目录";
        }
    }
    private static volatile boolean exporting;
    static String export(int side,boolean all,java.util.function.Consumer<String> notice) {
        var p=playback; var slot=slots.get(IDS[side]);
        if(exporting) return "上次导出尚未结束";
        if(p==null || slot==null || editor(side)==null) return "请在动作来源侧导出";
        String main=p.current.track(side).name();
        float mix=p.previous==null?0:Math.max(0,p.mix);
        String second=mix==0?main:p.previous.track(side).name();
        var edits=slot.asset.edits.snapshot();
        var folder=FMLPaths.CONFIGDIR.get().resolve("prismweave/exports");
        var mc=Minecraft.getInstance();
        exporting=true;
        Thread.startVirtualThread(()->{
            String result;
            try {
                byte[] bytes=all?slot.asset.exportAll(edits):slot.asset.exportClip(main,second,mix,edits);
                Files.createDirectories(folder);
                var file=folder.resolve((side==0?"ue-":"unity-")+(all?"all-":"")+System.currentTimeMillis()+".glb");
                var tmp=Files.createTempFile(folder,"clip-",".tmp");
                try { Files.write(tmp,bytes); Files.move(tmp,file); }
                finally { Files.deleteIfExists(tmp); }
                result="已导出："+file.getFileName();
            } catch(IOException | RuntimeException error) {
                LoggerFactory.getLogger("PrismMesh").warn("导出模型失败",error);
                result=error instanceof IllegalArgumentException?"导出失败："+error.getMessage():"导出失败，请检查日志";
            } finally { exporting=false; }
            String text=result;
            mc.execute(()->{ notice.accept(text); PreviewControls.warn(text); });
        });
        return all?"正在分别写入 "+slot.local.size()+" 段动作…":"正在导出当前动作…";
    }
    static final MotionDirector director=new MotionDirector();
    private static void transition(Playback p,ModelMotion motion,double now) {
        playback=new Playback(p.center,p.yaw,p.mask,motion,p.current,-2,p.clock);
    }
    static String direct(Minecraft mc,int side,int button) {
        var p=playback;
        if(mc.level==null || p==null || p.current.track(side)==null) return "请先预览模型";
        double now=p.clock.at(seconds(mc));
        if(button<8) return director.edit(button,p.current,side,now);
        var next=button==8?director.play(p.current,now):director.interrupt(now);
        if(next==null) return button==8?"先添加一段动作":"未在串播";
        transition(p,next,now);
        if(button==8 && p.clock.paused()) transport(mc,false,null);
        return button==8?"开始串播":"已返回原动作";
    }
    static int mixPercent() { var p=playback; return p==null?0:Math.max(0,Math.round(p.mix*100)); }
    static String mixName(int side) {
        var p=playback;
        if(p==null || p.previous==null || p.mix<=0 || p.previous.track(side)==null) return "";
        return " + "+p.previous.track(side).name()+" "+mixPercent()+"%";
    }
    static String adjustMotion(Minecraft mc,int side,int delta) {
        var p=playback; if(p==null || mc.level==null) return "请先播放";
        var libraries=new ModelMotion.Library[2];
        for(int i=0;i<2;i++) { var s=slots.get(IDS[i]); if(s!=null) libraries[i]=s.library(); }
        double now=p.clock.at(seconds(mc));
        var next=ModelMotion.select(libraries,p.current,p.current.leader(),p.current.borrow(),true,now);
        if(director.running()) { director.stop(); p=new Playback(p.center,p.yaw,p.mask,p.current.resumeAt(now,now),null,0,p.clock); playback=p; }
        float amount=Math.clamp(mixPercent()+delta,0,100)*.01f;
        if(delta!=0 && amount==0) {
            playback=new Playback(p.center,p.yaw,p.mask,p.current,null,0,p.clock); return "已关闭混合";
        }
        if(next==null) return "下一段无法借用";
        boolean different=false;
        for(int i=0;i<2;i++) if((p.mask&(1<<i))!=0 && next.track(i)!=null && !next.track(i).name().equals(p.current.track(i).name())) different=true;
        if(!different) return "只有一段动作";
        if(delta==0) playback=new Playback(p.center,p.yaw,p.mask,next,p.clock.paused()?null:p.current,-1,p.clock);
        else playback=new Playback(p.center,p.yaw,p.mask,p.current,next,amount,p.clock);
        return delta==0?"已切换动作":next.track(side).name().equals(p.current.track(side).name())?"本侧只有一段动作":"下一段占 "+mixPercent()+"%";
    }
    static String summary(int side) {
        var slot=slots.get(IDS[side]);
        if(slot==null) return "等待资源";
        if(slot.model==null) return slot.source;
        var p=playback;
        var track=p==null || (p.mask&(1<<side))==0?null:p.current.track(side);
        return slot.source+" · "+(track==null?slot.model.geometry().near()/3+" 面":track.name());
    }
    // 拖入只在本次客户端会话中生效，不改写原文件，也不读取拖入目录里的其他文件。
    private static volatile Path[] temporary=new Path[2];
    private static volatile Map<Integer,PrismResourceManager.ModelState> portable=Map.of();
    static Map<Integer,PrismResourceManager.Snapshot> snapshots() {
        var result=new HashMap<Integer,PrismResourceManager.Snapshot>();
        for(int i=0;i<2;i++) {
            var slot=slots.get(IDS[i]);
            if(slot!=null && slot.asset!=null) result.put(i,new PrismResourceManager.Snapshot(slot.config,slot.identity,slot.asset.edits.snapshot()));
        }
        return Map.copyOf(result);
    }
    static ModelLibrary library() { return new ModelLibrary(FMLPaths.CONFIGDIR.get().resolve("prismweave/library")); }
    static ModelLibrary.Source librarySource(int side) {
        var slot=slots.get(IDS[side]); var path=temporary[side];
        if(reloading || slot==null || slot.asset==null) return null;
        String name=path==null?LABEL[side]+"_"+slot.source:path.getFileName().toString().replaceFirst("^\\d{4,}_","");
        return new ModelLibrary.Source(name,slot.asset);
    }
    private static volatile boolean reloading;
    private static String activePack="";
    static String activePack() { return activePack; }
    static boolean busy() { return reloading; }
    static Path selectedPath(int side) { return temporary[side]; }
    static int previewMask() { var p=playback; return p==null?0:p.mask; }
    static boolean validPair(int side,String a,String b) {
        var s=slots.get(IDS[side]);
        return s!=null && s.asset!=null && !a.equals(b) && s.asset.bone(a)>=0 && s.asset.bone(b)>=0;
    }
    static boolean hasDynamics() {
        for(int i=0;i<2;i++) {
            var s=slots.get(IDS[i]);
            if((previewMask()&(1<<i))!=0 && s!=null && s.asset!=null && s.asset.flexible()) return true;
        }
        return false;
    }
    static boolean hasTail() {
        for(int i=0;i<2;i++) {
            var s=slots.get(IDS[i]);
            if((previewMask()&(1<<i))!=0 && s!=null && s.asset!=null && s.asset.tailChain().length>=4) return true;
        }
        return false;
    }

    // 选择页只提交一次。提前检查放置位置，加载失败时不触碰原来的预览。
    static void applyPicker(Minecraft mc,int mask,Path[] selected,boolean enabled,java.util.function.Consumer<String> error,Runnable done) {
        if(reloading) { error.accept("模型正在加载，请稍候"); return; }
        if(mc.level==null || mc.player==null) { error.accept("请先进入世界"); return; }
        // 两个标签页共用一次后台加载；只切换显示方式时复用当前模型。
        var next=selected.clone();
        boolean change=!java.util.Arrays.equals(next,temporary);
        if(!change && previewMask()==(enabled?mask:0)) { done.run(); return; }
        var world=mc.level;
        Vec3 pos=enabled?PreviewControls.target(mc,5):null;
        if(enabled && pos==null) { error.accept(PreviewControls.BLOCKED); return; }
        for(int i=0;i<2;i++) {
            if(change && next[i]!=null && !Files.isRegularFile(next[i],java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                error.accept(LABEL[i]+" 模型文件已移走，请刷新列表"); return;
            }
            if(enabled && (mask&(1<<i))!=0 && !change) {
                var slot=slots.get(IDS[i]);
                if(slot==null || slot.model==null) { error.accept(LABEL[i]+" 模型未就绪，请选择其他文件"); return; }
            }
        }
        Runnable finish=()->{
            if(mc.level!=world || mc.player==null) { error.accept("世界已切换，请重新选择"); return; }
            request=null;
            if(enabled) play(mc,mask==1?"unreal":mask==2?"unity":"both",pos);
            else clearPlayback();
            done.run();
        };
        if(!change) { finish.run(); return; }
        reload(mc,next,"",null,false,error,finish);
    }
    static String replace(Minecraft mc,int side,Path path,java.util.function.Consumer<String> notice) {
        if(reloading) return "正在重载，请稍候";
        if(path!=null && (path.getFileName()==null || !path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".glb") || !Files.isRegularFile(path)))
            return "请拖入一个 .glb 文件";
        var next=temporary.clone(); next[side]=path;
        return reload(mc,next,"",notice);
    }
    static void replacePair(Minecraft mc,PrismResourceManager.Composite pack,boolean archive,java.util.function.Consumer<String> notice) {
        var pair=pack.pair();
        String status=reload(mc,new Path[]{pair.unreal(),pair.unity()},pack.name(),pack,archive,notice);
        notice.accept(status);
    }
    static String loadSelection(Minecraft mc,BatchShelf[] shelves,int side,boolean both,java.util.function.Consumer<String> notice) {
        if(reloading) return "正在重载，请稍候";
        var next=temporary.clone();
        for(int i=0;i<2;i++) if(both || side==i) {
            var entry=shelves[i].selected();
            if(entry==null || !entry.usable()) return LABEL[i]+" 请先选一个可用模型";
            try {
                if(!BatchShelf.valid(entry.path(),entry.bytes())) return LABEL[i]+" 文件已改变，请重新拖入清单";
            } catch(IOException ex) { return LABEL[i]+" 无法读取文件"; }
            next[i]=entry.path();
        }
        return reload(mc,next,"",notice);
    }
    // 先在后台构造两侧模型。只有都成功且期间没有外部重载，才在同一帧交给渲染器。
    private static String reload(Minecraft mc,Path[] next,String name,java.util.function.Consumer<String> notice) {
        return reload(mc,next,name,null,false,notice);
    }
    private static String reload(Minecraft mc,Path[] next,String name,PrismResourceManager.Composite pack,boolean archive,java.util.function.Consumer<String> notice) {
        return reload(mc,next,name,pack,archive,notice,null);
    }
    private static String reload(Minecraft mc,Path[] next,String name,PrismResourceManager.Composite pack,boolean archive,java.util.function.Consumer<String> notice,Runnable onSuccess) {
        var imported=pack==null?null:pack.cues();
        if(reloading) return "正在重载，请稍候";
        PrismResourceManager.cancelPending();
        var previous=slots;
        var retained=new HashMap<>(portable);
        for(int i=0;i<2;i++) if(!Objects.equals(next[i],temporary[i])) retained.remove(i);
        var states=pack==null?Map.copyOf(retained):pack.states();
        var manager=mc.getResourceManager();
        progress=new ImportProgress(0,"准备加载");
        reloading=true;
        Thread.startVirtualThread(()->{
            try {
                var fresh=load(manager,next,states,(percent,stage)->progress=new ImportProgress(percent,stage));
                progress=new ImportProgress(97,"检查动作和挂点");
                String validation=failure(fresh,next);
                if(validation.isEmpty() && imported!=null) for(int i=0;i<2;i++) {
                    var slot=fresh.get(IDS[i]);
                    try { imported.validate(i,slot.model.skin().clips().keySet(),slot.asset.bones()); }
                    catch(IllegalArgumentException error) { validation=LABEL[i]+" "+error.getMessage(); break; }
                }
                if(archive && validation.isEmpty()) {
                    var stored=PrismArchive.publish(pack);
                    next[0]=stored.unreal(); next[1]=stored.unity();
                }
                String checked=validation;
                mc.execute(()->{
                    reloading=false;
                    String problem=previous!=slots?"资源已刷新，请重试":checked;
                    if(!problem.isEmpty()) {
                        if(archive) Thread.startVirtualThread(()->PrismArchive.discard(next[0].getParent()));
                        String text=problem+" · 未切换模型";
                        if(notice!=null) notice.accept(text);
                        PreviewControls.warn(text);
                        return;
                    }
                    var merged=mergeSkins(SkeletalMeshes.currentSkins(),fresh);
                    if(pack!=null) packed=pack.particles();
                    else {
                        var keep=new HashMap<>(packed);
                        for(int i=0;i<2;i++) if(!Objects.equals(next[i],temporary[i])) keep.remove(i);
                        packed=Map.copyOf(keep);
                    }
                    portable=states; temporary=next; activePack=name;
                    install(fresh,imported);
                    SkeletalMeshes.replacePreview(merged);
                    if(onSuccess!=null) onSuccess.run();
                    else notice.accept(archive?"已导入并加载："+name+" · 可并排预览":name.isEmpty()?"模型已更新 · 可开启预览":"已加载："+name+" · 可并排预览");
                });
            } catch(IOException | RuntimeException error) {
                if(archive) PrismArchive.discard(next[0].getParent());
                LoggerFactory.getLogger("PrismMesh").warn("模型切换失败",error);
                mc.execute(()->{
                    reloading=false;
                    if(notice!=null) notice.accept("模型读取失败，未切换模型");
                    PreviewControls.warn("模型读取失败，未切换模型");
                });
            }
        });
        return "正在加载模型，请稍候…";
    }
    private static String failure(Map<Identifier,Slot> fresh,Path[] paths) {
        for(int i=0;i<2;i++) {
            var slot=fresh.get(IDS[i]);
            var before=slots.get(IDS[i]);
            if((paths[i]!=null || before!=null && before.model!=null) && (slot==null || slot.model==null))
                return LABEL[i]+" "+(slot==null?"模型缺失":slot.source);
        }
        return "";
    }
    private static float requestedMix;
    private static volatile int forcedTier=-1;
    private static final int[] priorTier={-1,-1};
    static int tier(double distance,int previous) {
        if(distance>=(previous==2?42:48)) return 2;
        return distance>=(previous>=1?16:19)?1:0;
    }
    static int clothRows(Identifier key,SkinAsset data) {
        var slot=slots.get(key);
        return slot!=null && slot.model!=null && slot.model.skin()==data && slot.asset!=null?slot.asset.clothRows():0;
    }
    static GlbAsset.Geometry geometry(Identifier key,SkinAsset data) {
        var slot=slots.get(key);
        return slot!=null && slot.model!=null && slot.model.skin()==data?slot.model.geometry():null;
    }
    private static volatile Map<Identifier,Slot> slots=Map.of();
    private static volatile Playback playback;
    private static String request;
    private static Object level;
    private static final Map<Identifier,Surface> surfaces=new HashMap<>();
    private static final RenderPipeline PLAIN=pipeline(false), LIT=pipeline(true);
    private static final RenderPipeline CAPTURE=RenderPipeline.builder().withLocation(id("pipeline/glb_capture"))
        .withVertexShader(Identifier.fromNamespaceAndPath("minecraft","core/screenquad")).withFragmentShader(id("glb_capture"))
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
        .withBindGroupLayout(BindGroupLayout.builder().withUniform("Projection",UniformType.UNIFORM_BUFFER)
            .withUniform("PrismFrame",UniformType.UNIFORM_BUFFER).withUniform("Canvas",UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("WorldDepth",UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("ReflectionCamera",UniformType.UNIFORM_BUFFER).withUniform("LastScene",UniformType.COMBINED_IMAGE_SAMPLER).build())
        .withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL)).build();
    private static com.mojang.blaze3d.pipeline.TextureTarget snapshot,history;
    private static boolean captureFailed,glassFailed;
    private static com.mojang.blaze3d.pipeline.TextureTarget glassScene;
    static void releaseGlass() {
        if(glassScene!=null) { glassScene.destroyBuffers(); glassScene=null; }
    }
    // 单独冻结已画完实体部件的背景，不污染屏幕反射的历史帧。
    static GpuTextureView captureGlass(PrismGraph.Frame frame) {
        if(glassFailed) return null;
        try {
            int w=frame.width(),h=frame.height();
            if(glassScene!=null && (glassScene.width!=w || glassScene.height!=h)) releaseGlass();
            if(glassScene==null) glassScene=new com.mojang.blaze3d.pipeline.TextureTarget("Prism glass",w,h,GpuFormat.RGBA16_FLOAT,null);
            reprojection.clear().putFloat(64,0);
            var camera=frame.encoder().transientMemory().uploadGpu(reprojection,256,GpuBuffer.USAGE_UNIFORM);
            var canvas=frame.image(PrismGraph.Image.HDR);
            var nearest=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            try(var pass=frame.encoder().createRenderPass(()->"Prism glass background",glassScene.getColorTextureView(),Optional.empty())) {
                pass.setPipeline(RenderSystem.getCompiledPipeline(CAPTURE));
                pass.setUniform("Projection",frame.projection()); pass.setUniform("PrismFrame",frame.uniforms());
                pass.setUniform("Canvas",canvas,nearest); pass.setUniform("WorldDepth",frame.image(PrismGraph.Image.DEPTH),nearest);
                pass.setUniform("ReflectionCamera",camera); pass.setUniform("LastScene",canvas,nearest);
                pass.draw(3,1,0,0);
            }
            return glassScene.getColorTextureView();
        } catch(RuntimeException ex) {
            glassFailed=true; releaseGlass();
            LoggerFactory.getLogger("PrismMesh").warn("玻璃背景不可用",ex);
            PreviewControls.warn("玻璃采集失败，暂用实体材质，重载资源后重试"); return null;
        }
    }
    static volatile boolean temporal=true;
    private record Eye(Object world,Object camera,Object perspective,Vec3 pos,Matrix4f view,Matrix4f projection,long time,int mode,int width,int height) {}
    private static Eye last, pendingEye;
    private static final ByteBuffer reprojection=ByteBuffer.allocateDirect(80).order(ByteOrder.nativeOrder());
    private static Eye eye(PrismGraph.Frame frame) {
        var mc=Minecraft.getInstance(); var c=frame.level().cameraRenderState;
        return new Eye(mc.level,mc.getCameraEntity(),mc.options.getCameraType(),c.pos,new Matrix4f(c.viewRotationMatrix),
            TemporalView.modelProjection(frame),System.nanoTime(),temporal?denoise:0,frame.width(),frame.height());
    }
    private static float weight(Eye now) {
        if(last==null || history==null || now.mode==0 || now.mode!=last.mode || last.world!=now.world || now.camera!=last.camera ||
            last.perspective!=now.perspective || now.time-last.time>250_000_000L || now.width!=last.width || now.height!=last.height ||
            now.pos.distanceToSqr(last.pos)>4 || !now.projection.equals(last.projection,0.025f)) return 0;
        var rotation=new Matrix4f(last.view).mul(new Matrix4f(now.view).transpose());
        if(rotation.m22()<0.92f) return 0;
        return now.mode==2?0.84f:0.68f;
    }
    static void discardCapture() {
        var current=snapshot; var previous=history;
        snapshot=history=null; last=pendingEye=null;
        try { if(current!=null) current.destroyBuffers(); }
        finally { if(previous!=null) previous.destroyBuffers(); }
    }
    // 与主画面的提交点一致；本帧采样仍用 snapshot，下一帧才能读它作为历史。
    static void commitCapture() {
        if(pendingEye==null) return;
        var spare=history; history=snapshot; snapshot=spare;
        last=pendingEye; pendingEye=null;
    }
    // 在骨骼通道开始前冻结画面，绝不采样正在写入的深度或颜色附件。
    static GpuTextureView capture(PrismGraph.Frame frame,boolean needed) {
        if(!needed || captureFailed) { discardCapture(); return null; }
        try {
            int w=(frame.width()+1)/2,h=(frame.height()+1)/2;
            var now=eye(frame);
            if(snapshot!=null && (snapshot.width!=w || snapshot.height!=h) || history!=null && (history.width!=w || history.height!=h || now.mode==0)) discardCapture();
            float blend=weight(now);
            var prev=new Matrix4f();
            if(blend>0) {
                var d=now.pos.subtract(last.pos);
                prev.set(last.projection).mul(last.view).translate((float)d.x,(float)d.y,(float)d.z);
            }
            prev.get(0,reprojection.clear()); reprojection.putFloat(64,blend);
            var camera=frame.encoder().transientMemory().uploadGpu(reprojection,256,GpuBuffer.USAGE_UNIFORM);
            if(snapshot==null) snapshot=new com.mojang.blaze3d.pipeline.TextureTarget("Prism reflection",w,h,GpuFormat.RGBA16_FLOAT,null);
            var canvas=frame.image(PrismGraph.Image.HDR);
            var depth=frame.image(PrismGraph.Image.DEPTH);
            var pipe=RenderSystem.getCompiledPipeline(CAPTURE);
            var nearest=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            try(var pass=frame.encoder().createRenderPass(()->"Prism reflection",snapshot.getColorTextureView(),Optional.empty())) {
                pass.setPipeline(pipe);
                pass.setUniform("Projection",frame.projection()); pass.setUniform("PrismFrame",frame.uniforms());
                pass.setUniform("Canvas",canvas,nearest); pass.setUniform("WorldDepth",depth,nearest);
                pass.setUniform("ReflectionCamera",camera);
                pass.setUniform("LastScene",blend>0?history.getColorTextureView():canvas,nearest);
                pass.draw(3,1,0,0);
            }
            var result=snapshot.getColorTextureView();
            pendingEye=now.mode!=0?now:null;
            return result;
        } catch(RuntimeException ex) {
            captureFailed=true; discardCapture();
            LoggerFactory.getLogger("PrismMesh").warn("屏幕反射不可用，改用方块反射",ex);
            PreviewControls.warn("屏幕采集失败，已改用方块反射"); return null;
        }
    }
    private static RenderPipeline pipeline(boolean lit) {
        var b=RenderPipeline.builder().withLocation(id(lit?"pipeline/glb_lit":"pipeline/glb"))
            .withVertexShader(id("animated_mesh")).withFragmentShader(id("glb_surface"))
            .withShaderDefine("SKINNED").withShaderDefine("SKIN_ACTOR").withShaderDefine("GLB_LEVELS")
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
            .withVertexBinding(0,SkeletalMeshes.FORMAT).withVertexBinding(1,SkeletalMeshes.INSTANCE)
            .withBindGroupLayout(BindGroupLayout.builder().withUniform("Projection",UniformType.UNIFORM_BUFFER)
                .withUniform("PrismFrame",UniformType.UNIFORM_BUFFER).withUniform("Poses",UniformType.COMBINED_IMAGE_SAMPLER)
                .withUniform("LocalScene",UniformType.UNIFORM_BUFFER).withUniform("ScreenScene",UniformType.COMBINED_IMAGE_SAMPLER)
                .withUniform("SunMap",UniformType.COMBINED_IMAGE_SAMPLER)
                .withUniform("PreviewLook",UniformType.UNIFORM_BUFFER).withUniform("GrainMap",UniformType.COMBINED_IMAGE_SAMPLER)
                .withUniform("Surface",UniformType.UNIFORM_BUFFER).withUniform("BaseMap",UniformType.COMBINED_IMAGE_SAMPLER)
                .withUniform("MetalMap",UniformType.COMBINED_IMAGE_SAMPLER).withUniform("GlowMap",UniformType.COMBINED_IMAGE_SAMPLER)
                .withUniform("NormalMap",UniformType.COMBINED_IMAGE_SAMPLER).withUniform("OcclusionMap",UniformType.COMBINED_IMAGE_SAMPLER)
                .withUniform("CoatMap",UniformType.COMBINED_IMAGE_SAMPLER).withUniform("CoatRoughMap",UniformType.COMBINED_IMAGE_SAMPLER)
                .withUniform("CoatNormalMap",UniformType.COMBINED_IMAGE_SAMPLER)
                .withUniform("SpecularMap",UniformType.COMBINED_IMAGE_SAMPLER).withUniform("SpecularColorMap",UniformType.COMBINED_IMAGE_SAMPLER)
                .withUniform("SheenMap",UniformType.COMBINED_IMAGE_SAMPLER).withUniform("SheenRoughMap",UniformType.COMBINED_IMAGE_SAMPLER).build())
            .withDepthStencilState(DepthStencilState.DEFAULT)
            .withColorTargetState(0,new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL));
        if(lit) b.withShaderDefine("MESH_RECEIVER").withColorTargetState(1,MeshRenderer.receiverState(false));
        return b.build();
    }
    static void register(RegisterRenderPipelinesEvent event) {
        ModelShadow.register(event);
        event.registerOptionalPipeline(PLAIN); event.registerOptionalPipeline(LIT); event.registerOptionalPipeline(CAPTURE);
    }
    static void commands(RegisterClientCommandsEvent event) {
        var branch=Commands.literal("model").executes(ctx->ask("both"));
        for(String key:new String[]{"both","unreal","unity","next","stop","pause","resume"}) branch.then(Commands.literal(key).executes(ctx->ask(key)));
        var material=Commands.literal("view");
        for(var mode:View.values()) material.then(Commands.literal(mode.name().toLowerCase(Locale.ROOT)).executes(ctx->ask("view_"+mode.name())));
        branch.then(material);
        var recipe=Commands.literal("look");
        for(String key:List.of("demo","nodes","stage2","glass","regions","off","example","template","check","load")) recipe.then(Commands.literal(key).executes(ctx->ask("look_"+key)));
        branch.then(recipe);
        var light=Commands.literal("environment");
        for(String key:new String[]{"sky","studio","off","scene","screen"}) light.then(Commands.literal(key).executes(ctx->ask("light_"+key)));
        branch.then(light);
        var filter=Commands.literal("denoise");
        for(String mode:List.of("off","normal","strong")) filter.then(Commands.literal(mode).executes(ctx->ask("filter_"+mode)));
        branch.then(filter);
        branch.then(Commands.literal("bounces").then(Commands.argument("count",IntegerArgumentType.integer(1,3))
            .executes(ctx->ask("bounces_"+IntegerArgumentType.getInteger(ctx,"count")))));
        for(String feature:List.of("temporal","selfshadow","contact")) branch.then(Commands.literal(feature)
            .then(Commands.literal("on").executes(ctx->ask(feature+"_on")))
            .then(Commands.literal("off").executes(ctx->ask(feature+"_off"))));
        branch.then(Commands.literal("shadow").then(Commands.literal("on").executes(ctx->ask("shadow_on")))
            .then(Commands.literal("off").executes(ctx->ask("shadow_off"))));
        branch.then(Commands.literal("seek").then(Commands.argument("percent",IntegerArgumentType.integer(0,100))
            .executes(ctx->ask("seek_"+IntegerArgumentType.getInteger(ctx,"percent")))));
        var sync=Commands.literal("sync").executes(ctx->ask("sync_unreal"));
        for(String key:new String[]{"unreal","unity","off"}) sync.then(Commands.literal(key).executes(ctx->ask("sync_"+key)));
        branch.then(sync);
        var lod=Commands.literal("lod");
        for(String key:new String[]{"auto","near","mid","far"}) lod.then(Commands.literal(key).executes(ctx->ask("lod_"+key)));
        branch.then(lod);
        branch.then(Commands.literal("retarget").then(Commands.literal("unreal").executes(ctx->ask("fromUE")))
            .then(Commands.literal("unity").executes(ctx->ask("fromUnity"))));
        branch.then(Commands.literal("blend").then(Commands.argument("percent",IntegerArgumentType.integer(0,100)).executes(ctx->{
            requestedMix=IntegerArgumentType.getInteger(ctx,"percent")/100f; return ask("blend");
        })));
        event.getDispatcher().register(Commands.literal(PrismWeave.MOD_ID).then(branch));
    }
    static void cycleView() { view=View.values()[(view.ordinal()+1)%View.values().length]; }
    static int ask(String key) { request=key; return 1; }
    static void tick(Minecraft mc) {
        if(mc.level!=level) { clearPlayback(); level=mc.level; request=null; }
        var p=playback;
        MoonBlocks.update(mc.level,MotionFx.moonShadows() && p!=null && mc.player!=null && mc.player.position().distanceToSqr(p.center)<48*48?p.center:null);
        BlockScene.update(mc.level,environment>=3 && p!=null && mc.player!=null && mc.player.position().distanceToSqr(p.center)<96*96?p.center:null);
        if(p!=null && mc.player!=null && director.running() && !p.clock.paused()) {
            double now=p.clock.at(seconds(mc));
            var velocity=mc.player.getDeltaMovement();
            var motion=director.update(now,mc.player.onGround(),velocity.x*velocity.x+velocity.z*velocity.z);
            if(motion!=null) transition(p,motion,now);
        }
        if(request==null || mc.player==null || mc.gui.screen()!=null) return;
        String action=request; request=null;
        if(action.startsWith("look_")) { PreviewControls.warn(changeLook(action)); return; }
        if(action.startsWith("lod_")) {
            forcedTier=switch(action) { case "lod_near" -> 0; case "lod_mid" -> 1; case "lod_far" -> 2; default -> -1; };
            PreviewControls.warn("模型分级："+List.of("自动","近景","中景","远景").get(forcedTier+1)); return;
        }
        if(action.equals("stop")) { clearPlayback(); PreviewControls.warn("跨引擎模型预览已停止"); return; }
        if(action.startsWith("bounces_")) {
            bounces=Integer.parseInt(action.substring(8));
            PreviewControls.warn("场景和屏幕模式 · 最多反射 "+bounces+" 次"); return;
        }
        if(action.startsWith("contact_")) {
            contact=action.endsWith("_on");
            PreviewControls.warn("接触阴影："+(contact?"开启（地面需动态投影）":"关闭")); return;
        }
        if(action.startsWith("filter_")) {
            denoise=action.equals("filter_off")?0:action.equals("filter_strong")?2:1;
            PreviewControls.warn("屏幕反射降噪："+FILTERS.get(denoise)); return;
        }
        if(action.startsWith("temporal_")) {
            temporal=action.endsWith("_on");
            PreviewControls.warn("时域反射降噪："+(temporal?"开启（需屏幕模式和标准或加强降噪）":"关闭")); return;
        }
        if(action.startsWith("selfshadow_")) {
            ModelShadow.self=action.endsWith("_on");
            PreviewControls.warn("模型自阴影："+(ModelShadow.self?"开启（需动态投影）":"关闭")); return;
        }
        if(action.startsWith("shadow_")) {
            ModelShadow.enabled=action.equals("shadow_on");
            PreviewControls.warn("场景与屏幕模式动态投影："+(ModelShadow.enabled?"开启":"关闭")); return;
        }
        if(action.startsWith("light_")) {
            environment=action.equals("light_studio")?1:action.equals("light_off")?2:action.equals("light_scene")?3:action.equals("light_screen")?4:0;
            PreviewControls.warn("环境反射："+environmentName()); return;
        }
        if(action.startsWith("view_")) {
            view=View.valueOf(action.substring(5)); PreviewControls.warn("材质视图："+view.label); return;
        }
        play(mc,action,null);
    }
    private static void play(Minecraft mc,String action,Vec3 placement) {
        var old=playback; boolean next=action.equals("next"),blend=action.equals("blend");
        double gameTime=mc.level.getGameTime()/20d;
        if(action.equals("pause") || action.equals("resume") || action.startsWith("seek_")) {
            if(old==null) { PreviewControls.warn("请先输入 /prismweave model"); return; }
            boolean seek=action.startsWith("seek_"),freeze=!action.equals("resume");
            transport(mc,freeze,seek?Integer.parseInt(action.substring(5))*.01:null);
            PreviewControls.warn(seek?"已停在动作的 "+action.substring(5)+"%":freeze?"模型动作已暂停":"模型动作已继续");
            return;
        }
        if((next || blend) && old==null) { PreviewControls.warn("请先输入 /prismweave model"); return; }
        boolean sync=action.startsWith("sync_"),off=action.equals("sync_off");
        if(off && (old==null || old.mask!=3)) { PreviewControls.warn("请先开启双模型预览"); return; }
        int driver=switch(action) {
            case "fromUE","sync_unreal" -> 0;
            case "fromUnity","sync_unity" -> 1;
            case "next","blend" -> old.current.leader();
            default -> -1;
        };
        boolean borrow=next || blend?old.current.borrow():driver>=0 && !sync;
        boolean stay=next || blend || (driver>=0 || off) && old!=null && old.mask==3;
        Vec3 pos=stay?old.center:placement!=null?placement:PreviewControls.target(mc,5);
        if(pos==null) { PreviewControls.warn(PreviewControls.BLOCKED); return; }
        int mask=stay?old.mask:action.equals("unreal")?1:action.equals("unity")?2:3;
        var clock=stay?old.clock:ModelMotion.Clock.LIVE;
        double now=clock.at(gameTime);
        var libraries=new ModelMotion.Library[2];
        for(int i=0;i<2;i++) {
            var slot=slots.get(IDS[i]);
            if(slot!=null) libraries[i]=slot.library();
            if(driver>=0 && libraries[i]==null) { PreviewControls.warn("同步或重定向需要两侧模型都加载成功"); return; }
        }
        var motion=blend?old.current:ModelMotion.select(libraries,stay?old.current:null,driver,borrow,next,now);
        var other=blend && requestedMix>0?ModelMotion.select(libraries,motion,driver,borrow,true,now):null;
        if(motion==null || blend && requestedMix>0 && other==null) {
            PreviewControls.warn("动作无法重定向：已匹配 "+slots.get(IDS[1-driver]).matched+" 根骨骼，请检查骨名、动作通道或帧数上限"); return;
        }
        var info=new StringJoiner("  ·  "); boolean valid=false;
        for(int i=0;i<2;i++) if((mask&(1<<i))!=0) {
            var slot=slots.get(IDS[i]); String prefix=(mask==3?(i==0?"左 ":"右 "):"")+LABEL[i]+" ";
            if(slot==null || slot.model==null) info.add(prefix+(slot==null?"资源未就绪":slot.source));
            else {
                valid=true;
                String label=driver==i?"带拍":borrow?"借用 "+LABEL[driver]+"（"+slot.matched+" 根）":driver>=0?"跟拍":slot.source;
                info.add(prefix+label+" / "+motion.track(i).name()+(other!=null?" + "+other.track(i).name()+" "+Math.round(requestedMix*100)+"%":""));
            }
        }
        ModelMotion previous=blend?other:stay && !clock.paused()?old.current:null;
        if(director.running() && blend) motion=motion.resumeAt(now,now);
        director.reset(mask);
        if(!stay) MotionFx.reset();
        if(!stay && available()) muted=false;
        playback=valid?new Playback(pos,stay?old.yaw:(float)Math.toRadians(180-mc.player.getYRot()),mask,motion,previous,blend?requestedMix:-1,clock):null;
        PreviewControls.warn(info.toString());
    }
    private static volatile ActionCues cues=ActionCues.EMPTY;
    static ActionCues cues() { return cues; }
    private static Map<Integer,ParticleTake> packed=Map.of();
    static Map<Integer,ParticleTake> particleSnapshot() {
        var takes=new HashMap<>(ParticlePresets.current().linked());
        takes.putAll(packed);
        return Map.copyOf(takes);
    }
    private static ParticleTake particle(int side) {
        return packed.getOrDefault(side,ParticlePresets.current().linked().get(side));
    }
    static String fillCues() {
        if(reloading) return "正在重载，请稍候";
        if(playback==null) return "请先开启模型预览";
        if(!available()) return "掉帧保护中，请稍后再开启";
        var result=cues; int count=0;
        for(int i=0;i<2;i++) if(activeClip(i)!=null) {
            var slot=slots.get(IDS[i]);
            var names=slot.model.skin().clips().keySet();
            int missing=names.size()-result.side(i).size();
            if(missing<=0) continue;
            if(particle(i)==null) return LABEL[i]+" 缺少可用粒子，未更改挂点";
            result=result.fill(i,names,slot.asset.bones(),slot.asset::boneName);
            count+=missing;
        }
        if(count==0) return "当前预览的动作均已配置，未覆盖原设置";
        cues=result; muted=false;
        return "已补齐 "+count+" 段（含借用动作），可逐段调整";
    }
    static String syncLabel(int side,ModelMotion.Cursor cursor) {
        var cue=cues.get(side,cursor.name());
        if(!cue.particles()) return viewName();
        if(muted || !available()) return "粒子已停用";
        if(particle(side)==null) return "粒子缺失";
        var link=linked(side);
        if(link==null) return cue.activePoints(cue.window().progress(cursor.phase()))==0?"无生效挂点":"未提交粒子";
        return (link.clip.equals(cursor.name())?"粒子":"混合粒子")+Math.round(link.sample.progress()*100)+"% · "+
            (link.offsets.size()>1?link.cue.activePoints(link.sample.progress())+" 挂点":anchorName(side,link.cue.bone()));
    }
    private static String anchorName(int side,int bone) {
        return bone<0?"中心":slots.get(IDS[side]).asset.boneName(bone);
    }
    private static String activeClip(int side) {
        var p=playback;
        return p==null || (p.mask&(1<<side))==0 || p.current.track(side)==null?null:p.current.track(side).name();
    }
    private static final int[] selectedPoint=new int[2];
    private static int pointIndex(int side,ActionCues.Cue cue) {
        return Math.min(selectedPoint[side],cue.anchors().size()-1);
    }
    static String cueLabel(int side,String command) {
        String name=activeClip(side);
        if(command.equals("cueSide")) return LABEL[side]+" · "+(name==null?"未预览":name);
        if(name==null) return "先预览此侧";
        var cue=cues.get(side,name);
        int index=pointIndex(side,cue);
        var fx=cue.effects().get(index);
        String prefix="点 "+(index+1)+" · ";
        return switch(command) {
            case "cueFinish" -> cue.finish().label;
            case "cueParticles" -> {
                var take=particle(side);
                yield !cue.particles()?"关闭":take==null?"素材异常":muted?"已停用":packed.containsKey(side)?"开启 · 包内":take.local()?"开启 · 本地":"开启 · 示例";
            }
            case "pointSelect" -> (index+1)+" / "+cue.anchors().size()+" · "+anchorName(side,cue.anchors().get(index));
            case "cueBone" -> prefix+anchorName(side,cue.anchors().get(index));
            case "pointOn" -> prefix+(fx.on()?cue.particles()?"开启":"总开关已关":"关闭");
            case "pointEffect" -> prefix+fx.effect().label;
            case "pointSize" -> prefix+fx.size().label;
            case "pointWindow" -> prefix+fx.window().label;
            case "cueAdd" -> cue.anchors().size()+" / "+ActionCues.MAX_ANCHORS;
            case "cueRemove" -> cue.anchors().size()==1?"保留首个":"移除 "+anchorName(side,cue.anchors().getLast());
            case "cueCheck" -> syncReport(side);
            case "cueWindow" -> cue.window().label;
            case "cueClear" -> "本侧已配 "+cues.side(side).size()+" 段";
            default -> "";
        };
    }
    static String changeCue(int side,String command) {
        if(reloading) return "正在重载，请稍候";
        String name=activeClip(side);
        if(name==null) return "请先开启 "+LABEL[side]+" 模型预览";
        var old=cues.get(side,name);
        int index=pointIndex(side,old);
        if(command.equals("pointSelect")) {
            selectedPoint[side]=(index+1)%old.anchors().size();
            return LABEL[side]+" · "+name+" · "+cueLabel(side,command);
        }
        if(command.equals("cueCheck")) {
            var names=new StringJoiner("、");
            for(int i=0;i<old.anchors().size();i++) {
                var fx=old.effects().get(i);
                names.add(anchorName(side,old.anchors().get(i))+"·"+(fx.on()?fx.effect().label:"关"));
            }
            return LABEL[side]+" · "+syncReport(side)+" · "+names;
        }
        ActionCues.Cue cue;
        try { cue=old.change(command,slots.get(IDS[side]).asset.bones(),index); }
        catch(IllegalArgumentException invalid) { return invalid.getMessage(); }
        if(command.equals("cueParticles") || command.equals("cueBone") || command.equals("cueAdd")) {
            if(muted && old.particles() && command.equals("cueParticles")) cue=old;
            if(cue.particles()) {
                if(!available()) return "掉帧保护中，请稍后再开启";
                if(particle(side)==null) return "请检查 "+(side==0?"unreal":"unity")+"_preview 粒子文件后按 F3+T";
                muted=false;
            }
        }
        selectedPoint[side]=command.equals("cueAdd")?cue.anchors().size()-1:pointIndex(side,cue);
        cues=cues.with(side,name,cue);
        return LABEL[side]+" · "+name+" · "+(command.equals("cueClear")?"已恢复原样":cueLabel(side,command));
    }
    record Linked(ParticleTake take,String clip,ActionCues.Cue cue,ActionCues.Sample sample,Vec3 center,float yaw,
                  List<org.joml.Vector3f> offsets,double posePhase) {
        double driftMillis(double seconds) {
            return Math.abs(seconds-cue.window().progress(posePhase)*take.clip().duration())*1000;
        }
    }
    private static final Linked[] links=new Linked[2];
    private record Submission(int anchors,int count,double drift) {}
    private static final Submission[] submissions=new Submission[2];
    static void submitted(int side,Linked link,int mask,int count,double drift) {
        if(link==links[side]) submissions[side]=new Submission(Integer.bitCount(mask),count,drift);
    }
    private static String syncReport(int side) {
        var link=linked(side); var drawn=submissions[side];
        if(muted || !available()) return "粒子已停用";
        if(link==null) return "本帧无联动";
        if(drawn==null) return "未提交绘制";
        if(drawn.count==0) return "空帧或被裁剪";
        return drawn.anchors+"/"+link.cue.activePoints(link.sample.progress())+" 点 · "+drawn.count+" 颗 · Δ"+Math.round(drawn.drift*10)/10.0+" ms";
    }
    private static volatile boolean muted;
    static void beginFrame() { Arrays.fill(links,null); Arrays.fill(submissions,null); }
    static Linked linked(int side) { return muted || playback==null?null:links[side]; }
    static boolean hasParticles() { return linked(0)!=null || linked(1)!=null; }
    static void muteParticles() { muted=true; beginFrame(); }
    // 快捷面板只控制临时静音，不写动作表；动作间隙和镜头外也允许随时关闭。
    private static boolean hasLinkedSetup() {
        var p=playback;
        if(p==null) return false;
        for(int i=0;i<2;i++) if((p.mask&(1<<i))!=0 && particle(i)!=null && cues.enabled(i)) return true;
        return false;
    }
    static EffectPanel.Status linkedStatus() {
        if(muted || !hasLinkedSetup()) return EffectPanel.Status.OFF;
        int anchors=0;
        for(int i=0;i<2;i++) {
            var link=linked(i);
            if(link!=null) anchors+=link.cue.activePoints(link.sample.progress());
        }
        return anchors>0?EffectPanel.Status.live(anchors+" 挂点"):EffectPanel.Status.waiting("待触发");
    }
    static String resumeParticles() {
        if(reloading) return "正在重载，请稍候";
        if(playback==null) return "请先在模型页开启模型预览";
        if(!available()) return "掉帧保护中，请稍后再开启";
        if(!hasLinkedSetup()) return "请先在模型页配置可用的联动粒子";
        muted=false;
        return "已恢复模型挂点特效";
    }
    private static boolean available() { return !ParticleResourceScheduler.guard.cooling(System.nanoTime()); }
    static void collect(SkeletalMeshes.Scene scene) {
        var current=playback; if(current==null) return;
        double now=current.clock.at((scene.level().gameTime+(double)scene.level().worldPartialTicks)/20);
        int channel=view.ordinal();
        double t=Math.max(0,now-current.current.start());
        float fade=(float)Math.min(1,t/(current.mix==-2?.12:.35));
        float mix=current.previous==null?0:current.mix>=0?current.mix:1-fade*fade*(3-2*fade);
        var rotation=new Quaternionf().rotationY(current.yaw);
        for(int i=0;i<2;i++) if((current.mask&(1<<i))!=0) {
            var slot=slots.get(IDS[i]); if(slot==null || slot.model==null) continue;
            var model=slot.model;
            var offset=new org.joml.Vector3f(model.center()).mul(-model.previewScale());
            if(current.mask==3) offset.x+=i==0?-1.22f:1.22f;
            rotation.transform(offset);
            var track=current.current.track(i);
            if(track==null) continue;
            double phase=current.current.phase(i,now);
            var main=new SkeletalMeshes.Animation(track.name(),phase*track.duration(),false);
            var secondary=main;
            double progress=phase;
            if(mix>0) {
                var previous=current.previous.track(i);
                progress=current.mix<0?current.previous.phase(i,now):phase;
                secondary=new SkeletalMeshes.Animation(previous.name(),progress*previous.duration(),false);
            }
            double distance=current.center.distanceTo(scene.level().cameraRenderState.pos);
            int quality=forcedTier;
            if(quality<0) quality=priorTier[i]=tier(distance,priorTier[i]);
            var primaryCue=cues.get(i,main.clip()); var secondaryCue=cues.get(i,secondary.clip());
            int styles=primaryCue.style(phase,1-mix) | (secondaryCue.style(progress,mix)<<7);
            var sample=ActionCues.sample(primaryCue,phase,secondaryCue,progress,mix);
            boolean second=sample!=null && sample.secondary();
            var cue=second?secondaryCue:primaryCue;
            var take=!muted && sample!=null && available()?particle(i):null;
            ByteBuffer pose=null;
            boolean fx=channel==0 && MotionFx.enabled(distance);
            boolean needsPose=mix>0 || slot.asset.modified(main.clip()) || look.hasBoneLamps() || take!=null && (cue.anchors().size()>1 || cue.bone()>=0);
            double sway=fx?MotionFx.sway(now):Double.NaN;
            var origin=current.center.add(offset.x,offset.y,offset.z);
            var dynamics=fx?MotionFx.dynamics(i,slot.asset,now,main.clip(),phase):null;
            if(dynamics!=null) {
                dynamics.detail=distance<=18 && model.geometry().level(quality)==0;
                var mc=Minecraft.getInstance(); var air=dynamics.air;
                float tick=scene.level().worldPartialTicks;
                air.yaw=current.yaw;
                if(mc.player!=null) {
                    var v=mc.player.getDeltaMovement();
                    air.speed=20*Math.hypot(v.x,v.z);
                    air.bodyYaw=-Math.toRadians(mc.player.yBodyRotO+tick*Math.IEEEremainder(mc.player.yBodyRot-mc.player.yBodyRotO,360));
                }
                var pivot=rotation.transform(new org.joml.Vector3f(model.center()).mul(model.previewScale()));
                var center=origin.add(pivot.x,pivot.y,pivot.z);
                var roof=net.minecraft.core.BlockPos.containing(center.add(0,.8,0));
                air.exposure=mc.level!=null && mc.level.canSeeSky(roof)?1+.85*mc.level.getRainLevel(tick):.16;
                air.wetTarget=mc.level!=null && mc.level.isRainingAt(roof)?Math.clamp(mc.level.getRainLevel(tick)*.72,0,1):0;
                var group=dynamics.contacts;
                if(group.sampledTick!=scene.level().gameTime) {
                    group.sampledTick=scene.level().gameTime;
                    group.clearWalls(current.yaw);
                    if(mc.level!=null && distance<=18 && model.previewScale()>0) {
                        double s=model.previewScale();
                        if(dynamics.detail && dynamics.fur!=null) {
                            var world=mc.level;
                            var point=new org.joml.Vector3f();
                            var cell=new net.minecraft.core.BlockPos.MutableBlockPos();
                            dynamics.fur.sampleWater((x,y,z)->{
                                rotation.transform(point.set(x,y,z).mul((float)s));
                                double height=origin.y+point.y;
                                cell.set(origin.x+point.x,height,origin.z+point.z);
                                if(!world.hasChunkAt(cell.getX(),cell.getZ())) return false;
                                var fluid=world.getFluidState(cell);
                                return fluid.is(net.minecraft.tags.FluidTags.WATER) && height-cell.getY()<fluid.getHeight(world,cell);
                            });
                        }
                        var bounds=new net.minecraft.world.phys.AABB(center.x-1.6,center.y-1.35,center.z-1.6,
                            center.x+1.6,center.y+1.35,center.z+1.6);
                        scan: for(var shape:mc.level.getBlockCollisions(null,bounds)) for(var box:shape.toAabbs()) {
                            if(!group.wall((box.minX-origin.x)/s,(box.minY-origin.y)/s,(box.minZ-origin.z)/s,
                                (box.maxX-origin.x)/s,(box.maxY-origin.y)/s,(box.maxZ-origin.z)/s)) break scan;
                        }
                    }
                }
            }
            if(needsPose || dynamics!=null || Double.isFinite(sway) && slot.asset.tailChain().length>=4) {
                try { pose=slot.asset.pose(model.skin(),main.clip(),main.seconds(),secondary.clip(),secondary.seconds(),mix,sway,dynamics); }
                catch(IllegalArgumentException badPose) {
                    if(fx) {
                        MotionFx.stop(); fx=false;
                        PreviewControls.warn("动作特效超出范围，已恢复原模型");
                        if(needsPose) try { pose=slot.asset.pose(model.skin(),main.clip(),main.seconds(),secondary.clip(),secondary.seconds(),mix); }
                        catch(IllegalArgumentException invalid) { clearPlayback(); PreviewControls.warn("请减小动作位移或重载模型"); return; }
                    } else { clearPlayback(); PreviewControls.warn("动作超出范围，请减小位移或重载模型"); return; }
                }
            }
            boolean visible=scene.submitTier(IDS[i],origin,rotation,model.previewScale(),main,secondary,mix,
                channel==0?quality:0,channel+16*environment+(styles<<7),pose);
            if(visible && fx && dynamics!=null && dynamics.offsets!=null) scene.cloth(IDS[i],dynamics.offsets);
            if(visible && fx) MotionFx.capture(i,IDS[i],model,slot.asset,now,main,phase,quality,origin,current.yaw,rotation,pose,distance);
            if(visible && take!=null) {
                var anchors=new ArrayList<org.joml.Vector3f>(cue.anchors().size());
                for(int bone:cue.anchors()) {
                    var anchor=bone<0?new org.joml.Vector3f(model.center()):slot.asset.posedBone(bone);
                    rotation.transform(anchor.mul(model.previewScale())).add(offset);
                    if(anchor.isFinite()) anchors.add(anchor);
                }
                var animation=second?secondary:main;
                double duration=model.skin().clips().get(animation.clip()).duration();
                if(anchors.size()==cue.anchors().size()) links[i]=new Linked(take,animation.clip(),cue,sample,current.center,current.yaw,
                    List.copyOf(anchors),Math.clamp(animation.seconds()/duration,0,1));
            }
        }
    }
    record ImportProgress(int percent,String stage) {}
    private static volatile ImportProgress progress=new ImportProgress(0,"检查文件");
    static ImportProgress progress() { return reloading?progress:null; }
    private static Map<Identifier,Slot> load(ResourceManager manager,Path[] paths,Map<Integer,PrismResourceManager.ModelState> states) {
        return load(manager,paths,states,GlbInput.SILENT);
    }
    private static synchronized Map<Identifier,Slot> load(ResourceManager manager,Path[] paths,Map<Integer,PrismResourceManager.ModelState> states,GlbInput.Progress report) {
        var loaded=new HashMap<Identifier,Slot>();
        var assets=new GlbAsset[2]; var configs=new JsonObject[2];
        for(int i=0;i<2;i++) {
            int side=i;
            GlbInput.Progress stage=(value,text)->report.update(46*side+value*46/100,LABEL[side]+" · "+text);
            String stem=i==0?"unreal":"unity";
            boolean dropped=paths[i]!=null;
            var key=IDS[i]; var path=dropped?paths[i]:FMLPaths.CONFIGDIR.get().resolve("prismweave/"+stem+".glb");
            boolean local=dropped || Files.exists(path);
            try(var input=local?Files.newInputStream(path):manager.open(key)) {
                var config=path.resolveSibling(stem+".json");
                var state=states.get(i);
                configs[i]=state==null?new JsonObject():JsonParser.parseString(state.config()).getAsJsonObject();
                if(state==null && !dropped && local && Files.exists(config)) try(var settings=Files.newInputStream(config)) {
                    var bytes=settings.readNBytes(65537);
                    if(bytes.length>65536) throw new IOException(stem+".json 超过 64 KiB");
                    configs[i]=JsonParser.parseString(new String(bytes,java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                }
                var asset=GlbAsset.prepare(input,GlbAsset.MaterialOptions.parse(configs[i],GlbAsset.MaterialOptions.DEFAULT),local?Files.size(path):-1,stage);
                var model=asset.build(stage);
                stage.update(94,"校验模型和关键帧");
                String identity=asset.identity();
                String label=dropped?"临时":local?"本地":"示例";
                if(state!=null) {
                    asset.edits.restore(state.poses(),identity,model.skin().clips(),asset.bones(),true);
                    label="组合包";
                } else try { asset.edits.load(editPath(i,identity),identity,model.skin().clips(),asset.bones()); }
                catch(IOException | RuntimeException e) {
                    label+="（关键帧未加载）";
                    LoggerFactory.getLogger("PrismMesh").warn("跳过无效关键帧 {}",key,e);
                }
                var savedConfig=new JsonObject();
                for(String field:List.of("prismPacking","prismFlipNormalY","bones")) if(configs[i].has(field)) savedConfig.add(field,configs[i].get(field));
                loaded.put(key,new Slot(model,label,List.copyOf(model.skin().clips().keySet()),Map.of(),0,asset,identity,savedConfig.toString()));
                assets[i]=asset;
            } catch(IOException | RuntimeException | OutOfMemoryError e) {
                String why=e instanceof OutOfMemoryError?"内存不足，请缩小模型或增加游戏内存":e.getMessage();
                if(why==null || why.length()>90) why="格式不正确，详见日志 PrismMesh";
                loaded.put(key,new Slot(null,"加载失败："+why,List.of(),Map.of(),0,null,"","{}"));
                LoggerFactory.getLogger("PrismMesh").warn("跳过 {} 模型",key,e);
            }
        }
        report.update(92,"匹配骨骼和动作");
        if(assets[0]!=null && assets[1]!=null) for(int i=0;i<2;i++) {
            var key=IDS[i]; var dst=loaded.get(key); var src=loaded.get(IDS[1-i]);
            try {
                var aliases=new HashMap<String,String>();
                if(configs[i].has("bones")) configs[i].getAsJsonObject("bones").entrySet().forEach(e->aliases.put(e.getKey(),e.getValue().getAsString()));
                var linked=assets[i].borrow(dst.model,assets[1-i],src.model,aliases);
                loaded.put(key,new Slot(linked.model(),dst.source,dst.local,linked.clips(),linked.matched(),dst.asset,dst.identity,dst.config));
            } catch(RuntimeException e) {
                LoggerFactory.getLogger("PrismMesh").warn("{} 重定向失败，保留原始动作",key,e);
            }
        }
        return Map.copyOf(loaded);
    }
    record Prepared(Map<Identifier,SkinAsset> skins,Map<Identifier,Slot> models,Path[] paths) {}
    static Prepared prepareReload(ResourceManager manager,Map<Identifier,SkinAsset> base) {
        var paths=temporary;
        return new Prepared(Map.copyOf(base),load(manager,paths,portable),paths);
    }
    private static Map<Identifier,SkinAsset> mergeSkins(Map<Identifier,SkinAsset> base,Map<Identifier,Slot> models) {
        var merged=new HashMap<>(base);
        for(var key:IDS) {
            var slot=models.get(key);
            if(slot==null || slot.model==null) merged.remove(key);
            else merged.put(key,slot.model.skin());
        }
        return Map.copyOf(merged);
    }
    static Map<Identifier,SkinAsset> applyReload(Prepared fresh) {
        // F3+T 可能比手动切换更早开始，过期的双槽结果不能覆盖刚选好的模型。
        if(fresh.paths==temporary) {
            String problem=failure(fresh.models,fresh.paths);
            if(problem.isEmpty()) install(fresh.models,null);
            else PreviewControls.warn(problem+" · 已保留原模型");
        }
        return mergeSkins(fresh.skins,slots);
    }
    private static void clearPlayback() {
        playback=null; director.stop(); view=View.PBR; MotionFx.reset();
        Arrays.fill(priorTier,-1);
    }
    private static void install(Map<Identifier,Slot> fresh,ActionCues imported) {
        // 单侧换模时保留不变一侧的原生动作，借用动作则要求双方均未更换。
        if(imported==null) {
            boolean[] same=new boolean[2];
            for(int i=0;i<2;i++) {
                var old=slots.get(IDS[i]); var next=fresh.get(IDS[i]);
                same[i]=old!=null && next!=null && next.model!=null && next.identity.equals(old.identity);
            }
            var kept=new HashMap<>(packed);
            for(int i=0;i<2;i++) if(!same[i]) kept.remove(i);
            packed=Map.copyOf(kept);
            imported=ActionCues.EMPTY;
            for(int i=0;i<2;i++) if(same[i]) {
                var next=fresh.get(IDS[i]);
                for(var entry:cues.side(i).entrySet()) {
                    String name=entry.getKey();
                    if(next.local.contains(name) || same[1-i] && next.borrowed.containsValue(name))
                        imported=imported.with(i,name,entry.getValue());
                }
            }
        }
        Arrays.fill(selectedPoint,0);
        clearPlayback(); director.reset(0); slots=fresh; cues=imported;
    }
    private record MapTexture(GpuTexture image,GpuTextureView view) implements AutoCloseable {
        public void close() { view.close(); image.close(); }
    }
    private record Material(GlbAsset.MaterialKey key,GpuBuffer values,GpuTextureView base,GpuTextureView metal,GpuTextureView glow,
                            GpuTextureView normal,GpuTextureView ao,GpuTextureView coat,GpuTextureView coatRough,
                            GpuTextureView coatNormal,GpuTextureView specular,GpuTextureView specularColor,GpuTextureView sheen,GpuTextureView sheenRough,GpuTextureView grain,int first,int count,int lod) {}
    static final class Surface implements AutoCloseable {
        final Map<GlbAsset.Image,MapTexture> maps=new IdentityHashMap<>();
        final List<Material> ranges=new ArrayList<>();
        private GpuTextureView upload(PrismGraph.Frame frame,GlbAsset.Image src) {
            return maps.computeIfAbsent(src,key->{
                int w=key==null?1:key.width(),h=key==null?1:key.height();
                var device=RenderSystem.getDevice();
                var image=device.createTexture("Prism GLB",GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,GpuFormat.RGBA8_UNORM,w,h,1,1);
                try {
                    var data=key==null?ByteBuffer.allocateDirect(4).putInt(-1).flip():key.pixels().duplicate();
                    frame.encoder().writeToTexture(image,data.order(ByteOrder.nativeOrder()),0,0,0,0,w,h);
                    return new MapTexture(image,device.createTextureView(image));
                } catch(RuntimeException error) { image.close(); throw error; }
            }).view;
        }
        Surface(PrismGraph.Frame frame,GlbAsset.Model model) {
            try {
                for(var part:model.parts()) {
                    var base=upload(frame,part.base()); var metal=upload(frame,part.metal()); var glow=upload(frame,part.glow());
                    var normal=upload(frame,part.normal()); var ao=upload(frame,part.ao());
                    var coat=upload(frame,part.coat()); var rough=upload(frame,part.coatRough()); var clearNormal=upload(frame,part.coatNormal());
                    var specular=upload(frame,part.specular()); var specularColor=upload(frame,part.specularColor());
                    var buffer=RenderSystem.getDevice().createBuffer(()->"Prism GLB material",GpuBuffer.USAGE_UNIFORM,part.parameters().duplicate().order(ByteOrder.nativeOrder()));
                    try {
                        ranges.add(new Material(part.key(),buffer,base,metal,glow,normal,ao,coat,rough,clearNormal,specular,specularColor,
                            upload(frame,part.sheen()),upload(frame,part.sheenRough()),upload(frame,part.grain()),part.first(),part.count(),part.lod()));
                    } catch(RuntimeException e) { buffer.close(); throw e; }
                }
            } catch(RuntimeException error) { close(); throw error; }
        }
        public void close() { maps.values().forEach(MapTexture::close); ranges.forEach(r->r.values.close()); }
    }
    static float radius(Identifier key,SkinAsset data,float a,float b) {
        var slot=slots.get(key);
        if(slot==null || slot.model==null || slot.model.skin()!=data) return -1;
        return Math.max(slot.model.radius(a),slot.model.radius(b));
    }
    // 用包内材质对象定位纹理，不向全局资源表注册同名贴图。随模型表面一起释放。
    static GpuTextureView packedMap(PrismGraph.Frame frame,UeMaterial material) {
        for(int i=0;i<2;i++) {
            var take=packed.get(i);
            if(take==null || take.material()!=material || take.spriteMap()==null) continue;
            prepare(frame,IDS[i]);
            return surfaces.get(IDS[i]).upload(frame,take.spriteMap().image());
        }
        return null;
    }
    static void prepare(PrismGraph.Frame frame,Identifier key) {
        var slot=slots.get(key);
        if(slot!=null && slot.model!=null) surfaces.computeIfAbsent(key,k->new Surface(frame,slot.model));
    }
    static void release() { ModelShadow.release(); discardCapture(); releaseGlass(); glassFailed=captureFailed=false; surfaces.values().forEach(Surface::close); surfaces.clear(); }
    static void cast(Identifier id,com.mojang.renderpearl.api.commands.RenderPass pass,int count,int lod,Looks looks) {
        var surface=surfaces.get(id); if(surface==null) return;
        var sampler=RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR);
        for(var part:surface.ranges) if(part.lod==lod && !looks.bindings.get(part).glass) {
            pass.setUniform("Surface",part.values.slice()); pass.setUniform("BaseMap",part.base,sampler);
            pass.draw(part.count,count,part.first,0);
        }
    }
    static RenderPipeline pipeline(Identifier id,boolean lit,RenderPipeline standard) {
        return surfaces.containsKey(id)?(lit?LIT:PLAIN):standard;
    }
    private static volatile LookRecipe look=LookRecipe.OFF;
    private static String activeLook="";
    static void stopPanel() { request=null; clearPlayback(); changeLook("look_off"); }
    static EffectPanel.Row modelRow(String name,String command,int mask) {
        return new EffectPanel.Row(name,0xff97baff,()->{
            if(command.equals(request)) return EffectPanel.Status.waiting("收起后放置");
            var p=playback;
            return p!=null && p.mask==mask?EffectPanel.Status.live(paused()?"已暂停":"播放中"):EffectPanel.Status.OFF;
        },()->{
            if(reloading) return "模型正在加载";
            if(PreviewControls.target(Minecraft.getInstance(),5)==null) return PreviewControls.BLOCKED;
            ask(command); return "收起后放置模型";
        },()->{ request=null; clearPlayback(); });
    }
    static EffectPanel.Row lookRow(String name,String command,int tint) {
        return new EffectPanel.Row(name,tint,()->{
            if(!activeLook.equals(command)) return EffectPanel.Status.OFF;
            if(playback==null) return EffectPanel.Status.waiting("待预览");
            if(glassFailed && command.equals("look_glass")) return EffectPanel.Status.live("实体回退");
            return EffectPanel.Status.live(look.layers().isEmpty()?look.lamps().size()+" 盏灯":look.layers().size()+" 层");
        },()->{
            if(reloading) return "模型正在加载";
            if(playback==null && PreviewControls.target(Minecraft.getInstance(),5)==null) return PreviewControls.BLOCKED;
            String result=changeLook(command);
            if(command.equals(activeLook) && playback==null && request==null) ask("both");
            return result;
        },()->changeLook("look_off"));
    }
    private static String regions() {
        var lines=new StringJoiner(" · ");
        for(int side=0;side<2;side++) {
            var slot=slots.get(IDS[side]); if(slot==null || slot.model==null) continue;
            var names=new TreeMap<Integer,String>();
            for(var part:slot.model.parts()) {
                var k=part.key(); String name=k.name().replaceAll("[\\p{Cntrl}§]"," ");
                names.put(k.index(),name.isBlank()?"未命名":name.substring(0,Math.min(name.length(),128)));
            }
            lines.add(LABEL[side]+" "+names);
        }
        return lines.length()==0?"模型尚未加载":lines.toString();
    }
    private static String layerReport(LookRecipe next) {
        if(next.layers().isEmpty()) return "";
        int hits=0;
        for(var layer:next.layers()) for(int i=0;i<2;i++) {
            var slot=slots.get(IDS[i]); if(slot==null || slot.model==null) continue;
            int side=i;
            if(slot.model.parts().stream().anyMatch(p->!p.key().unlit() && layer.matches(side,p.key()))) { hits++; break; }
        }
        return " · 命中 "+hits+"/"+next.layers().size()+" 层"+(hits<next.layers().size()?"，用 /prismweave model look regions 查分区":"");
    }
    private static String changeLook(String action) {
        if(action.equals("look_regions")) return regions();
        if(action.equals("look_off")) {
            activeLook=""; look=LookRecipe.OFF; view=View.PBR;
            return "已撤下配方灯光与材质覆盖";
        }
        var file=FMLPaths.CONFIGDIR.get().resolve("prismweave/look.json");
        try {
            boolean graph=action.equals("look_nodes") || action.equals("look_template") || action.equals("look_stage2");
            if(action.equals("look_example") || action.equals("look_template")) {
                Files.createDirectories(file.getParent());
                Files.write(file,LookRecipe.demo(graph),java.nio.file.StandardOpenOption.CREATE_NEW);
                return "示例已写入 config/prismweave/look.json";
            }
            boolean stage2=action.equals("look_stage2");
            boolean glass=action.equals("look_glass");
            boolean demo=action.equals("look_demo") || graph;
            if(!demo && !glass && !Files.isRegularFile(file,java.nio.file.LinkOption.NOFOLLOW_LINKS))
                return "请先用 /prismweave model look example 创建 look.json";
            try(var in=glass?new ByteArrayInputStream(LookRecipe.glassDemo()):stage2?new ByteArrayInputStream(LookRecipe.stage2()):demo?new ByteArrayInputStream(LookRecipe.demo(graph)):Files.newInputStream(file)) {
                var next=LookRecipe.read(in);
                boolean check=action.equals("look_check");
                if(!check) { look=next; activeLook=action; view=View.PBR; }
                return (check?"配方检查通过，未应用":glass?"已应用分层玻璃":stage2?"已应用第二阶段节点演示":graph?"已应用蓄力流光演示":demo?"已应用拉丝演示":"已应用本地配方")
                    +layerReport(next)+" · "+next.nodes().size()+" 个节点 · "+next.lamps().size()+" 盏灯"
                    +(!check && playback==null?" · 输入 /prismweave model 查看":"");
            }
        } catch(java.nio.file.FileAlreadyExistsException exists) { return "look.json 已存在，未覆盖"; }
        catch(IllegalArgumentException e) {
            String reason=String.valueOf(e.getMessage()).replaceAll("[\\p{Cntrl}§]"," ");
            return "配方未生效："+reason.substring(0,Math.min(reason.length(),96));
        } catch(IOException | RuntimeException e) {
            LoggerFactory.getLogger("PrismMesh").warn("外观配方读取或写入失败",e);
            return "配方未更改，请检查 look.json 格式与文件权限";
        }
    }
    private static final ByteBuffer lookBytes=ByteBuffer.allocateDirect(LookRecipe.BYTES).order(ByteOrder.nativeOrder());
    private static final float[] nodeValues=new float[MaterialNodes.LIMIT];
    private record Binding(GpuBufferSlice buffer,GpuBufferSlice fallback,boolean glass) {}
    record Looks(Map<Material,Binding> bindings) {
        boolean hasGlass(Identifier id,int lod) {
            var surface=surfaces.get(id);
            return surface!=null && surface.ranges.stream().anyMatch(part->part.lod==lod && bindings.get(part).glass);
        }
    }
    static Looks uploadLooks(PrismGraph.Frame frame) {
        var p=playback;
        var recipe=p==null?LookRecipe.OFF:look;
        var camera=frame.level().cameraRenderState;
        var localToView=new Matrix4f(camera.viewRotationMatrix);
        if(p!=null) {
            var delta=p.center.subtract(camera.pos);
            localToView.translate((float)delta.x,(float)delta.y,(float)delta.z).rotateY(p.yaw);
        }
        double clock=p==null?0:p.clock.at((frame.level().gameTime+(double)frame.level().worldPartialTicks)/20);
        if(p!=null && recipe.nodes().size()>0) {
            // 两侧和所有灯共用第一条可见主轨的进度，暂停、定位与模型取样同钟。
            int side=(p.mask&1)!=0 && p.current.track(0)!=null?0:1;
            recipe.nodes().evaluate(p.current.track(side)==null?0:(float)p.current.phase(side,clock), (float)clock, nodeValues);
        }
        var memory=frame.encoder().transientMemory();
        java.util.function.BiFunction<Integer,String,Vector3f> anchor=(side,name)->{
            var slot=slots.get(IDS[side]);
            if(slot==null || slot.asset==null || slot.model==null) return null;
            int bone=slot.asset.bone(name);
            return bone<0?null:new Vector3f(slot.asset.posedBone(bone)).sub(slot.model.center()).mul(slot.model.previewScale());
        };
        var bindings=new IdentityHashMap<Material,Binding>();
        for(int i=0;i<IDS.length;i++) {
            var surface=surfaces.get(IDS[i]); if(surface==null) continue;
            int slot=i;
            var unique=new HashMap<LookRecipe.Finish,Binding>();
            for(var part:surface.ranges) {
                var finish=recipe.resolve(slot,part.key);
                bindings.put(part,unique.computeIfAbsent(finish,f->{
                    boolean glass=f.transmits() && view==View.PBR && !glassFailed;
                    var buf=memory.uploadGpu(recipe.pack(lookBytes,slot,localToView,nodeValues,anchor,f,glass),256,GpuBuffer.USAGE_UNIFORM);
                    var fallback=glass?memory.uploadGpu(recipe.pack(lookBytes,slot,localToView,nodeValues,anchor,f,false),256,GpuBuffer.USAGE_UNIFORM):buf;
                    return new Binding(buf,fallback,glass);
                }));
            }
        }
        return new Looks(bindings);
    }
    static boolean draw(Identifier id,com.mojang.renderpearl.api.commands.RenderPass pass,int count,int lod,GpuBufferSlice scene,Looks looks,GpuTextureView screen,GpuTextureView sunMap,boolean glassPass) {
        var surface=surfaces.get(id); if(surface==null) return false;
        pass.setUniform("SunMap",sunMap,RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
        pass.setUniform("LocalScene",scene);
        pass.setUniform("ScreenScene",screen,RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
        var sampler=RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR);
        for(var part:surface.ranges) {
            var binding=looks.bindings.get(part);
            if(part.lod!=lod || binding.glass!=glassPass) continue;
            pass.setUniform("PreviewLook",glassFailed?binding.fallback:binding.buffer);
            pass.setUniform("Surface",part.values.slice());
            pass.setUniform("CoatMap",part.coat,sampler); pass.setUniform("CoatRoughMap",part.coatRough,sampler);
            pass.setUniform("CoatNormalMap",part.coatNormal,sampler);
            pass.setUniform("GrainMap",part.grain,sampler);
            pass.setUniform("SheenMap",part.sheen,sampler); pass.setUniform("SheenRoughMap",part.sheenRough,sampler);
            pass.setUniform("SpecularMap",part.specular,sampler); pass.setUniform("SpecularColorMap",part.specularColor,sampler);
            pass.setUniform("BaseMap",part.base,sampler); pass.setUniform("MetalMap",part.metal,sampler); pass.setUniform("GlowMap",part.glow,sampler);
            pass.setUniform("NormalMap",part.normal,sampler); pass.setUniform("OcclusionMap",part.ao,sampler);
            pass.draw(part.count,count,part.first,0);
        }
        return true;
    }
}
