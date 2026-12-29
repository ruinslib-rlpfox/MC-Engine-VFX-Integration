package dev.rlpfox.prismweave;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.*;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.*;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import java.nio.*;
import java.util.Optional;
import static dev.rlpfox.prismweave.PrismWeave.id;

/** 16 位存活掩码、十六路前缀和、点散写。只移动索引，不搬运模拟状态。 */
final class ParticleCompaction implements AutoCloseable {
    private enum Stage {
        MASK(GpuFormat.RGBA32_FLOAT),WORK(GpuFormat.RGBA32_FLOAT),SCAN(GpuFormat.RGBA32_FLOAT),SCATTER(GpuFormat.R32_FLOAT),ARGS(GpuFormat.RGBA32_UINT);
        final RenderPipeline pipe;
        Stage(GpuFormat format) {
            boolean scatter=name().equals("SCATTER");
            var layout=BindGroupLayout.builder().withUniform("ListInfo",UniformType.UNIFORM_BUFFER);
            if (name().equals("MASK") || name().equals("WORK")) {
                if (name().equals("MASK")) for (var n:new String[]{"Projection","PrismFrame"}) layout.withUniform(n,UniformType.UNIFORM_BUFFER);
                layout.withUniform("Emitter",UniformType.UNIFORM_BUFFER);
                for (var n:new String[]{"PositionAge","EventAge","LaunchType"}) layout.withUniform(n,UniformType.COMBINED_IMAGE_SAMPLER);
            } else layout.withUniform("Prefix",UniformType.COMBINED_IMAGE_SAMPLER);
            if(scatter) layout.withUniform("Masks",UniformType.COMBINED_IMAGE_SAMPLER);
            var builder=RenderPipeline.builder().withLocation(id("pipeline/list_"+name().toLowerCase(java.util.Locale.ROOT)))
                .withVertexShader(scatter?id("particle_list"):Identifier.fromNamespaceAndPath("minecraft","core/screenquad"))
                .withFragmentShader(id("particle_list")).withShaderDefine("LIST_"+name())
                .withPrimitiveTopology(scatter?PrimitiveTopology.POINTS:PrimitiveTopology.TRIANGLES).withCull(false)
                .withBindGroupLayout(layout.build()).withColorTargetState(0,new ColorTargetState(Optional.empty(),format,ColorTargetState.WRITE_ALL));
            if(name().equals("MASK") || name().equals("WORK"))
                builder.withColorTargetState(1,new ColorTargetState(Optional.empty(),format,ColorTargetState.WRITE_ALL));
            pipe=builder.build();
        }
    }
    static void register(RegisterRenderPipelinesEvent e) { for(var s:Stage.values()) e.registerOptionalPipeline(s.pipe); }
    private final TextureTarget[] scans=new TextureTarget[2];
    private TextureTarget indices,args,masks;
    private GpuBuffer command;
    long bytes() {
        return ParticleMonitor.bytes(indices,4)+ParticleMonitor.bytes(args,16)+ParticleMonitor.bytes(masks,16)
            +ParticleMonitor.bytes(scans[0],16)+ParticleMonitor.bytes(scans[1],16)+(command==null?0:command.size());
    }
    private static boolean unavailable;
    private int rows;
    record ListDraw(GpuTextureView indices,GpuBuffer buffer,boolean partitioned,boolean detail) {
        GpuBufferSlice command() { return command(0,false); }
        GpuBufferSlice command(int layer,boolean fine) {
            int lane=(partitioned?(detail?layer%2:layer):0)+(fine && detail?2:0);
            return buffer.slice(16L*lane,16L);
        }
    }
    ListDraw build(PrismGraph.Frame frame,GpuBufferSlice emitter,GpuTextureView positions,GpuTextureView events,
                   GpuTextureView launches,int first,int count,int modelVertices,int maximum) {
        return build(frame,emitter,positions,events,launches,first,count,modelVertices,maximum,ParticleDepth.Bands.SINGLE,0,0);
    }
    ListDraw build(PrismGraph.Frame frame,GpuBufferSlice emitter,GpuTextureView positions,GpuTextureView events,
                   GpuTextureView launches,int first,int count,int modelVertices,int maximum,ParticleDepth.Bands bands,int fineMask,int group) {
        boolean detail=fineMask!=0;
        boolean work=modelVertices<0;
        boolean classify=bands.count()>1 || detail;
        // 三个七位距离，高清标志、后两层标志。高清模式每次复用四路扫描，避免额外常驻名单。
        int packed=bands.a() | bands.b()<<7 | bands.c()<<14 | (detail?1<<21:0) | (group>0?1<<22:0) | (fineMask<<23);
        // 小批量直接绘制。内置三级喷泉每批最多 8192 个候选；为这些小批反复
        // 扫描、复制指令再间接绘制，尤其是低帧率补步时，比直接处理更容易阻塞显卡。
        if(unavailable || count<=8192 || !RenderSystem.getDevice().getDeviceInfo().features().drawIndirect()) return null;
        try {
            if (indices==null) {
                for(var s:Stage.values()) RenderSystem.getCompiledPipeline(s.pipe);
                rows=Math.ceilDiv(maximum,1024);
                indices=new TextureTarget("Prism live indices",1024,rows,GpuFormat.R32_FLOAT,null);
                for(int i=0;i<2;i++) scans[i]=new TextureTarget("Prism prefix "+i,256,Math.ceilDiv(maximum,4096),GpuFormat.RGBA32_FLOAT,null);
                masks=new TextureTarget("Prism lane masks",256,Math.ceilDiv(maximum,4096),GpuFormat.RGBA32_FLOAT,null);
                args=new TextureTarget("Prism draw size",4,1,GpuFormat.RGBA32_UINT,null);
                command=RenderSystem.getDevice().createBuffer(()->"Prism indirect",GpuBuffer.USAGE_COPY_DST|GpuBuffer.USAGE_INDIRECT_PARAMETERS,64L);
            }
            var encoder=frame.encoder();
            var nearest=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            int bank=0, stride=1;
            Stage stage=work?Stage.WORK:Stage.MASK;
            while(true) {
                var output=switch(stage){case WORK,MASK,SCAN->scans[bank];case SCATTER->indices;case ARGS->args;};
                var data=encoder.transientMemory().allocateCpu(stage==Stage.MASK?32:16,4).order(ByteOrder.nativeOrder());
                data.putInt(classify?~first:first).putInt(count).putInt(stage==Stage.SCATTER?rows:stride).putInt(classify?packed:modelVertices);
                if(stage==Stage.MASK) for(int i=0;i<4;i++) data.putInt(detail?ParticleRenderer.LAYER.code(i):0);
                var info=encoder.transientMemory().uploadGpu(data.flip(),256,GpuBuffer.USAGE_UNIFORM);
                var pipeline=RenderSystem.getCompiledPipeline(stage.pipe);
                var desc=com.mojang.renderpearl.api.commands.RenderPassDescriptor.builder(stage::name).withColorAttachment(output.getColorTextureView());
                if(stage==Stage.MASK || stage==Stage.WORK) desc.withColorAttachment(masks.getColorTextureView());
                try(var pass=encoder.createRenderPass(desc.build())) {
                    pass.setPipeline(pipeline);
                    pass.setUniform("ListInfo",info);
                    if(stage==Stage.MASK || stage==Stage.WORK || stage==Stage.SCAN)
                        pass.enableScissor(0,0,256,Math.ceilDiv(count,4096));
                    if(stage==Stage.MASK || stage==Stage.WORK) {
                        if (!work) { pass.setUniform("Projection",frame.projection()); pass.setUniform("PrismFrame",frame.uniforms()); }
                        pass.setUniform("Emitter",emitter); pass.setUniform("PositionAge",positions,nearest);
                        pass.setUniform("EventAge",events==null?positions:events,nearest);
                        pass.setUniform("LaunchType",launches==null?positions:launches,nearest);
                    } else pass.setUniform("Prefix",scans[stage==Stage.SCAN?1-bank:bank].getColorTextureView(),nearest);
                    if(stage==Stage.SCATTER) pass.setUniform("Masks",masks.getColorTextureView(),nearest);
                    pass.draw(stage==Stage.SCATTER?count:3,1,0,0);
                }
                if(stage==Stage.ARGS) break;
                if(stage==Stage.SCATTER) { stage=Stage.ARGS; continue; }
                if(stage==Stage.SCAN) stride*=16;
                if(stride<Math.ceilDiv(count,16)) { stage=Stage.SCAN; bank=1-bank; }
                else stage=Stage.SCATTER;
            }
            encoder.copyTextureToBuffer(args.getColorTexture(),command,0L,()->{},0);
            return new ListDraw(indices.getColorTextureView(),command,bands.count()>1,detail);
        } catch(RuntimeException ex) {
            unavailable=true;
            org.slf4j.LoggerFactory.getLogger("PrismGraph").warn("间接绘制不可用，改用直接绘制",ex);
            close();
            return null;
        }
    }
    @Override public void close() {
        if(masks!=null) masks.destroyBuffers();
        masks=null;
        for(int i=0;i<2;i++){ if(scans[i]!=null) scans[i].destroyBuffers(); scans[i]=null; }
        if(indices!=null) indices.destroyBuffers();
        if(args!=null) args.destroyBuffers();
        if(command!=null) command.close();
        indices=args=null; command=null;
    }
}
