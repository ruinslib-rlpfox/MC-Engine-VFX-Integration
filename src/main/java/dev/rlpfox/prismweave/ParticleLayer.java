package dev.rlpfox.prismweave;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.resources.Identifier;
import java.nio.ByteBuffer;
import java.util.Optional;
import static dev.rlpfox.prismweave.PrismWeave.id;
import static dev.rlpfox.prismweave.PrismGraph.Image.*;
import static com.mojang.renderpearl.api.pipeline.BlendFactor.*;

/** 每层分开存颜色、厚度、发光；半尺寸通道按世界深度恢复，高清通道直接采样。 */
final class ParticleLayer {
    static final RenderPipeline RESOLVE=resolve(false,false), UPSAMPLE=resolve(true,false), DETAIL=resolve(true,true);
    private static RenderPipeline resolve(boolean half,boolean fine) {
        var layout=BindGroupLayout.builder();
        for(String name:INPUTS()) layout.withUniform(name,UniformType.COMBINED_IMAGE_SAMPLER);
        var builder=RenderPipeline.builder().withLocation(id(fine?"pipeline/particle_detail":half?"pipeline/particle_upscale":"pipeline/particle_resolve"))
            .withVertexShader(Identifier.fromNamespaceAndPath("minecraft","core/screenquad"))
            .withFragmentShader(id("particle_resolve")).withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false);
        if (half) {
            builder.withShaderDefine("PARTICLE_HALF");
            layout.withUniform("Depth",UniformType.COMBINED_IMAGE_SAMPLER);
        }
        if(fine) {
            builder.withShaderDefine("PARTICLE_FINE");
            layout.withUniform("PageInfo",UniformType.UNIFORM_BUFFER);
            for(String n:INPUTS()) layout.withUniform("Fine"+n,UniformType.COMBINED_IMAGE_SAMPLER);
        }
        return builder.withBindGroupLayout(layout.build())
            .withColorTargetState(new ColorTargetState(Optional.of(new BlendFunction(ONE,ONE_MINUS_SRC_ALPHA,ZERO,ONE)),
                GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL)).build();
    }
    private static String[] INPUTS() { return new String[]{"Accum","Density","Glow"}; }
    final ParticleTemporal time=new ParticleTemporal();
    boolean enabled() { return enabled; }
    boolean half() { return half; }
    private boolean scalable;
    void submitted() { scalable=enabled; }
    boolean scalable() { return scalable && enabled; }
    private final Surface[] layers={new Surface(),new Surface(),new Surface(),new Surface()};
    private final ParticleDepthProbe probe=new ParticleDepthProbe();
    private ParticleDepth.Bands bands=ParticleDepth.Bands.SINGLE;
    final ParticleFineProbe demand=new ParticleFineProbe();
    final ParticleAllocation pages=demand.requests;
    private int fineMask,width,height;
    int code(int layer) { return pages.code(width,height,layer); }
    static com.mojang.renderpearl.api.buffers.GpuBufferSlice pageInfo(PrismGraph.Frame f,int code) {
        var b=f.encoder().transientMemory().allocateCpu(16,4).order(java.nio.ByteOrder.nativeOrder());
        b.putInt(f.width()).putInt(f.height()).putInt(code).putInt(0);
        return f.encoder().transientMemory().uploadGpu(b.flip(),256,com.mojang.renderpearl.api.buffers.GpuBuffer.USAGE_UNIFORM);
    }
    private boolean sprites;
    ParticleDepth.Bands bands() { return bands; }
    int fineMask() { return fineMask; }
    boolean fine(int layer) { return (fineMask&(1<<layer))!=0; }
    int layers() { return bands.count(); }
    // 即使临时收缩到单层，也要让纯发光场景继续参与取样，才能恢复多层。
    boolean layered() { return plan.layers()>1; }
    private RenderPipeline resolvePipe(int layer) { return fine(layer)?DETAIL:half?UPSAMPLE:RESOLVE; }
    // 前三个目标依次为加权颜色、光学厚度和发光，高清通道可另外记录运动。
    static final class Surface {
        final TextureTarget[] base=new TextureTarget[3], detail=new TextureTarget[3];
        static void prepare(PrismGraph.Frame f,TextureTarget[] targets,boolean half,int count) {
            int div=half?2:1;
            prepare(f,targets,Math.ceilDiv(f.width(),div),Math.ceilDiv(f.height(),div),count);
        }
        static void prepare(PrismGraph.Frame f,TextureTarget[] targets,int w,int h,int count) {
            var zero=new org.joml.Vector4f();
            for(int i=0;i<count;i++) {
                if(targets[i]==null) targets[i]=new TextureTarget("Prism particle channel "+i,w,h,
                    ParticleMemory.channelBytes(i)==4?GpuFormat.RG16_FLOAT:GpuFormat.RGBA16_FLOAT,null);
                f.encoder().clearColorTexture(targets[i].getColorTexture(),zero);
            }
        }
        static void free(TextureTarget[] targets) {
            for(int i=0;i<targets.length;i++) {
                if(targets[i]!=null) targets[i].destroyBuffers();
                targets[i]=null;
            }
        }
        void release() { free(base); free(detail); }
    }
    private boolean enabled,used,aa,failed,half;
    private float dx,dy;
    private ParticleMemory plan=ParticleMemory.DIRECT;
    private long budget,state,screen;
    private boolean limited;
    int fineLists;
    private final ParticleMonitor monitor=new ParticleMonitor();
    ParticleMonitor.Sample sample() { return monitor.latest(); }
    void measure(boolean suspend) {
        if(suspend) { monitor.reset(); return; }
        var usage=new ParticleMonitor.Usage();
        GpuEmitter.measure(usage);
        for(var layer:layers) usage.surface(layer.base,layer.detail);
        time.measure(usage);
        usage.probe=probe.bytes()+demand.bytes()+ParticleRenderer.LIGHTS.bytes();
        boolean drawn=used || time.used();
        var active=time.used()?time.bands():used?bands:ParticleDepth.Bands.SINGLE;
        monitor.publish(usage,budget,state+(drawn?screen:0),limited,drawn && plan.fine(),active,probe.active(),fineLists,
            time.used()?"时间":used?"空间":"直绘或空闲",pages.allocated,pages.wanted,plan.layers());
    }
    boolean reserve(PrismGraph.Frame f,PrismSettings.Snapshot s,long cap,long reserved) {
        budget=cap; state=reserved; fineLists=0;
        boolean draw=!s.on(PrismSettings.Key.DIFF);
        boolean spatial=draw && !failed && s.on(PrismSettings.Key.PARTICLE_OIT);
        boolean track=draw && time.available() && s.temporal() && s.on(PrismSettings.Key.PARTICLE_AA) && s.on(PrismSettings.Key.PARTICLE_TAA);
        boolean reduced=spatial && (s.autoScale()?ParticleResourceScheduler.autoHalf():s.on(PrismSettings.Key.PARTICLE_HALF));
        boolean dual=(track || spatial) && s.on(PrismSettings.Key.PARTICLE_DUAL);
        var requested=new ParticleMemory(spatial,track,reduced,reduced && s.on(PrismSettings.Key.PARTICLE_FINE),dual?s.get(PrismSettings.Key.PARTICLE_LAYERS):1,
            dual && (s.on(PrismSettings.Key.PARTICLE_AUTO_DEPTH) || s.on(PrismSettings.Key.PARTICLE_AUTO_LAYERS)));
        var next=requested.sparse(f.width(),f.height(),budget-state);
        limited=!next.equals(requested);
        if(!next.equals(plan) || width!=f.width() || height!=f.height()) releaseLayers();
        plan=next; width=f.width(); height=f.height();
        var fixed=ParticleDepth.Bands.fixed(s.get(PrismSettings.Key.PARTICLE_SPLIT),plan.layers());
        bands=probe.begin(fixed,plan.adaptive(),s.on(PrismSettings.Key.PARTICLE_AUTO_LAYERS),s.on(PrismSettings.Key.PARTICLE_AUTO_DEPTH));
        long base=plan.reserved(width,height,layers(),0);
        int stride=plan.stride();
        // 收层只留一帧的旧颜色，优先于高清页预留，旧运动和写入面立即归还。
        if(plan.temporal()) base+=time.retain(layers(),width,height,budget-state-base);
        fineMask=demand.begin(plan.fine(),bands,width,height,(budget-state-base)/stride);
        limited|=pages.allocated<pages.wanted;
        screen=base+pages.pixels(width,height)*stride;
        // 模拟之前先归还多余的层和高清通道，不同时持有两套全屏资源。
        trim();
        return plan.temporal();
    }
    void begin(PrismSettings.Snapshot s,TemporalView view,boolean resolved) {
        dx=resolved?view.jitterX():0; dy=resolved?view.jitterY():0;
        ParticleRenderer.LIGHTS.begin(s,dx,dy);
        aa=s.on(PrismSettings.Key.PARTICLE_AA);
        scalable=used=false;
        enabled=plan.spatial() && !failed;
        boolean tracked=resolved && plan.temporal() && time.available();
        sprites=false;
        half=plan.half();
        if(tracked) releaseSpatial();
        time.begin(s,view,tracked,half,fineMask,bands,pages);
    }
    private void trim() {
        for(int i=0;i<layers.length;i++) {
            if(i>=layers()) layers[i].release();
            else trimDetail(layers[i].detail,i);
        }
        time.trim(layers(),fineMask,this);
    }
    void trimDetail(TextureTarget[] detail,int i) {
        if(!fine(i) || detail[0]!=null && (detail[0].width!=pages.width(width,height,i) || detail[0].height!=pages.height(width,height,i))) Surface.free(detail);
    }
    void sprite() { sprites=true; }
    void append(ByteBuffer b) { b.putFloat(dx).putFloat(dy).putFloat(aa?1:0).putFloat(0); }
    boolean prepare(PrismGraph.Frame f) {
        if (!enabled || used) return enabled;
        // 时间模式下所有可分层的材质共用时间目标。中途失效时不能同时再分配一套空间目标。
        if(time.used()) return false;
        time.release();
        try {
            for(int k=0;k<layers();k++) {
                RenderSystem.getCompiledPipeline(resolvePipe(k));
                Surface.prepare(f,layers[k].base,half,3);
                if(fine(k)) Surface.prepare(f,layers[k].detail,pages.width(width,height,k),pages.height(width,height,k),3);
            }
            used=true;
            return true;
        } catch (RuntimeException ex) { disable(ex); return false; }
    }
    RenderPassDescriptor descriptor(int layer,boolean detail) {
        var d=RenderPassDescriptor.builder(() -> "Prism transparent particles "+layer);
        var targets=detail?layers[layer].detail:layers[layer].base;
        for(int i=0;i<3;i++) d.withColorAttachment(targets[i].getColorTextureView());
        return d.build();
    }
    void finish(PrismGraph.Frame f) {
        ParticleRenderer.LIGHTS.finish(f);
        demand.finish(f,sprites);
        if(!sprites) { fineMask=0; trim(); screen=plan.reserved(width,height,layers(),0); }
        if(time.used()) time.sample(f,probe);
        else if(used) probe.sample(f,(i,d)->(d?layers[i].detail:layers[i].base)[2],fineMask!=0,pages);
        else probe.release();
        time.finish(f);
        if (!used) { releaseSpatial(); return; }
        try {
            var sampler=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            var names=INPUTS();
            for(int k=layers()-1;k>=0;k--) {
                var pipe=RenderSystem.getCompiledPipeline(resolvePipe(k));
                boolean fine=fine(k);
                var info=fine?pageInfo(f,code(k)):null;
                try (var pass=f.encoder().createRenderPass(() -> "Prism transparent resolve",f.image(HDR),Optional.empty())) {
                    pass.setPipeline(pipe);
                    if(fine) pass.setUniform("PageInfo",info);
                    for(int i=0;i<3;i++) {
                        pass.setUniform(names[i],layers[k].base[i].getColorTextureView(),sampler);
                        if(fine) pass.setUniform("Fine"+names[i],layers[k].detail[i].getColorTextureView(),sampler);
                    }
                    if(half) pass.setUniform("Depth",f.image(DEPTH),sampler);
                    pass.draw(3,1,0,0);
                }
            }
        } catch (RuntimeException ex) { disable(ex); }
    }
    void disable(RuntimeException ex) {
        enabled=false; failed=true;
        PreviewControls.warn("半透明分层不可用，已回退到普通混合");
        org.slf4j.LoggerFactory.getLogger("PrismGraph").warn("粒子分层不可用",ex);
        if (!used) releaseSpatial();
    }
    void release() { ParticleRenderer.LIGHTS.release(); releaseLayers(); }
    private void releaseLayers() { fineMask=0; demand.release(); probe.release(); time.release(); releaseSpatial(); }
    private void releaseSpatial() {
        for(var layer:layers) layer.release();
        used=false;
    }
}
