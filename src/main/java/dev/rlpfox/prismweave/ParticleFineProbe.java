package dev.rlpfox.prismweave;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.*;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.*;
import java.nio.ByteOrder;
import java.util.Optional;
import static dev.rlpfox.prismweave.PrismWeave.id;
import static com.mojang.renderpearl.api.pipeline.BlendFactor.ONE;

/** 不依赖间接绘制支持。低频投影精灵中心，每次只读 16×65 个像素，绝不等待显卡。 */
final class ParticleFineProbe {
    static final RenderPipeline GPU=pipeline(true), CSV=pipeline(false);
    private static RenderPipeline pipeline(boolean gpu) {
        var layout=BindGroupLayout.builder().withUniform("PrismFrame",UniformType.UNIFORM_BUFFER)
            .withUniform("Projection",UniformType.UNIFORM_BUFFER);
        var builder=RenderPipeline.builder().withLocation(id(gpu?"pipeline/fine_gpu":"pipeline/fine_csv"))
            .withVertexShader(id(gpu?"gpu_sprite":"niagara")).withShaderDefine("PARTICLE_DEMAND")
            .withFragmentShader(id("particle_demand")).withPrimitiveTopology(PrimitiveTopology.POINTS).withCull(false);
        if(gpu) {
            layout.withUniform("Emitter",UniformType.UNIFORM_BUFFER);
            for(String n:new String[]{"PositionAge","EventAge","LaunchType"}) layout.withUniform(n,UniformType.COMBINED_IMAGE_SAMPLER);
        } else builder.withShaderDefine("CSV_INSTANCE").withVertexBinding(0,ParticleRenderer.csvFormat());
        return builder.withBindGroupLayout(layout.build()).withColorTargetState(new ColorTargetState(
            Optional.of(new BlendFunction(ONE,ONE,ONE,ONE)),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL)).build();
    }
    final ParticleAllocation requests=new ParticleAllocation();
    private TextureTarget bins;
    private GpuBuffer readback;
    private GpuFence fence;
    private int ticks;
    private boolean failed,collect,written;
    long bytes() { return (bins==null?0:ParticleAllocation.BYTES)+(readback==null?0:readback.size()); }
    int begin(boolean enabled,ParticleDepth.Bands bands,int width,int height,long pixels) {
        if(!enabled) { release(); return 0; }
        if(failed) return requests.plan(bands,true,width,height,pixels);
        try {
            if(fence!=null && fence.awaitCompletion(0)) {
                fence.close(); fence=null;
                try(var map=readback.map(true,false)) {
                    requests.accept(map.data().order(ByteOrder.nativeOrder()).asShortBuffer());
                }
            }
            written=false;
            collect=fence==null && ticks++%8==0;
            return requests.plan(bands,false,width,height,pixels);
        } catch(RuntimeException ex) { disable(ex); return requests.plan(bands,true,width,height,pixels); }
    }
    void inspect(PrismGraph.Frame f,int count,int first,GpuBufferSlice vertices,GpuBufferSlice emitter,
                 GpuTextureView positions,GpuTextureView events,GpuTextureView launches) {
        if(!collect) return;
        try {
            boolean gpu=positions!=null;
            var pipeline=RenderSystem.getCompiledPipeline(gpu?GPU:CSV);
            if(bins==null) {
                bins=new TextureTarget("Prism fine demand",ParticleAllocation.BINS,1,GpuFormat.RGBA16_FLOAT,null);
                readback=RenderSystem.getDevice().createBuffer(()->"Prism fine demand",GpuBuffer.USAGE_COPY_DST|GpuBuffer.USAGE_MAP_READ,ParticleAllocation.BYTES);
            }
            if(!written) f.encoder().clearColorTexture(bins.getColorTexture(),new org.joml.Vector4f());
            try(var pass=f.encoder().createRenderPass(()->"Prism fine demand",bins.getColorTextureView(),Optional.empty())) {
                pass.setPipeline(pipeline);
                pass.setUniform("PrismFrame",f.uniforms()); pass.setUniform("Projection",f.projection());
                if(gpu) {
                    var nearest=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
                    pass.setUniform("Emitter",emitter);
                    pass.setUniform("PositionAge",positions,nearest);
                    pass.setUniform("EventAge",events,nearest);
                    pass.setUniform("LaunchType",launches,nearest);
                    pass.draw(count/6,1,first/6,0);
                } else { pass.setVertexBuffer(0,vertices); pass.draw(1,count,0,0); }
            }
            written=true;
        } catch(RuntimeException ex) { disable(ex); }
    }
    void finish(PrismGraph.Frame f,boolean sprites) {
        if(!sprites) { release(); return; }
        if(!written) return;
        try {
            f.encoder().copyTextureToBuffer(bins.getColorTexture(),readback,0,()->{},0);
            fence=f.encoder().createFence(); written=false;
        } catch(RuntimeException ex) { disable(ex); }
    }
    private void disable(RuntimeException ex) {
        failed=true; collect=written=false;
        org.slf4j.LoggerFactory.getLogger("PrismGraph").warn("高清需求取样不可用，改为按显存余量分配",ex);
    }
    void release() {
        if(fence!=null) fence.close(); fence=null;
        if(readback!=null) readback.close(); readback=null;
        if(bins!=null) bins.destroyBuffers(); bins=null;
        ticks=0; collect=written=false; requests.reset();
    }
}
