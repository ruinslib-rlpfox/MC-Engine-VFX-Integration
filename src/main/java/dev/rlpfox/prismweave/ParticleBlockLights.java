package dev.rlpfox.prismweave;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.*;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.*;
import net.minecraft.resources.Identifier;
import java.nio.*;
import java.util.Optional;
import static dev.rlpfox.prismweave.PrismWeave.id;
import static dev.rlpfox.prismweave.PrismGraph.Image.*;
import static com.mojang.renderpearl.api.pipeline.BlendFactor.*;

/** 每批写入互不重叠的候选区。全部特效提交后才选灯，位置和排名不读回主机。 */
final class ParticleBlockLights {
    private static final int WIDTH=256, LANES=64;
    // 程序轨迹最多 32768 颗；显卡发射器每批最多取一行。
    private static final int ROWS=32768/WIDTH+ParticleResourceScheduler.MAX_EMITTERS;
    static final long RESERVE=32L*WIDTH*ROWS+16L*LANES*5;
    private static final ColorTargetState DATA=new ColorTargetState(Optional.empty(),GpuFormat.RGBA32_FLOAT,ColorTargetState.WRITE_ALL);
    static final RenderPipeline CSV=candidates(false), GPU=candidates(true), SHORTLIST=selection(false), WINNERS=selection(true), LIGHT=light();
    private final ByteBuffer params=ByteBuffer.allocateDirect(48).order(ByteOrder.nativeOrder());
    private final TextureTarget[] tables=new TextureTarget[5];
    private TextureTarget receivers;
    private boolean failed,history,modelDemand,modelAllowed,modelDrawn,modelFailed;
    private Object world;
    private int lastCount;
    private int count,limit;
    private float dx,dy;

