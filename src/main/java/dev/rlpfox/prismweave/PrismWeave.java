package dev.rlpfox.prismweave;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.EnumMap;
import java.util.Optional;
import java.util.function.Consumer;
import static dev.rlpfox.prismweave.PrismGraph.Image.*;
import dev.rlpfox.prismweave.PrismGraph.Image;
import dev.rlpfox.prismweave.PrismSettings.Key;
import dev.rlpfox.prismweave.PreviewControls.Action;
import static dev.rlpfox.prismweave.PrismSettings.MODES;

@Mod(value = PrismWeave.MOD_ID, dist = Dist.CLIENT)
public final class PrismWeave {
    public static final String MOD_ID = "prismweave";
    private final PrismSettings settings = new PrismSettings();
    private final PrismGpuTimer gpuTimer = new PrismGpuTimer();
    private final PreviewControls controls = new PreviewControls();
    private volatile boolean failed;
    private volatile boolean temporalUnavailable, motionUnavailable, viewUnavailable;
    private final TemporalView temporal = new TemporalView(settings, () -> !failed && !temporalUnavailable);
    private final ByteBuffer params = ByteBuffer.allocateDirect(336).order(ByteOrder.nativeOrder());
    private static final Image[] LIGHT_TARGETS = {FILTERED, LIGHT, FACTORS};
    private int activeScale;
    private boolean activeAA;
    private volatile boolean aaUnavailable;
    private int mode() { return settings.get(PrismSettings.Key.QUALITY); }
    private final EnumMap<Image, RenderTarget> targets = new EnumMap<>(Image.class);
    private RenderTarget spare, gridAtlas;
    private int assetIdleFrames, assetCoverage;
    private boolean fullDemand;
    private int previousGrid=-1;
    private int width, height, activeMode = -1;
    private long lastTime;
    private boolean history;
    private Object lastSky;
    private final NiagaraBridge preview = new NiagaraBridge(id("niagara_preview"), 0);
    private final NiagaraBridge pairLeft = new NiagaraBridge(id("unreal_compare"), 2);
    private final NiagaraBridge pairRight = new NiagaraBridge(id("unity_compare"), 3);
    private final GpuEmitter gpu = new GpuEmitter(id("gpu_preview"), 1);
    private final MeshPreview swords = new MeshPreview();
    private final SkinPreview manta = new SkinPreview();
    private final GpuEmitter school = new GpuEmitter(id("mesh_school"),10);
    private final GpuEmitter stars = new GpuEmitter(id("star_rain"),20);
    private int waitingForFrame;
    private Object previewLevel;

