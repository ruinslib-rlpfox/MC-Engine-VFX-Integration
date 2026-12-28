package dev.rlpfox.prismweave;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.*;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import java.nio.*;
import java.util.Optional;
import static dev.rlpfox.prismweave.PrismWeave.id;
import static com.mojang.renderpearl.api.pipeline.BlendFactor.*;

/** 每个深度区间独立累计颜色、覆盖、发光与运动。历史始终为原尺寸，不反馈给世界 TAA。 */
final class ParticleTemporal {
    private static final String[] INPUTS={"Accum","Density","Glow","Flow","Moments"};
    private static final String[] PAST={"Past","Past1","Past2","Past3"};
    private static final RenderPipeline RESOLVE=resolve(false,false), UPSAMPLE=resolve(true,false), DETAIL=resolve(true,true);
    private static RenderPipeline resolve(boolean half,boolean fine) {
        var layout=BindGroupLayout.builder().withUniform("ParticleCamera",UniformType.UNIFORM_BUFFER);
        for(var s:INPUTS) layout.withUniform(s,UniformType.COMBINED_IMAGE_SAMPLER);
        for(var s:PAST) layout.withUniform(s,UniformType.COMBINED_IMAGE_SAMPLER);
        var builder=RenderPipeline.builder().withLocation(id(fine?"pipeline/particle_history_detail":half?"pipeline/particle_history_half":"pipeline/particle_history"))
            .withVertexShader(Identifier.fromNamespaceAndPath("minecraft","core/screenquad"))
            .withFragmentShader(id("particle_history")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false);
        if(half) {
            builder.withShaderDefine("PARTICLE_HALF");
            layout.withUniform("Depth",UniformType.COMBINED_IMAGE_SAMPLER);
        }
        if(fine) {
            layout.withUniform("PageInfo",UniformType.UNIFORM_BUFFER);
            builder.withShaderDefine("PARTICLE_FINE");
            for(var s:INPUTS) layout.withUniform("Fine"+s,UniformType.COMBINED_IMAGE_SAMPLER);
        }
        // 世界只写 RGB；历史写入面每次清零，故同一混合规则在其上等价于覆盖 RGBA。
        var blend=Optional.of(new BlendFunction(ONE,ONE_MINUS_SRC_ALPHA,ONE,ZERO));
        return builder.withBindGroupLayout(layout.build())
            .withColorTargetState(0,new ColorTargetState(blend,GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_COLOR))
            .withColorTargetState(1,new ColorTargetState(blend,GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL)).build();
    }
    static void register(RegisterRenderPipelinesEvent event) {
        event.registerOptionalPipeline(RESOLVE);
        event.registerOptionalPipeline(UPSAMPLE);
        event.registerOptionalPipeline(DETAIL);
    }
    private static final class Slice {
        final TextureTarget[] targets=new TextureTarget[INPUTS.length], detail=new TextureTarget[INPUTS.length];
        TextureTarget past,next;
        void prepare(PrismGraph.Frame f,boolean half,int layer) {
            ParticleLayer.Surface.prepare(f,targets,half,INPUTS.length);
            if(past==null) {
                past=new TextureTarget("Prism particle history "+layer,f.width(),f.height(),GpuFormat.RGBA16_FLOAT,null);
                f.encoder().clearColorTexture(past.getColorTexture(),new org.joml.Vector4f());
            }
            if(next==null) next=new TextureTarget("Prism particle next "+layer,f.width(),f.height(),GpuFormat.RGBA16_FLOAT,null);
        }
        void release() {
            ParticleLayer.Surface.free(detail);
            ParticleLayer.Surface.free(targets);
            if(past!=null) past.destroyBuffers();
            if(next!=null) next.destroyBuffers();
            past=next=null;
        }
    }
    private final Slice[] slices={new Slice(),new Slice(),new Slice(),new Slice()};
    void measure(ParticleMonitor.Usage usage) {
        for(var s:slices) {
            usage.surface(s.targets,s.detail);
            usage.history+=ParticleMonitor.bytes(s.past,8)+ParticleMonitor.bytes(s.next,8);
        }
    }
    private final ByteBuffer data=ByteBuffer.allocateDirect(144).order(ByteOrder.nativeOrder());
    private boolean enabled,used,failed,valid,half,showFar;
    private int fineMask;
    private final TextureTarget[] retired=new TextureTarget[4];
    private ParticleAllocation pages;
    long retain(int count,int w,int h,long available) {
        ParticleLayer.Surface.free(retired);
        long bytes=8L*w*h, kept=0;
        for(int i=count;i<bands.count() && kept+bytes<=available;i++) {
            var old=slices[i];
            if(old.past==null) continue;
            retired[i]=old.past; old.past=null; kept+=bytes;
        }
        return kept;
    }
    private boolean fine(int i) { return (fineMask&(1<<i))!=0; }
    void trim(int count,int mask,ParticleLayer owner) {
        fineMask=mask;
        for(int i=0;i<slices.length;i++) {
            if(i>=count) slices[i].release();
            else owner.trimDetail(slices[i].detail,i);
        }
    }
    // 一张历史图会混合多个发射源，不能只让切换材质的那一批拒绝旧颜色。
    private final java.util.ArrayList<UeMaterial> materials=new java.util.ArrayList<>();
    private int submitted;
    void trackMaterial(UeMaterial material) {
        if (submitted==materials.size()) {
            valid=false;
            materials.add(material);
        } else if (materials.set(submitted,material)!=material) valid=false;
        submitted++;
    }
    private float history,reject,dx,dy;
    private ParticleDepth.Bands bands=ParticleDepth.Bands.SINGLE, previous=bands;
    boolean available() { return !failed; }
    void sample(PrismGraph.Frame f,ParticleDepthProbe probe) {
        probe.sample(f,(i,d)->(d?slices[i].detail:slices[i].targets)[2],fineMask!=0,pages);
    }
    void begin(PrismSettings.Snapshot s,TemporalView view,boolean resolved,boolean reduced,int detail,ParticleDepth.Bands next,ParticleAllocation allocation) {
        pages=allocation;
        submitted=0;
        used=false;
        enabled=resolved && !failed;
        if(!enabled || half!=reduced) release();
        half=reduced;
        fineMask=detail;
        valid=enabled && view.particleCamera(data.clear()) && slices[0].past!=null;
        previous=bands;
        bands=next;
        showFar=layers()>1 && s.on(PrismSettings.Key.PARTICLE_FAR_VIEW);
        dx=enabled?view.jitterX():0; dy=enabled?view.jitterY():0;
        history=s.ratio(PrismSettings.Key.HISTORY);
        reject=s.ratio(PrismSettings.Key.REJECTION);
    }
    boolean used() { return used; }
    ParticleDepth.Bands bands() { return bands; }
    int layers() { return bands.count(); }
    GpuTextureView flow() { return slices[showFar?layers()-1:0].targets[3].getColorTextureView(); }
    GpuTextureView moments() { return slices[showFar?layers()-1:0].targets[4].getColorTextureView(); }
    boolean prepare(PrismGraph.Frame f,RenderPipeline candidate) {
        if(!enabled) return false;
        try {
            RenderSystem.getCompiledPipeline(candidate);
            if(fineMask!=0) RenderSystem.getCompiledPipeline(ParticleRenderer.fullTrack(candidate));
            if(used) return true;
            for(int i=0;i<layers();i++) {
                RenderSystem.getCompiledPipeline(fine(i)?DETAIL:half?UPSAMPLE:RESOLVE);
                slices[i].prepare(f,half,i);
                if(fine(i)) ParticleLayer.Surface.prepare(f,slices[i].detail,pages.width(f.width(),f.height(),i),pages.height(f.width(),f.height(),i),INPUTS.length);
            }
            used=true;
            return true;
        } catch(RuntimeException ex) { disable(ex); return false; }
    }
    GpuBufferSlice camera(PrismGraph.Frame f,boolean additive,float elapsed,int layer) {
        int edges=previous.a() | previous.b()<<7 | previous.c()<<14;
        data.clear().position(128).putFloat(edges).putFloat(reject).putFloat(additive?1:0).putFloat(elapsed);
        return f.encoder().transientMemory().uploadGpu(data.flip(),256,GpuBuffer.USAGE_UNIFORM);
    }
    RenderPassDescriptor descriptor(int layer,boolean detail) {
        var d=RenderPassDescriptor.builder(()->"Prism particle flow "+layer);
        var targets=detail?slices[layer].detail:slices[layer].targets;
        for(var target:targets) d.withColorAttachment(target.getColorTextureView());
        return d.build();
    }
    void finish(PrismGraph.Frame f) {
        if(!used) { release(); return; }
        if (materials.size()>submitted) {
            valid=false;
            materials.subList(submitted,materials.size()).clear();
        }
        try {
            var sampler=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
            // 所有层读取同一份旧帧快照。空缺层使用已清零的占位图，并通过掩码禁止采样。
            var past=new TextureTarget[4];
            int sources=0;
            for(int i=0;i<4;i++) {
                past[i]=i<layers()?slices[i].past:retired[i];
                if(valid && i<previous.count() && past[i]!=null) sources|=1<<i;
                if(past[i]==null) past[i]=slices[0].past;
            }
            for(int layer=layers()-1;layer>=0;layer--) {
                boolean fine=fine(layer);
                var pipeline=RenderSystem.getCompiledPipeline(fine?DETAIL:half?UPSAMPLE:RESOLVE);
                var page=fine?ParticleLayer.pageInfo(f,pages.code(f.width(),f.height(),layer)):null;
                // 合成阶段不再需要变换矩阵，首行存放历史源掩码、当前层和边界变动标志。
                data.clear().putFloat(sources).putFloat(layer).putFloat(previous.equals(bands)?0:1);
                data.position(128).putFloat(valid?history:0).putFloat(reject).putFloat(dx).putFloat(dy);
                var info=f.encoder().transientMemory().uploadGpu(data.flip(),256,GpuBuffer.USAGE_UNIFORM);
                var targets=slices[layer].targets;
                var d=RenderPassDescriptor.builder(()->"Prism particle TAA").withColorAttachment(f.image(PrismGraph.Image.HDR))
                    .withColorAttachment(slices[layer].next.getColorTextureView(),Optional.of(new org.joml.Vector4f())).build();
                try(var pass=f.encoder().createRenderPass(d)) {
                    pass.setPipeline(pipeline);
                    pass.setUniform("ParticleCamera",info);
                    for(int i=0;i<INPUTS.length;i++) {
                        pass.setUniform(INPUTS[i],targets[i].getColorTextureView(),sampler);
                        if(fine) pass.setUniform("Fine"+INPUTS[i],slices[layer].detail[i].getColorTextureView(),sampler);
                    }
                    for(int i=0;i<PAST.length;i++) pass.setUniform(PAST[i],past[i].getColorTextureView(),sampler);
                    if(fine) pass.setUniform("PageInfo",page);
                    if(half) pass.setUniform("Depth",f.image(PrismGraph.Image.DEPTH),RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                    pass.draw(3,1,0,0);
                }
            }
            for(int i=0;i<layers();i++) {
                var s=slices[i];
                var temp=s.past; s.past=s.next; s.next=temp;
            }
        } catch(RuntimeException ex) { disable(ex); }
        finally { ParticleLayer.Surface.free(retired); }
    }
    private void disable(RuntimeException ex) {
        failed=true; enabled=false;
        if(!used) release();
        PreviewControls.warn("粒子时间抗锯齿不可用，已切换为空间抗锯齿");
        org.slf4j.LoggerFactory.getLogger("PrismGraph").warn("粒子历史不可用",ex);
    }
    void release() {
        ParticleLayer.Surface.free(retired);
        for(var slice:slices) slice.release();
        materials.clear();
        submitted=0;
        used=valid=false;
    }
}
