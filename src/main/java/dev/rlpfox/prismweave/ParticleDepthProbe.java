package dev.rlpfox.prismweave;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.resources.Identifier;
import java.nio.ByteOrder;
import java.util.Optional;
import static dev.rlpfox.prismweave.PrismWeave.id;

/** 一次只允许一份读回在途；不等显卡，不读整屏，不读取粒子状态。 */
final class ParticleDepthProbe {
    static final RenderPipeline[] PIPES={pipeline(1,false),pipeline(1,true),pipeline(2,false),pipeline(2,true),pipeline(3,false),pipeline(3,true),pipeline(4,false),pipeline(4,true)};
    private static RenderPipeline pipeline(int count,boolean fine) {
        var layout=BindGroupLayout.builder().withUniform("PrismFrame",UniformType.UNIFORM_BUFFER)
            .withUniform("Projection",UniformType.UNIFORM_BUFFER);
        var builder=RenderPipeline.builder().withLocation(id("pipeline/depth_probe_"+count+(fine?"_fine":"")))
            .withVertexShader(Identifier.fromNamespaceAndPath("minecraft","core/screenquad"))
            .withFragmentShader(id("particle_depth")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false);
        if(count==1) builder.withShaderDefine("PROBE_SINGLE");
        if(fine) { builder.withShaderDefine("PROBE_FINE"); layout.withUniform("ProbePages",UniformType.UNIFORM_BUFFER); }
        if(count>=3) builder.withShaderDefine("PROBE_THIRD");
        if(count>=4) builder.withShaderDefine("PROBE_FOURTH");
        for(int i=0;i<count;i++) {
            layout.withUniform("Glow"+i,UniformType.COMBINED_IMAGE_SAMPLER);
            if(fine) layout.withUniform("Fine"+i,UniformType.COMBINED_IMAGE_SAMPLER);
        }
        return builder.withBindGroupLayout(layout.build()).withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.RGBA32_FLOAT,ColorTargetState.WRITE_ALL)).build();
    }
    private final ParticleDepth depth=new ParticleDepth();
    private TextureTarget grid;
    private GpuBuffer readback;
    private GpuFence fence;
    private ParticleDepth.Bands manual=ParticleDepth.Bands.SINGLE;
    private int ticks;
    private boolean failed;
    boolean active() { return manual.count()>1 && !failed; }
    long bytes() { return (grid==null?0:ParticleDepth.BYTES)+(readback==null?0:readback.size()); }
    private boolean schedule,move;
    ParticleDepth.Bands begin(ParticleDepth.Bands fixed,boolean auto,boolean autoLayers,boolean autoEdges) {
        if(!auto || fixed.count()==1 || failed) { release(); return fixed; }
        if(!fixed.equals(manual) || schedule!=autoLayers || move!=autoEdges) {
            release(); manual=fixed; schedule=autoLayers; move=autoEdges;
            depth.reset(fixed,schedule,move);
        }
        var perf=ParticleResourceScheduler.performance();
        depth.cost(perf.gpuMs(),perf.limitMs());
        try {
            if(fence!=null && fence.awaitCompletion(0)) {
                fence.close(); fence=null;
                try(var map=readback.map(true,false)) {
                    depth.accept(map.data().order(ByteOrder.nativeOrder()).asFloatBuffer());
                }
            }
        } catch(RuntimeException ex) { disable(ex); return fixed; }
        return depth.bands();
    }
    interface Source { TextureTarget glow(int index,boolean detail); }
    void sample(PrismGraph.Frame f,Source source,boolean fine,ParticleAllocation pages) {
        if(!active() || fence!=null || ticks++%8!=0) return;
        try {
            int count=depth.bands().count();
            var pipeline=RenderSystem.getCompiledPipeline(PIPES[(count-1)*2+(fine?1:0)]);
            if(grid==null) {
                grid=new TextureTarget("Prism depth probe",ParticleDepth.WIDTH,ParticleDepth.HEIGHT,GpuFormat.RGBA32_FLOAT,null);
                readback=RenderSystem.getDevice().createBuffer(()->"Prism depth samples",GpuBuffer.USAGE_COPY_DST|GpuBuffer.USAGE_MAP_READ,ParticleDepth.BYTES);
            }
            var nearest=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            com.mojang.renderpearl.api.buffers.GpuBufferSlice info=null;
            if(fine) {
                var codes=f.encoder().transientMemory().allocateCpu(16,4).order(ByteOrder.nativeOrder());
                for(int i=0;i<4;i++) codes.putInt(pages.code(f.width(),f.height(),i));
                info=f.encoder().transientMemory().uploadGpu(codes.flip(),256,GpuBuffer.USAGE_UNIFORM);
            }
            try(var pass=f.encoder().createRenderPass(()->"Prism depth probe",grid.getColorTextureView(),Optional.empty())) {
                pass.setPipeline(pipeline);
                if(fine) pass.setUniform("ProbePages",info);
                pass.setUniform("PrismFrame",f.uniforms()); pass.setUniform("Projection",f.projection());
                for(int i=0;i<count;i++) {
                    var base=source.glow(i,false);
                    pass.setUniform("Glow"+i,base.getColorTextureView(),nearest);
                    if(fine) {
                        var detail=source.glow(i,true);
                        pass.setUniform("Fine"+i,(detail==null?base:detail).getColorTextureView(),nearest);
                    }
                }
                pass.draw(3,1,0,0);
            }
            f.encoder().copyTextureToBuffer(grid.getColorTexture(),readback,0,()->{},0);
            fence=f.encoder().createFence();
        } catch(RuntimeException ex) { disable(ex); }
    }
    private void disable(RuntimeException ex) {
        failed=true; release();
        org.slf4j.LoggerFactory.getLogger("PrismGraph").warn("粒子深度取样不可用，改用手动距离",ex);
    }
    void release() {
        manual=ParticleDepth.Bands.SINGLE; ticks=0;
        if(fence!=null) fence.close(); fence=null;
        if(readback!=null) readback.close(); readback=null;
        if(grid!=null) grid.destroyBuffers(); grid=null;
    }
}