    public PrismWeave(IEventBus modBus) {
        modBus.addListener(PrismWeave::register);
        modBus.addListener((RegisterGuiLayersEvent e)->e.registerAboveAll(id("particle_memory"),(g,delta)->{
            if (Minecraft.getInstance().level==null) return;
            var options=settings.snapshot();
            ParticleArrayPreview.labels(g,options);
            if(!options.on(Key.PARTICLE_MONITOR)) return;
            var sample=ParticleRenderer.LAYER.sample();
            if(sample!=null) sample.draw(g);
        }));
        modBus.addListener(EntityMotion::registerOwners);
        modBus.addListener(StaticMeshes::registerModels);
        modBus.addListener(StaticMeshes::reloaded);
        modBus.addListener((ModelEvent.BakingCompleted e) -> temporal.invalidate());
        modBus.addListener(SkeletalMeshes::listeners);
        modBus.addListener(ParticlePresets::register);
        modBus.addListener(GlbPreview::register);
        NeoForge.EVENT_BUS.addListener(GlbPreview::commands);
        NeoForge.EVENT_BUS.addListener(MotionFx::commands);
        modBus.addListener(MotionFx::register);
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event)->GlbPreview.tick(Minecraft.getInstance()));
        PrismGraph.SKELETONS.register(id("glb_preview"),1,GlbPreview::collect);
        new NiagaraBridge(id("glb_unreal_link"),4,0);
        new NiagaraBridge(id("glb_unity_link"),5,1);
        PrismGraph.MESHES.register(id("tideblade_preview"), 0, swords::collect);
        PrismGraph.SKELETONS.register(id("manta_preview"),0,manta::collect);
        NeoForge.EVENT_BUS.addListener(this::shutdown);
        NeoForge.EVENT_BUS.addListener(this::opaque);
        NeoForge.EVENT_BUS.addListener(this::particles);
        NeoForge.EVENT_BUS.addListener(this::render);
        modBus.addListener(controls::register);
        NeoForge.EVENT_BUS.addListener(controls::commands);
        NeoForge.EVENT_BUS.addListener(this::endFrame);
        NeoForge.EVENT_BUS.addListener(this::tick);
        PrismGraph.LIGHTING.builtin(id("lighting"), f -> {
            draw(f, Shader.PREFILTER, FILTERED, SCENE, DEPTH);
            draw(f, Shader.LIGHT, LIGHT, FILTERED, DEPTH);
            draw(f, Shader.RESOLVE, HDR, SCENE, DEPTH, LIGHT, FACTORS);
        });
        PrismGraph.BLOOM.builtin(id("bloom"), f -> {
            draw(f, Shader.BRIGHT, BLOOM, HDR);
            draw(f, Shader.BLUR, BLUR, BLOOM);
            draw(f, Shader.BLUR, HALO, BLUR);
        });
        PrismGraph.EXPOSURE.builtin(id("meter"), f -> draw(f, Shader.METER, EXPOSURE, HDR, PREVIOUS_EXPOSURE));
        PrismGraph.COMPOSITE.builtin(id("output"), f -> {
            draw(f, Shader.OUTPUT, activeAA ? AA_SOURCE : SCENE, HDR, BLOOM, HALO, EXPOSURE);
            if (activeAA) {
                try { draw(f, Shader.FXAA, SCENE, AA_SOURCE); }
                catch (RuntimeException ex) {
                    disableAA(ex);
                    draw(f, Shader.OUTPUT, SCENE, HDR, BLOOM, HALO, EXPOSURE);
                }
            }
        });
    }

    static Identifier id(String path) { return Identifier.fromNamespaceAndPath(MOD_ID, path); }

    private enum Shader {
        ASSET_BASE(false, "Scene"), ASSET_VIEW(false, "Scene"),
        PREFILTER(true, "Scene", "Depth"), LIGHT(true, "Scene", "Depth"),
        RESOLVE(true, "Scene", "Depth", "Light", "Factors"),
        TEMPORAL(false, "Scene", "Depth", "History"),
        TRACKED(false, "Scene", "Depth", "History", "Motion", "LastTag"),
        MOTION_VIEW(false, "Scene", "Motion"), FLOW_VIEW(false,"Scene","Motion","ParticleFlow","ParticleMoments"), RESTORE(false, "Scene"),
        BRIGHT(false, "Scene"), BLUR(false, "Scene"), METER(false, "Scene", "Previous"),
        OUTPUT(false, "Scene", "Bloom", "Halo", "Exposure"), FXAA(false, "Scene"),
        PANEL_VIEW(false, "Scene"), COPY_VIEW(false, "Scene"), POST_VIEW(false,"Scene","Bloom","Halo","Exposure");
        final String[] inputs;
        final RenderPipeline pipeline;
        final boolean projection;
        Shader(boolean projection, String... inputs) {
            this.inputs = inputs;
            this.projection = projection;
            var layout = BindGroupLayout.builder().withUniform("PrismFrame", UniformType.UNIFORM_BUFFER);
            if (projection) layout.withUniform("Projection", UniformType.UNIFORM_BUFFER);
            for (String name : inputs) layout.withUniform(name, UniformType.COMBINED_IMAGE_SAMPLER);
            var format = name().equals("OUTPUT") || name().equals("FXAA") || name().endsWith("_VIEW") ? GpuFormat.RGBA8_UNORM : GpuFormat.RGBA16_FLOAT;
            var builder = RenderPipeline.builder()
                .withLocation(id("pipeline/prism_" + name().toLowerCase(java.util.Locale.ROOT)))
                .withVertexShader(Identifier.fromNamespaceAndPath("minecraft", "core/screenquad"))
                .withFragmentShader(id("prism")).withShaderDefine("PRISM_" + name())
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
                .withBindGroupLayout(layout.build())
                .withColorTargetState(new ColorTargetState(Optional.empty(), format,
                    name().equals("ASSET_VIEW") ? ColorTargetState.WRITE_COLOR : ColorTargetState.WRITE_ALL));
            if (name().equals("LIGHT")) builder.withColorTargetState(1,
                new ColorTargetState(Optional.empty(), format, ColorTargetState.WRITE_ALL));
            if (name().equals("TRACKED")) builder.withColorTargetState(1,
                new ColorTargetState(Optional.empty(), GpuFormat.R16_FLOAT, ColorTargetState.WRITE_ALL));
            pipeline = builder.build();
        }
    }

    static void register(RegisterRenderPipelinesEvent event) {
        for (Shader shader : Shader.values()) event.registerOptionalPipeline(shader.pipeline);
        EntityMotion.register(event);
        ParticleRenderer.register(event);
        MeshRenderer.register(event);
        SkeletalMeshes.register(event);
        ParticleEventPool.register(event);
    }

    private void tick(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (previewLevel != null && previewLevel != mc.level) stopPreviews();
        if (waitingForFrame > 0 && --waitingForFrame == 0)
            PreviewControls.warn("未收到世界画面，请暂时关闭其他光影后重试");
        if (motionUnavailable || viewUnavailable) {
            settings.set(Key.MOTION_VIEW,0);
            if (motionUnavailable) settings.set(Key.ENTITY_MOTION,0);
            settings.save();
            motionUnavailable=false;
            viewUnavailable=false;
        }
        if (temporalUnavailable) {
            if (settings.snapshot().temporal()) settings.set(Key.AA_MODE,1);
            settings.save();
            temporalUnavailable=false;
        }
        if (aaUnavailable) {
            settings.set(Key.AA_MODE,0);
            settings.save();
            aaUnavailable=false;
        }
        preview.pollPreview(mc);
        pairLeft.pollPreview(mc);
        controls.tick(mc, settings, () -> failed, this::setQuality, this::activate);
        if (!failed) GpuEmitter.captureBlocks();
    }
    private void setQuality(int quality) {
        settings.set(Key.QUALITY,quality);
        failed = false;
        settings.compareGrid(-1);
    }
    private EffectPanel effectPanel() {
        return new EffectPanel(java.util.List.of(
            new EffectPanel.Row("粒子喷泉",0xff76ddff,gpu::previewStatus,()->togglePreview(Action.GPU),gpu::stop),
            new EffectPanel.Row("星雨花火",0xffffc283,stars::previewStatus,()->togglePreview(Action.STAR_RAIN),stars::stop),
            new EffectPanel.Row("星潮鳐群",0xffbfaaff,school::previewStatus,()->togglePreview(Action.SCHOOL),school::stop),
            new EffectPanel.Row("粒子回放",0xffffa7bf,preview::previewStatus,()->togglePreview(Action.CLIP),preview::cancelPreview),
            new EffectPanel.Row("双引擎回放",0xff93b8ff,pairLeft::previewStatus,()->togglePreview(Action.PAIR),pairLeft::cancelPreview),
            MotionFx.row("骨骼动作残影",0xff98caff,"echo"),
            MotionFx.row("动态拖尾",0xff75fff3,"trail"),
            MotionFx.row("动态骨骼物理",0xff89edd3,"physics"),
            MotionFx.row("月蚀星河",0xffdabfff,"eclipse"),
            MotionFx.row("月蚀星河神域",0xffffdb98,"domain"),
            MotionFx.row("空间扭曲",0xffc1adff,"warp"),
            MotionFx.row("临时摆尾演示",0xffffc791,"tail"),
            new EffectPanel.Row("模型挂点",0xff80e6bc,GlbPreview::linkedStatus,GlbPreview::resumeParticles,GlbPreview::muteParticles),
            GlbPreview.lookRow("分层玻璃","look_glass",0xff8be8ff),
            GlbPreview.lookRow("拉丝金属","look_demo",0xffffcd88),
            GlbPreview.lookRow("蓄力流光","look_nodes",0xff70ffdd),
            GlbPreview.lookRow("动作骨骼灯","look_stage2",0xffc8a0ff),
            GlbPreview.lookRow("本地外观配方","look_load",0xffff9eba),
            GlbPreview.modelRow("双模型预览","both",3),
            GlbPreview.modelRow("UE 模型","unreal",1),
            GlbPreview.modelRow("Unity 模型","unity",2),
            swordRow("潮汐剑",1),swordRow("潮汐剑阵",2),
            new EffectPanel.Row("星潮鳐",0xff94ddff,()->manta.playing()?EffectPanel.Status.live("游动"):EffectPanel.Status.OFF,
                ()->togglePreview(Action.MANTA),manta::stop),
            controls.array.row("高速粒子阵列","front",0xffc4abff,settings),
            controls.array.row("双色双灯","lamp",0xffffba72,settings),
            controls.array.row("多灯压力测试","lamp_stress",0xffff9479,settings)
        ),()->{ stopPreviews(); controls.array.stop(settings); GlbPreview.stopPanel(); MotionFx.stop(); });
    }
    private EffectPanel.Row swordRow(String name,int countMode) {
        return new EffectPanel.Row(name,0xff7bead9,
            ()->swords.mode()==countMode?EffectPanel.Status.live(countMode==1?"单剑":"20 把"):EffectPanel.Status.OFF,
            ()->{
                var mc=Minecraft.getInstance();
                if(mc.level==null || mc.player==null) return "请先进入世界";
                previewLevel=mc.level; failed=false; settings.compareGrid(-1); waitingForFrame=40;
                return swords.show(mc,countMode);
            },swords::stop);
    }
    private void activate(PreviewControls.Action action) {
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        if (action==Action.EFFECTS) {
            mc.gui.setScreen(new EffectScreen(effectPanel()));
            return;
        }
        if (action == PreviewControls.Action.STATS) {
            mc.player.sendSystemMessage(Component.literal(failed ? "棱光绘制失败，请查看日志中的 PrismWeave" : swords.statistics()));
            if(activeMode==0) mc.player.sendSystemMessage(Component.literal("独立素材 · 颜色转换范围 "+assetCoverage+"% · 快照每颗上传 "+NiagaraBridge.STRIDE+" 字节"));
            var s=ParticleResourceScheduler.stats();
            var p=ParticleResourceScheduler.performance();
            mc.player.sendSystemMessage(Component.literal(gpuTimer.report()));
            var memory=ParticleRenderer.LAYER.sample();
            mc.player.sendSystemMessage(Component.literal(memory==null?"粒子显存监控尚未运行":memory.report()));
            String budget=!p.dynamic()?"固定数量":p.gpuMs()>=0?"显卡预算":"整帧预算";
            if(p.targetFps()>0) budget+=" · 目标 "+p.targetFps()+" 帧 · 帧耗时 "+Math.round(p.frameMs()*10)/10.0+" 毫秒";
            String scale=(p.adaptive()?"自动":"固定")+(p.half()?"半尺寸":"原尺寸");
            if(p.targetFps()>0 && p.gpuMs()>=0) scale+=String.format(java.util.Locale.ROOT," · 粒子相关显卡耗时 %.2f / %.2f 毫秒",p.gpuMs(),p.limitMs());
            mc.player.sendSystemMessage(Component.literal("透明粒子 · "+scale));
            mc.player.sendSystemMessage(Component.literal(budget+" · 预算 "+p.percent()+"% · 压缩批次 "+p.compactBatches()+"/"+p.batches()+" · 模拟候选 "+p.candidates()+" · 减少子粒子候选 "+p.skippedChildren()));
            mc.player.sendSystemMessage(Component.literal("粒子调度 · 播放 "+s.activeTrees()+" 组 · 等待 "+s.waitingTrees()+" 组 · "+s.emitters()+" 个发射器 · "+s.slots()+" 槽 · 状态和绘制预留 "+Math.round(s.reservedBytes()/104857.6)/10.0+" MiB"));
            mc.player.sendSystemMessage(Component.literal(ParticleResourceScheduler.guard.report(System.nanoTime())));
            return;
        }
        if (action==PreviewControls.Action.STOP) {
            stopParticlePreviews();
            waitingForFrame=0;
            mc.player.sendOverlayMessage(Component.literal("已停止粒子预览，保留独立模型"));
            return;
        }
        if (action == PreviewControls.Action.QUALITY) {
            setQuality((mode() + 1) % MODES.length);
            settings.save();
            mc.player.sendOverlayMessage(Component.literal("棱光  ·  世界光影：" + MODES[mode()]));
            return;
        }
        mc.player.sendOverlayMessage(Component.literal(togglePreview(action)));
    }
    private String togglePreview(Action action) {
        var mc=Minecraft.getInstance();
        if (mc.level==null || mc.player==null) return "请先进入世界";
        if (action!=Action.SWORD && action!=Action.MANTA && ParticleResourceScheduler.guard.cooling(System.nanoTime()))
            return "粒子保护冷却中，请稍后重试";
        if (previewLevel != null && previewLevel != mc.level) stopPreviews();
        previewLevel = mc.level;
        // 预览与画质无关。重试也沿用当前档位，不改写用户配置。
        failed = false;
        settings.compareGrid(-1);
        waitingForFrame = 40;
        String message = switch (action) {
            case SWORD -> swords.toggle(mc);
            case MANTA -> manta.toggle(mc);
            case CLIP -> preview.toggle(mc);
            case PAIR -> pairLeft.toggle(mc,pairRight);
            case GPU -> gpu.toggle(mc, "emitter", action.shortcut());
            case STAR_RAIN -> stars.toggle(mc, "star_rain", action.shortcut());
            case SCHOOL -> school.toggle(mc, "manta", action.shortcut());
            default -> throw new IllegalArgumentException(action.name());
        };
        LoggerFactory.getLogger("PrismPreview").info("{}: {}", action, message);
        return message;
    }

    private boolean enabled(LevelRenderState state) {
        return !failed && !state.cameraRenderState.isPanoramicMode && !ShadowPass.active();
    }
    private void opaque(RenderLevelStageEvent.AfterOpaqueBlocks event) {
        if (enabled(event.getLevelRenderState())) PrismGraph.OPAQUE.run(new PrismGraph.World(event.getLevelRenderState(), event.getRenderPass(), event));
    }
    private void particles(RenderLevelStageEvent.AfterTranslucentParticles event) {
        if (enabled(event.getLevelRenderState())) PrismGraph.TRANSLUCENT_PARTICLES.run(new PrismGraph.World(event.getLevelRenderState(), event.getRenderPass(), event));
    }
    private void stopParticlePreviews() {
        GlbPreview.muteParticles();
        preview.cancelPreview();
        pairLeft.cancelPreview();
        gpu.stop();
        school.stop();
        stars.stop();
        if(Minecraft.getInstance().gui.screen() instanceof FxStudioScreen studio) studio.stopPreview();
        ParticleResourceScheduler.guard.idle();
    }
    private void checkParticleLoad(PrismSettings.Snapshot snapshot) {
        var mc=Minecraft.getInstance();
        boolean playing=GlbPreview.hasParticles() || preview.playing() || pairLeft.playing() || pairRight.playing() || gpu.managedPreview() || school.managedPreview() || stars.managedPreview();
        if(mc.gui.screen() instanceof FxStudioScreen studio) playing|=studio.playing();
        boolean watch=playing && (mc.gui.screen()==null || mc.gui.screen() instanceof EffectScreen || mc.gui.screen() instanceof FxStudioScreen)
            && mc.isWindowActive() && snapshot.grid<0 && !snapshot.on(Key.DIFF);
        if (ParticleResourceScheduler.guard.frame(System.nanoTime(),watch)) {
            stopParticlePreviews();
            waitingForFrame=0;
            String message="连续严重掉帧，已停止粒子预览。5 秒后可手动重开";
            PreviewControls.warn(message);
            LoggerFactory.getLogger("PrismPreview").warn(message);
        }
    }
    private void stopPreviews() {
        stopParticlePreviews();
        swords.stop();
        manta.stop();
        previewLevel = null;
        waitingForFrame = 0;
    }
    private void shutdown(net.neoforged.neoforge.event.GameShuttingDownEvent event) {
        StaticMeshes.release();
        SkeletalMeshes.release();
        release();
        GpuEmitter.endFrame(true);
    }
    private void endFrame(RenderFrameEvent.Post event) {
        var mc = Minecraft.getInstance();
        boolean suspend = failed || mc.level == null || !mc.gameRenderer.gameRenderState().shouldRenderLevel;
        if (suspend) {
            if (activeMode >= 0) release();
            StaticMeshes.release();
            SkeletalMeshes.release();
            // 短暂切换界面或隐藏世界时只释放显存，别清空刚按下的预览。
            if (failed || mc.level == null) stopPreviews();
        }
        temporal.endFrame();
        GpuEmitter.endFrame(suspend);
        ParticleRenderer.LAYER.measure(suspend);
    }
    private void release() {
        gpuTimer.release();
        GlbPreview.discardCapture();
        ParticleRenderer.LAYER.release();
        for (var target : targets.values()) target.destroyBuffers();
        targets.clear();
        activeMode = -1;
        activeAA = false;
        if (spare != null) spare.destroyBuffers();
        spare = null;
        releaseGrid();
        history = false;
        temporal.reset();
        lastTime = 0;
    }
    private RenderTarget texture(String name, int scale) {
        int w = scale == 0 ? 1 : Math.ceilDiv(width, scale);
        int h = scale == 0 ? 1 : Math.ceilDiv(height, scale);
        return new TextureTarget("Prism " + name, w, h, GpuFormat.RGBA16_FLOAT, null);
    }
    private void allocate(int w, int h, PrismSettings.Snapshot s, CommandEncoder encoder) {
        int quality = s.get(Key.QUALITY);
        boolean wantAA = s.aa() && !s.on(Key.DIFF) && !aaUnavailable;
        if (width == w && height == h && activeMode == quality) {
            if (quality == 0) return;
            if (activeScale != s.lightScale()) {
                for (Image image : LIGHT_TARGETS)
                    targets.put(image,texture(image.name(),s.lightScale())).destroyBuffers();
                activeScale=s.lightScale();
            }
            if (activeAA != wantAA) updateAA(wantAA);
            return;
        }
        release();
        width = w;
        height = h;
        activeMode = quality;
        if (quality == 0) {
            activeScale = 1;
            return; // 素材按需取得线性画布，空场景不分配全屏图。
        }
        activeScale = s.lightScale();
        updateAA(wantAA);
        for (Image image : Image.values()) {
            if (image == SCENE || image == DEPTH || image == AA_SOURCE || image == LAST_FRAME || image == NEXT_FRAME
                || image == MOTION || image == LAST_TAG || image == NEXT_TAG) continue;
            int scale = switch (image) {
                case LIGHT, FILTERED, FACTORS -> activeScale;
                case HDR -> 1;
                case BLOOM -> 4;
                case BLUR, HALO -> 8;
                case EXPOSURE, PREVIOUS_EXPOSURE -> 0;
                default -> throw new IllegalArgumentException(image.name());
            };
            var target = texture(image.name(), scale);
            targets.put(image, target);
            if (scale == 0) encoder.clearColorTexture(target.getColorTexture(), new org.joml.Vector4f(1));
        }
    }
    private void disableAA(RuntimeException ex) {
        aaUnavailable=true;
        PreviewControls.warn("快速抗锯齿不可用，已回退至普通输出");
        LoggerFactory.getLogger("PrismWeave").warn("无法启用快速抗锯齿",ex);
    }
    private void updateAA(boolean enable) {
        if (enable) {
            try { targets.put(AA_SOURCE,new TextureTarget("Prism AA",width,height,GpuFormat.RGBA8_UNORM,null)); }
            catch (RuntimeException ex) { disableAA(ex); enable=false; }
        } else if (targets.containsKey(AA_SOURCE)) targets.remove(AA_SOURCE).destroyBuffers();
        activeAA=enable;
    }
    private GpuBufferSlice frame(CommandEncoder encoder, LevelRenderState level, PrismSettings.Snapshot s) {
        var camera = level.cameraRenderState;
        var sky = level.skyRenderState;
        boolean outdoors = sky.skybox == DimensionType.Skybox.OVERWORLD && camera.fogType != FogType.WATER;
        long now = System.nanoTime();
        float dt = (now - lastTime) * 1.0e-9f;
        boolean reset = !history || sky.skybox != lastSky || dt > 0.8f || previousGrid != s.grid;
        previousGrid=s.grid;
        lastTime = now;
        lastSky = sky.skybox;
        params.clear();
        camera.viewRotationMatrix.get(0, params);
        params.position(64);
        params.putFloat((float)-Math.sin(sky.sunAngle)).putFloat((float)Math.cos(sky.sunAngle))
              .putFloat(0).putFloat(outdoors ? sky.rainBrightness : 0);
        var fog = camera.fogData.color;
        params.putFloat(fog.x()).putFloat(fog.y()).putFloat(fog.z()).putFloat(outdoors ? 1 : 0);
        params.putFloat(1f / width).putFloat(1f / height).putFloat(activeMode)
              .putFloat(RenderSystem.getDevice().getDeviceInfo().isZZeroToOne() ? 1 : 0);
        params.putFloat(reset ? 1 : Math.min(0.25f, dt)).putFloat(reset ? 1 : 0)
              .putFloat((level.gameTime % 24000 + level.worldPartialTicks) / 20f)
              .putFloat(camera.fogType == FogType.WATER ? 1 : 0);
        params.putFloat(s.get(Key.LIGHTING)).putFloat(s.get(Key.AUTO)).putFloat(s.ratio(Key.EXPOSURE)).putFloat(s.ratio(Key.BLOOM));
        params.putFloat(s.ratio(Key.SATURATION)).putFloat(s.ratio(Key.VIGNETTE)).putFloat(s.ratio(Key.STRENGTH)).putFloat(activeScale);
        temporal.write(params,s);
        return encoder.transientMemory().uploadGpu(params.flip(), 256, GpuBuffer.USAGE_UNIFORM);
    }

    final class Context implements PrismGraph.Frame {
        private AssetRegion region;
        private AssetRegion scissor;
        private boolean afterModels, needsFull;
        AssetRegion.Builder regionBuilder() {
            var projection=temporal.assetProjection();
            return activeMode==0 && !fullDemand && projection!=null && !images.containsKey(HDR) ? new AssetRegion.Builder(projection) : null;
        }
        private void convert(Shader shader,AssetRegion area) {
            scissor=area;
            try {
                if(shader==Shader.ASSET_BASE) draw(this,shader,HDR,SCENE);
                else draw(this,shader,SCENE,HDR);
            } finally { scissor=null; }
        }
        GpuTextureView meshCanvas(AssetRegion.Builder bounds) {
            if(bounds==null) return image(HDR);
            var area=bounds.finish(width,height);
            targets.computeIfAbsent(HDR, key -> texture("Assets", 1));
            convert(Shader.ASSET_BASE,area);
            region=area;
            return images.get(HDR);
        }
        private final LevelRenderState level;
        private final CommandEncoder encoder;
        private GpuBufferSlice uniforms;
        private final EnumMap<Image, GpuTextureView> images = new EnumMap<>(Image.class);
        private PrismGraph.Stage<PrismGraph.Frame> stage;
        private boolean writing;
        Context(RenderTarget main, LevelRenderState level, CommandEncoder encoder, PrismSettings.Snapshot s) {
            this.level = level;
            this.encoder = encoder;
            uniforms = frame(encoder, level, s);
            images.put(SCENE, main.getColorTextureView());
            images.put(DEPTH, main.getDepthTextureView());
            if (activeMode != 0) images.put(PREVIOUS_EXPOSURE, targets.get(PREVIOUS_EXPOSURE).getColorTextureView());
        }
        public LevelRenderState level() { return level; }
        public CommandEncoder encoder() { return encoder; }
        public GpuBufferSlice uniforms() { return uniforms.slice(0,128); }
        private GpuBufferSlice stableProjection;
        public GpuBufferSlice projection() { return stableProjection!=null?stableProjection:RenderSystem.getProjectionMatrixBuffer(); }
        public int width() { return width; }
        public int height() { return height; }
        public int quality() { return activeMode; }
        public GpuTextureView image(Image image) {
            // 第一次实际绘制才复制原版颜色；模型、粒子和外部素材共用同一张画布和世界深度。
            if (image == HDR && activeMode == 0 && stage == PrismGraph.HDR_EFFECTS) {
                if(afterModels) needsFull=true;
                if (!images.containsKey(HDR)) {
                    targets.computeIfAbsent(HDR, key -> texture("Assets", 1));
                    convert(Shader.ASSET_BASE,null);
                } else if (region!=null && scissor==null) {
                    // 后续粒子、灯光或外部节点需要完整 HDR。只补外围，不覆盖模型。
                    region.outside(width,height,area -> convert(Shader.ASSET_BASE,area));
                    region=null;
                }
            }
            var view = images.get(image);
            if (stage == null || view == null) throw new IllegalStateException("当前阶段没有可读的 " + image);
            return view;
        }
        public void replaceHdr(Consumer<GpuTextureView> draw) {
            if (stage != PrismGraph.HDR_EFFECTS || writing) throw new IllegalStateException("只能在 HDR_EFFECTS 中独立替换 HDR");
            if (spare == null) spare = texture("HDR swap", 1);
            writing = true;
            try {
                draw.accept(spare.getColorTextureView());
                region=null;
                spare = targets.put(HDR, spare);
                images.put(HDR, targets.get(HDR).getColorTextureView());
            } finally { writing = false; }
        }
    }

    private void draw(PrismGraph.Frame f, Shader shader, Image output, Image... inputs) {
        var view = output == SCENE ? f.image(SCENE) : targets.get(output).getColorTextureView();
        var pipe = RenderSystem.getCompiledPipeline(shader.pipeline);
        var desc = RenderPassDescriptor.builder(shader::name).withColorAttachment(view);
        if (shader == Shader.LIGHT) desc.withColorAttachment(targets.get(FACTORS).getColorTextureView());
        if (shader == Shader.TRACKED) desc.withColorAttachment(targets.get(NEXT_TAG).getColorTextureView());
        try (var pass = f.encoder().createRenderPass(desc.build())) {
            pass.setPipeline(pipe);
            var area=((Context)f).scissor;
            if(area!=null) pass.enableScissor(area.x(),area.y(),area.width(),area.height());
            pass.setUniform("PrismFrame", ((Context)f).uniforms);
            if (shader.projection) pass.setUniform("Projection", f.projection());
            if (shader==Shader.FLOW_VIEW) {
                var nearest=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
                pass.setUniform("ParticleFlow",ParticleRenderer.LAYER.time.flow(),nearest);
                pass.setUniform("ParticleMoments",ParticleRenderer.LAYER.time.moments(),nearest);
            }
            for (int i = 0; i < inputs.length; i++) {
                var input = f.image(inputs[i]);
                if (input == view) throw new IllegalStateException("禁止同时读写 " + output);
                var filter = inputs[i] == DEPTH || inputs[i] == MOTION || inputs[i] == LAST_TAG ? FilterMode.NEAREST : FilterMode.LINEAR;
                pass.setUniform(shader.inputs[i], input, RenderSystem.getSamplerCache().getClampToEdge(filter));
            }
            pass.draw(3, 1, 0, 0);
        }
        if (shader == Shader.LIGHT) ((Context)f).images.put(FACTORS,targets.get(FACTORS).getColorTextureView());
        ((Context)f).images.put(output, view);
    }
    private void finishAssets(Context f) {
        fullDemand=f.needsFull;
        f.afterModels=false;
        assetCoverage=0;
        if (f.images.containsKey(HDR)) {
            assetCoverage=f.region==null ? 100 : (int)Math.ceil(100d*f.region.width()*f.region.height()/width/height);
            assetIdleFrames = 0;
            f.convert(Shader.ASSET_VIEW,f.region);
        } else if (targets.containsKey(HDR) && ++assetIdleFrames >= 30) {
            // 短时转身或遮挡不反复申请显存。没有素材的帧完全不写主画面。
            targets.remove(HDR).destroyBuffers();
            if (spare != null) spare.destroyBuffers();
            spare = null;
        }
    }
    private void releaseGrid() {
        if (gridAtlas!=null) gridAtlas.destroyBuffers();
        gridAtlas=null;
    }
    // 保留主画面到最后一次合成。每格截取相同的中央像素，不做缩放或二次过滤。
    private void panel(Context f,Shader shader,GpuTextureView source,GpuTextureView target) {
        var pipe=RenderSystem.getCompiledPipeline(shader.pipeline);
        try (var pass=f.encoder.createRenderPass(shader::name,target,Optional.empty())) {
            pass.setPipeline(pipe);
            pass.setUniform("PrismFrame",f.uniforms);
            pass.setUniform("Scene",source,RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.draw(3,1,0,0);
        }
    }
    private final PrismSettings.Snapshot[] lightCases=new PrismSettings.Snapshot[4];
    private PrismSettings.Snapshot lightBase;
    private void compareLighting(Context f,PrismSettings.Snapshot options) {
        if (gridAtlas==null) gridAtlas=new TextureTarget("Prism grid",width,height,GpuFormat.RGBA8_UNORM,null);
        var atlas=gridAtlas.getColorTextureView();
        var original=f.uniforms;
        // params 刚由 frame 填好。只切换屏幕补光和格号，复用相机、深度、时间及补光采样。
        var copy=params.duplicate().order(ByteOrder.nativeOrder());
        if (lightBase!=options) {
            for (int i=0;i<4;i++) lightCases[i]=PrismSettings.gridSnapshot(options,i);
            lightBase=options;
        }
        for (int i=0;i<4;i++) {
            var trial=lightCases[i];
            copy.rewind().putFloat(128,trial.get(Key.LIGHTING)).putFloat(188,i);
            f.uniforms=f.encoder.transientMemory().uploadGpu(copy,256,GpuBuffer.USAGE_UNIFORM);
            draw(f,Shader.RESOLVE,HDR,SCENE,DEPTH,LIGHT,FACTORS);
            ParticleRenderer.LAYER.begin(trial,temporal,false);
            controls.drawGrid(f);
            panel(f,Shader.PANEL_VIEW,f.image(HDR),atlas);
        }
        f.uniforms=original;
        panel(f,Shader.COPY_VIEW,atlas,f.image(SCENE));
    }
    private void discardMotion() {
        temporal.cancelMotion();
        for (Image image:new Image[]{MOTION,LAST_TAG,NEXT_TAG}) {
            var target=targets.remove(image);
            if (target!=null) target.destroyBuffers();
        }
    }
    private boolean trackEntities(Context context) {
        if (motionUnavailable) { temporal.cancelMotion(); return false; }
        try {
            if (!targets.containsKey(MOTION)) {
                targets.put(MOTION,texture("Entity motion",1));
                for (Image tag:new Image[]{LAST_TAG,NEXT_TAG})
                    targets.put(tag,new TextureTarget("Prism "+tag,width,height,GpuFormat.R16_FLOAT,null));
                context.encoder.clearColorTexture(targets.get(LAST_TAG).getColorTexture(),new org.joml.Vector4f());
            }
            var velocity=targets.get(MOTION).getColorTextureView();
            temporal.drawMotion(context,velocity);
            context.images.put(MOTION,velocity);
            context.images.put(LAST_TAG,targets.get(LAST_TAG).getColorTextureView());
            draw(context,Shader.TRACKED,NEXT_FRAME,HDR,DEPTH,LAST_FRAME,MOTION,LAST_TAG);
            return true;
        } catch (RuntimeException ex) {
            context.images.remove(MOTION);
            context.images.remove(LAST_TAG);
            discardMotion();
            motionUnavailable=true;
            PreviewControls.warn("实体运动矢量不可用，保留原有时间抗锯齿");
            LoggerFactory.getLogger("PrismWeave").warn("实体运动矢量不可用",ex);
            return false;
        }
    }
    private void discardTemporal() {
        discardMotion();
        temporal.reset();
        for (Image image : new Image[]{LAST_FRAME,NEXT_FRAME}) {
            var target=targets.remove(image);
            if (target!=null) target.destroyBuffers();
        }
    }
    private boolean accumulate(Context context,PrismSettings.Snapshot options) {
        if (!options.temporal() || options.on(Key.DIFF)) {
            if (targets.containsKey(LAST_FRAME)) discardTemporal();
            return false;
        }
        try {
            if (!temporal.captured()) throw new IllegalStateException("未取得世界投影");
            if (!targets.containsKey(LAST_FRAME)) {
                targets.put(LAST_FRAME,texture("TAA A",1));
                targets.put(NEXT_FRAME,texture("TAA B",1));
                context.encoder.clearColorTexture(targets.get(LAST_FRAME).getColorTexture(),new org.joml.Vector4f());
            }
            context.images.put(LAST_FRAME,targets.get(LAST_FRAME).getColorTextureView());
            if (!options.on(Key.ENTITY_MOTION) && targets.containsKey(MOTION)) discardMotion();
            if (!options.on(Key.ENTITY_MOTION) || !trackEntities(context))
                draw(context,Shader.TEMPORAL,NEXT_FRAME,HDR,DEPTH,LAST_FRAME);
            // 输出单独写回，锐化、粒子和调色永远不会反馈进下一次累积。
            draw(context,Shader.RESTORE,HDR,NEXT_FRAME);
            params.clear();
            temporal.projection().get(0,params);
            context.stableProjection=context.encoder.transientMemory().uploadGpu(params.limit(64),256,GpuBuffer.USAGE_UNIFORM);
            return true;
        } catch (RuntimeException ex) {
            temporalUnavailable=true;
            discardTemporal();
            PreviewControls.warn("时间抗锯齿不可用，已切换到快速模式");
            LoggerFactory.getLogger("PrismWeave").warn("时间抗锯齿不可用",ex);
            return false;
        }
    }
    private void render(RenderLevelStageEvent.AfterLevel event) {
        var level = event.getLevelRenderState();
        if (!enabled(level)) return;
        if (previewLevel != null && previewLevel != Minecraft.getInstance().level) stopPreviews();
        var main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
        if (main.width < 8 || main.height < 8 || !main.hasDepth()) return;
        try {
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            var snapshot = temporal.snapshot();
            boolean resolved=false;
            allocate(main.width, main.height, snapshot, encoder);
            if (!snapshot.lightPanels()) releaseGrid();
            var plan = PrismGraph.FramePlan.select(snapshot);
            if (!plan.models) { GlbPreview.discardCapture(); MotionFx.reset(); }
            var context = new Context(main, level, encoder, snapshot);
            try {
                for (var stage : plan.sequence) {
                    context.stage = stage;
                    if (stage==PrismGraph.SIMULATION) {
                        ParticleResourceScheduler.limits(snapshot.get(Key.PARTICLE_CLIP_CAP),snapshot.get(Key.PARTICLE_STEPS));
                        checkParticleLoad(snapshot);
                        GlbPreview.beginFrame();
                        gpuTimer.begin(encoder,snapshot);
                        boolean dynamic=snapshot.on(Key.PARTICLE_BUDGET), auto=snapshot.autoScale();
                        boolean previousHalf=ParticleResourceScheduler.autoHalf();
                        int fps=(dynamic || auto || snapshot.timedLayers()) && !snapshot.on(Key.DIFF)?snapshot.get(Key.PARTICLE_FPS):0;
                        int percent=ParticleResourceScheduler.sample(fps,dynamic,auto,snapshot.get(Key.PARTICLE_GPU_SHARE),gpuTimer.cost());
                        if(previousHalf!=ParticleResourceScheduler.autoHalf()) gpuTimer.restartAverage();
                        GpuEmitter.schedule(context,snapshot,percent);
                    }
                    if (plan==PrismGraph.FramePlan.COMPARISON && stage==PrismGraph.LIGHTING) {
                        // 不重放模拟、第三方回调或其他预览。单组与四格共用相同的独立测试场景。
                        if (targets.containsKey(LAST_FRAME)) discardTemporal();
                        draw(context,Shader.PREFILTER,FILTERED,SCENE,DEPTH);
                        draw(context,Shader.LIGHT,LIGHT,FILTERED,DEPTH);
                        if (snapshot.lightPanels()) {
                            compareLighting(context,snapshot);
                        } else {
                            draw(context,Shader.RESOLVE,HDR,SCENE,DEPTH,LIGHT,FACTORS);
                            ParticleRenderer.LAYER.begin(snapshot,temporal,false);
                            controls.drawGrid(context);
                            draw(context,Shader.BRIGHT,BLOOM,HDR);
                            draw(context,Shader.BLUR,BLUR,BLOOM);
                            draw(context,Shader.BLUR,HALO,BLUR);
                            draw(context,Shader.METER,EXPOSURE,HDR,PREVIOUS_EXPOSURE);
                            draw(context,snapshot.postPanels()?Shader.POST_VIEW:Shader.OUTPUT,SCENE,HDR,BLOOM,HALO,EXPOSURE);
                        }
                        break;
                    }
                    if (stage==PrismGraph.LIGHTING || stage==PrismGraph.HDR_EFFECTS) gpuTimer.mark(encoder);
                    if (stage == PrismGraph.HDR_EFFECTS) {
                        // 无世界光照时仍保留计时边界，不能把模型耗时记到粒子预算中。
                        if (activeMode == 0) gpuTimer.mark(encoder);
                        MotionFx.begin(context);
                        if (plan.models) {
                            SkeletalMeshes.draw(context);
                            StaticMeshes.draw(context);
                            swords.afterDraw();
                        }
                        context.afterModels=true;
                        resolved=accumulate(context,snapshot);
                        if (plan==PrismGraph.FramePlan.DIFFERENCE) { ParticleRenderer.LAYER.release(); continue; }
                        gpuTimer.mark(encoder);
                        MotionFx.draw(context,temporal,resolved);
                        gpuTimer.mark(encoder);
                        ParticleRenderer.LAYER.begin(snapshot,temporal,resolved);
                    }
                    stage.run(context);
                    if (stage==PrismGraph.HDR_EFFECTS) {
                        gpuTimer.mark(encoder);
                        ParticleRenderer.LAYER.finish(context);
                        gpuTimer.mark(encoder);
                        gpuTimer.drawn(ParticleRenderer.LAYER.scalable());
                        ParticleResourceScheduler.resolution(ParticleRenderer.LAYER.enabled() && ParticleRenderer.LAYER.half());
                        if (activeMode == 0) finishAssets(context);
                    }
                }
                gpuTimer.mark(encoder);
                if (resolved && snapshot.on(Key.MOTION_VIEW) && context.images.containsKey(MOTION) && !viewUnavailable) {
                    // 只替换显示副本，调试颜色不能写入历史、泛光或测光。
                    try { draw(context,ParticleRenderer.LAYER.time.used()?Shader.FLOW_VIEW:Shader.MOTION_VIEW,SCENE,NEXT_FRAME,MOTION); }
                    catch (RuntimeException ex) {
                        viewUnavailable=true;
                        PreviewControls.warn("运动矢量视图不可用，已关闭预览");
                        LoggerFactory.getLogger("PrismWeave").warn("运动矢量视图不可用",ex);
                    }
                }
            } finally { context.stage = null; }
            // A～D 四格固定曝光，不跑测光，也不把没写过的目标推进历史。
            if (context.images.containsKey(EXPOSURE)) {
                var previous = targets.put(PREVIOUS_EXPOSURE, targets.get(EXPOSURE));
                targets.put(EXPOSURE, previous);
            }
            if (resolved) {
                var old=targets.put(LAST_FRAME,targets.get(NEXT_FRAME));
                targets.put(NEXT_FRAME,old);
                if (context.images.containsKey(MOTION)) {
                    var oldTag=targets.put(LAST_TAG,targets.get(NEXT_TAG));
                    targets.put(NEXT_TAG,oldTag);
                }
                temporal.commit();
            }
            GlbPreview.commitCapture();
            history = plan != PrismGraph.FramePlan.DIFFERENCE;
            waitingForFrame = 0;
        } catch (RuntimeException ex) {
            failed = true;
            PreviewControls.warn("画面绘制失败，重选预览可重试。详情见日志 PrismWeave");
            LoggerFactory.getLogger("PrismWeave").error("棱光渲染已暂停，重新选择预览可重试。", ex);
        }
    }
}