    private static BindGroupLayout.Builder common() {
        return BindGroupLayout.builder().withUniform("PrismFrame",UniformType.UNIFORM_BUFFER)
            .withUniform("Projection",UniformType.UNIFORM_BUFFER).withUniform("BlockLight",UniformType.UNIFORM_BUFFER)
            .withUniform("Depth",UniformType.COMBINED_IMAGE_SAMPLER);
    }
    private static RenderPipeline candidates(boolean gpu) {
        var layout=common();
        var builder=RenderPipeline.builder().withLocation(id("pipeline/particle_candidate_"+(gpu?"gpu":"csv")))
            .withVertexShader(id("particle_candidate")).withFragmentShader(id("particle_candidate"))
            .withPrimitiveTopology(PrimitiveTopology.POINTS).withCull(false);
        if (gpu) {
            builder.withShaderDefine("LIGHT_GPU");
            layout.withUniform("Emitter",UniformType.UNIFORM_BUFFER).withUniform("PositionAge",UniformType.COMBINED_IMAGE_SAMPLER);
        } else builder.withShaderDefine("CSV_INSTANCE").withVertexBinding(0,ParticleRenderer.csvFormat());
        return builder.withBindGroupLayout(layout.build()).withColorTargetState(0,DATA).withColorTargetState(1,DATA).build();
    }
    private static RenderPipeline selection(boolean winners) {
        String name=winners?"particle_winners":"particle_shortlist";
        var layout=BindGroupLayout.builder().withUniform("BlockLight",UniformType.UNIFORM_BUFFER)
            .withUniform("Spheres",UniformType.COMBINED_IMAGE_SAMPLER);
        if (winners) layout.withUniform("Shortlist",UniformType.COMBINED_IMAGE_SAMPLER);
        else layout.withUniform("PrismFrame",UniformType.UNIFORM_BUFFER).withUniform("Energy",UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("Previous",UniformType.COMBINED_IMAGE_SAMPLER);
        return RenderPipeline.builder().withLocation(id("pipeline/"+name))
            .withVertexShader(Identifier.fromNamespaceAndPath("minecraft","core/screenquad")).withFragmentShader(id(name))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).withBindGroupLayout(layout.build()).withColorTargetState(DATA).build();
    }
    private static RenderPipeline light() {
        var layout=common();
        for(String name:new String[]{"Scene","Winners","Spheres","Energy","Receivers"}) layout.withUniform(name,UniformType.COMBINED_IMAGE_SAMPLER);
        return RenderPipeline.builder().withLocation(id("pipeline/particle_light"))
            .withVertexShader(id("particle_light")).withFragmentShader(id("particle_light"))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
            .withBindGroupLayout(layout.build()).withColorTargetState(new ColorTargetState(
                Optional.of(new BlendFunction(ONE,ONE,ZERO,ONE)),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL)).build();
    }
    static boolean enabled(PrismSettings.Snapshot s) {
        return s.grid<0 && !s.on(PrismSettings.Key.DIFF) && s.on(PrismSettings.Key.PARTICLE_LIGHTS);
    }
    void begin(PrismSettings.Snapshot s,float x,float y) {
        count=0;
        int percent=ParticleResourceScheduler.currentPercent();
        limit=!failed && enabled(s)?Math.max(2,(12*percent+50)/100):0;
        if (limit==0) release();
        dx=x; dy=y;
    }
    // 模型先于粒子绘制。上一帧两者同时出现，下一帧才为材质通道预留空间，避免空场景降档。
    long reserveModels(PrismGraph.Frame f,PrismSettings.Snapshot s,long available) {
        var level=net.minecraft.client.Minecraft.getInstance().level;
        if (level!=world || !enabled(s)) { release(); world=level; }
        long size=4L*f.width()*f.height();
        modelAllowed=enabled(s) && !failed && !modelFailed && modelDemand && history && size<=available;
        modelDrawn=modelDemand=false;
        if (!modelAllowed) freeModels();
        return modelAllowed?size:0;
    }
    GpuTextureView modelTarget(PrismGraph.Frame f) {
        modelDemand=true;
        if (!modelAllowed) return null;
        try {
            if (!modelDrawn) {
                if (receivers==null) receivers=new TextureTarget("Prism mesh receivers",f.width(),f.height(),GpuFormat.RGBA8_UNORM,null);
                f.encoder().clearColorTexture(receivers.getColorTexture(),new org.joml.Vector4f());
                modelDrawn=true;
            }
            return receivers.getColorTextureView();
        } catch (RuntimeException ex) { disableModels(ex); return null; }
    }
    void disableModels(RuntimeException ex) {
        modelFailed=true; modelAllowed=false;
        PreviewControls.warn("模型受光通道不可用，已回退到场景投光");
        org.slf4j.LoggerFactory.getLogger("PrismWeave").warn("模型受光通道不可用",ex);
    }
    private void freeModels() {
        if (receivers!=null) receivers.destroyBuffers();
        receivers=null; modelDrawn=false;
    }
    long bytes() {
        long total=ParticleMonitor.bytes(receivers,4);
        for (var table:tables) total+=ParticleMonitor.bytes(table,16);
        return total;
    }
    void release() {
        ParticleLayer.Surface.free(tables); freeModels(); count=lastCount=limit=0;
        history=modelAllowed=modelDemand=false; world=null;
    }
    private GpuBufferSlice upload(PrismGraph.Frame f,UeMaterial material,int last) {
        params.clear();
        if(material!=null) material.writeBlockLight(params);
        else {
            params.putFloat(history && lastCount==count?1:0).putFloat(modelDrawn && modelAllowed?1:0);
            params.position(32);
        }
        params.putFloat(dx).putFloat(dy).putFloat(count).putFloat(last);
        return f.encoder().transientMemory().uploadGpu(params.flip(),256,GpuBuffer.USAGE_UNIFORM);
    }
    void draw(PrismGraph.Frame f,UeMaterial material,int slots,GpuBufferSlice vertices,GpuBufferSlice emitter,GpuTextureView positions) {
        if (limit==0 || !material.blockLight().enabled()) return;
        boolean gpu=positions!=null;
        int n=Math.min(WIDTH*ROWS-count,gpu?Math.min(WIDTH,slots):slots);
        if (n<=0) return;
        try {
            var pipe=RenderSystem.getCompiledPipeline(gpu?GPU:CSV);
            if (tables[0]==null) {
                tables[0]=new TextureTarget("Prism lamp positions",WIDTH,ROWS,GpuFormat.RGBA32_FLOAT,null);
                tables[1]=new TextureTarget("Prism lamp scores",WIDTH,ROWS,GpuFormat.RGBA32_FLOAT,null);
                tables[2]=new TextureTarget("Prism lamp shortlist",LANES,1,GpuFormat.RGBA32_FLOAT,null);
                for(int i=3;i<=4;i++) tables[i]=new TextureTarget("Prism lamp winners "+i,LANES,2,GpuFormat.RGBA32_FLOAT,null);
                f.encoder().clearColorTexture(tables[3].getColorTexture(),new org.joml.Vector4f());
            }
            // 只清评分表。空位置的旧坐标没有正分，无法晋级。
            if(count==0) f.encoder().clearColorTexture(tables[1].getColorTexture(),new org.joml.Vector4f());
            var lights=upload(f,material,ROWS);
            var nearest=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            var desc=RenderPassDescriptor.builder(()->"Prism lamp candidates")
                .withColorAttachment(tables[0].getColorTextureView()).withColorAttachment(tables[1].getColorTextureView());
            try (var pass=f.encoder().createRenderPass(desc.build())) {
                pass.setPipeline(pipe);
                pass.setUniform("PrismFrame",f.uniforms());
                pass.setUniform("Projection",f.projection());
                pass.setUniform("BlockLight",lights);
                pass.setUniform("Depth",f.image(DEPTH),nearest);
                if (gpu) {
                    pass.setUniform("Emitter",emitter);
                    pass.setUniform("PositionAge",positions,nearest);
                } else pass.setVertexBuffer(0,vertices);
                if(gpu) pass.draw(n,1,0,0);
                else pass.draw(1,n,0,0);
            }
            count+=n;
        } catch (RuntimeException ex) { disable(ex); }
    }
    void finish(PrismGraph.Frame f) {
        if (count==0) { release(); return; }
        try {
            var lights=upload(f,null,limit);
            var nearest=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            var reduce=RenderSystem.getCompiledPipeline(SHORTLIST);
            var select=RenderSystem.getCompiledPipeline(WINNERS);
            var draw=RenderSystem.getCompiledPipeline(LIGHT);
            try (var pass=f.encoder().createRenderPass(()->"Prism lamp shortlist",tables[2].getColorTextureView(),Optional.empty())) {
                pass.setPipeline(reduce);
                pass.setUniform("BlockLight",lights);
                pass.setUniform("PrismFrame",f.uniforms());
                pass.setUniform("Previous",tables[3].getColorTextureView(),nearest);
                pass.setUniform("Spheres",tables[0].getColorTextureView(),nearest);
                pass.setUniform("Energy",tables[1].getColorTextureView(),nearest);
                pass.draw(3,1,0,0);
            }
            try (var pass=f.encoder().createRenderPass(()->"Prism lamp winners",tables[4].getColorTextureView(),Optional.empty())) {
                pass.setPipeline(select);
                pass.setUniform("BlockLight",lights);
                pass.setUniform("Spheres",tables[0].getColorTextureView(),nearest);
                pass.setUniform("Shortlist",tables[2].getColorTextureView(),nearest);
                pass.draw(3,1,0,0);
            }
            try (var pass=f.encoder().createRenderPass(()->"Prism particle lights",f.image(HDR),Optional.empty())) {
                pass.setPipeline(draw);
                pass.setUniform("PrismFrame",f.uniforms());
                pass.setUniform("Projection",f.projection());
                pass.setUniform("BlockLight",lights);
                pass.setUniform("Scene",f.image(SCENE),nearest);
                pass.setUniform("Depth",f.image(DEPTH),nearest);
                pass.setUniform("Spheres",tables[0].getColorTextureView(),nearest);
                pass.setUniform("Energy",tables[1].getColorTextureView(),nearest);
                pass.setUniform("Winners",tables[4].getColorTextureView(),nearest);
                pass.setUniform("Receivers",modelDrawn && modelAllowed?receivers.getColorTextureView():f.image(SCENE),nearest);
                pass.draw(6*Math.min(count,2*LANES),1,0,0);
            }
            var old=tables[3]; tables[3]=tables[4]; tables[4]=old;
            history=true; lastCount=count; count=0;
            if (!modelDrawn) freeModels();
        } catch (RuntimeException ex) { disable(ex); }
    }
    private void disable(RuntimeException ex) {
        failed=true; release();
        PreviewControls.warn("粒子投光不可用，保留粒子本体");
        org.slf4j.LoggerFactory.getLogger("PrismWeave").warn("粒子投光失败",ex);
    }
}
