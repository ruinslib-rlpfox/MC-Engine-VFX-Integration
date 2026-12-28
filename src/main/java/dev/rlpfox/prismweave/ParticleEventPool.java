package dev.rlpfox.prismweave;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import java.util.Optional;
import static dev.rlpfox.prismweave.PrismWeave.id;

/** 每次播放独占一份有界事件池。旧队列在整步提交前只读，订阅者只看提交后的队列。 */
final class ParticleEventPool implements AutoCloseable {
    private enum Phase {
        MOTION_ONLY(false,false,2), DIRECT(true,false,4), STAGE_EVENTS(false,false,4), EVENT_POOL(true,true,2);
        final RenderPipeline pipeline, sparse;
        final boolean history, gather;
        Phase(boolean history,boolean gather,int outputs) {
            this.history=history;
            this.gather=gather;
            pipeline=build(outputs,false);
            sparse=build(outputs,true);
        }
        private RenderPipeline build(int outputs,boolean work) {
            var layout=BindGroupLayout.builder().withUniform("Emitter",UniformType.UNIFORM_BUFFER);
            for (String key:new String[]{"OldPosition","OldVelocity","SourceEvent","SourceLaunch"})
                layout.withUniform(key,UniformType.COMBINED_IMAGE_SAMPLER);
            if (history) layout.withUniform("OldEvent",UniformType.COMBINED_IMAGE_SAMPLER)
                .withUniform("OldLaunch",UniformType.COMBINED_IMAGE_SAMPLER);
            if (gather) layout.withUniform("PublishedEvent",UniformType.COMBINED_IMAGE_SAMPLER)
                .withUniform("PublishedLaunch",UniformType.COMBINED_IMAGE_SAMPLER);
            var state=new ColorTargetState(Optional.empty(),GpuFormat.RGBA32_FLOAT,ColorTargetState.WRITE_ALL);
            if(work) layout.withUniform("WorkList",UniformType.COMBINED_IMAGE_SAMPLER);
            var builder=RenderPipeline.builder().withLocation(id("pipeline/niagara_"+name().toLowerCase(java.util.Locale.ROOT)+(work?"_work":"")))
                .withVertexShader(work?id("particle_work"):Identifier.fromNamespaceAndPath("minecraft","core/screenquad"))
                .withFragmentShader(id("gpu_simulate")).withShaderDefine(name())
                .withPrimitiveTopology(work?PrimitiveTopology.POINTS:PrimitiveTopology.TRIANGLES).withCull(false)
                .withBindGroupLayout(layout.build()).withColorTargetState(0,state).withColorTargetState(1,state);
            if (outputs==4) builder.withColorTargetState(2,state).withColorTargetState(3,state);
            return builder.build();
        }
    }
    static void register(RegisterRenderPipelinesEvent event) {
        for (var phase:Phase.values()) {
            event.registerOptionalPipeline(phase.pipeline);
            event.registerOptionalPipeline(phase.sparse);
        }
    }
    private static boolean sparseFailed;
    private ParticleSimulation.Layout layout;
    private void clearEvents(PrismGraph.Frame f,int index) {
        if(events[index]==null) return;
        f.encoder().clearColorTexture(events[index].getColorTexture(),new org.joml.Vector4f(0,0,0,-1));
        f.encoder().clearColorTexture(launches[index].getColorTexture(),new org.joml.Vector4f());
    }
    void reset(PrismGraph.Frame f) { clearEvents(f,0); clearEvents(f,1); }
    private final TextureTarget[] events=new TextureTarget[2], launches=new TextureTarget[2];
    private TextureTarget posted, impulse;
    long bytes() {
        long n=ParticleMonitor.bytes(posted,16)+ParticleMonitor.bytes(impulse,16);
        for(int i=0;i<2;i++) n+=ParticleMonitor.bytes(events[i],16)+ParticleMonitor.bytes(launches[i],16);
        return n;
    }
    private Phase phase;
    private int current;
    static TextureTarget create(String name,ParticleSimulation.Grid grid) {
        return new TextureTarget("Prism "+name,grid.width(),grid.height(),GpuFormat.RGBA32_FLOAT,null);
    }
    void allocate(PrismGraph.Frame frame,ParticleSimulation.Layout layout) {
        this.layout=layout;
        current=0;
        phase=layout.lanes()==0?Phase.MOTION_ONLY:layout.staged()?Phase.STAGE_EVENTS:Phase.DIRECT;
        if (layout.events()==null) return;
        for (int i=0;i<2;i++) {
            events[i]=create("event "+i,layout.events());
            launches[i]=create("launch "+i,layout.events());
        }
        if (layout.staged()) {
            posted=create("pending event",layout.motion());
            impulse=create("pending launch",layout.motion());
        }
    }
    GpuTextureView events(GpuTextureView fallback) { return events[current]==null?fallback:events[current].getColorTextureView(); }
    GpuTextureView launches(GpuTextureView fallback) { return launches[current]==null?fallback:launches[current].getColorTextureView(); }
    private ParticleCompaction.ListDraw work(PrismGraph.Frame f,GpuBufferSlice params,ParticleEventPool source,
            GpuTextureView position,ParticleCompaction compact,int slots,int maximum) {
        if(source==null || slots<2048 || sparseFailed) return null;
        try {
            RenderSystem.getCompiledPipeline(phase.sparse);
            if(layout.staged()) RenderSystem.getCompiledPipeline(Phase.EVENT_POOL.sparse);
        } catch(RuntimeException ex) {
            sparseFailed=true;
            org.slf4j.LoggerFactory.getLogger("PrismGraph").warn("稀疏模拟不可用，回退至完整模拟",ex);
            return null;
        }
        return compact.build(f,params,position,events(position),source.launches(position),0,slots,-Math.max(1,layout.lanes()),maximum);
    }
    void step(PrismGraph.Frame frame,GpuBufferSlice params,ParticleEventPool source,GpuTextureView position,
              GpuTextureView velocity,GpuTextureView nextPosition,GpuTextureView nextVelocity,
              ParticleCompaction compact,int slots,int maximum,boolean reset) {
        var list=reset?null:work(frame,params,source,position,compact,slots,maximum);
        if(list!=null) {
            // 跳过的槽必须保持死亡；速度的 w 分量保存代数和队列游标，不能随位置一起清零。
            frame.encoder().clearColorTexture(nextPosition.texture(),new org.joml.Vector4f(0,0,0,-1));
            frame.encoder().copyTextureToTexture(velocity.texture(),nextVelocity.texture(),0,0,0,0,0,layout.motion().width(),layout.motion().height());
            clearEvents(frame,1-current);
        }
        ParticleResourceScheduler.simulated(slots,list!=null);
        var motion=RenderPassDescriptor.builder(() -> "Prism motion").withColorAttachment(nextPosition).withColorAttachment(nextVelocity);
        int next=1-current;
        if (phase==Phase.DIRECT) motion.withColorAttachment(events[next].getColorTextureView()).withColorAttachment(launches[next].getColorTextureView());
        if (phase==Phase.STAGE_EVENTS) motion.withColorAttachment(posted.getColorTextureView()).withColorAttachment(impulse.getColorTextureView());
        run(frame,params,source,position,velocity,phase,motion.build(),list,slots);
        if (phase==Phase.STAGE_EVENTS) {
            var queue=RenderPassDescriptor.builder(() -> "Prism event pool").withColorAttachment(events[next].getColorTextureView())
                .withColorAttachment(launches[next].getColorTextureView()).build();
            run(frame,params,source,position,velocity,Phase.EVENT_POOL,queue,list,slots*layout.lanes());
        }
        current=next;
    }
    private void run(PrismGraph.Frame frame,GpuBufferSlice params,ParticleEventPool source,GpuTextureView position,
                     GpuTextureView velocity,Phase stage,RenderPassDescriptor descriptor,ParticleCompaction.ListDraw list,int cells) {
        var sampler=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        var pipeline=RenderSystem.getCompiledPipeline(list==null?stage.pipeline:stage.sparse);
        try (var pass=frame.encoder().createRenderPass(descriptor)) {
            pass.setPipeline(pipeline);
            pass.setUniform("Emitter",params);
            pass.setUniform("OldPosition",position,sampler);
            pass.setUniform("OldVelocity",velocity,sampler);
            pass.setUniform("SourceEvent",source==null?position:source.events(position),sampler);
            pass.setUniform("SourceLaunch",source==null?velocity:source.launches(velocity),sampler);
            if (stage.history) {
                pass.setUniform("OldEvent",events(position),sampler);
                pass.setUniform("OldLaunch",launches(velocity),sampler);
            }
            if (stage.gather) {
                pass.setUniform("PublishedEvent",posted.getColorTextureView(),sampler);
                pass.setUniform("PublishedLaunch",impulse.getColorTextureView(),sampler);
            }
            if (list!=null) {
                pass.setUniform("WorkList",list.indices(),sampler);
                pass.drawIndirect(list.command(),1);
            } else {
                var grid=stage.gather?layout.events():layout.motion();
                if(cells<grid.cells()) pass.enableScissor(0,0,grid.width(),Math.ceilDiv(cells,grid.width()));
                pass.draw(3,1,0,0);
            }
        }
    }
    @Override public void close() {
        for (int i=0;i<2;i++) {
            if (events[i]!=null) events[i].destroyBuffers();
            if (launches[i]!=null) launches[i].destroyBuffers();
            events[i]=launches[i]=null;
        }
        if (posted!=null) posted.destroyBuffers();
        if (impulse!=null) impulse.destroyBuffers();
        posted=impulse=null;
    }
}
