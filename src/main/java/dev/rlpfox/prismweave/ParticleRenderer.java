package dev.rlpfox.prismweave;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.*;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.*;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import java.nio.*;
import java.util.Optional;
import static dev.rlpfox.prismweave.PrismWeave.id;
import static dev.rlpfox.prismweave.PrismGraph.Image.*;
import static com.mojang.renderpearl.api.pipeline.BlendFactor.*;

/** CSV and GPU emitters share the exact same fragment shader and material layout. */
final class ParticleRenderer {
    static final ParticleLayer LAYER = new ParticleLayer();
    static final ParticleBlockLights LIGHTS = new ParticleBlockLights();
    private static final ByteBuffer LIGHT = ByteBuffer.allocateDirect(UeMaterial.LIGHT_BYTES).order(ByteOrder.nativeOrder());
    private static final ByteBuffer PARAMS = ByteBuffer.allocateDirect(UeMaterial.GPU_BYTES+32).order(ByteOrder.nativeOrder());
    private static final RenderPipeline[] WEIGHTED = {pipeline(false,false,0,true),pipeline(true,false,0,true),pipeline(true,false,1,true),pipeline(true,false,2,true)};
    private static final RenderPipeline[] PIPES = {pipeline(false, false), pipeline(false, true), pipeline(true, false), pipeline(true, true)};
    private static final RenderPipeline[] MODELS = {pipeline(true,false,1),pipeline(true,true,1),pipeline(true,false,2),pipeline(true,true,2)};
    private static final RenderPipeline[] TRACK={pipeline(false,false,0,false,true),pipeline(true,false,0,false,true),pipeline(true,false,1,false,true),pipeline(true,false,2,false,true)};
    private static final RenderPipeline[] HALF=halfPipelines(false), HALF_TRACK=halfPipelines(true);
    private static RenderPipeline[] halfPipelines(boolean tracked) {
        var pipes=new RenderPipeline[4];
        for (int i=0;i<4;i++) pipes[i]=pipeline(i!=0,false,Math.max(0,i-1),!tracked,tracked,true);
        return pipes;
    }
    static RenderPipeline fullTrack(RenderPipeline half) {
        for(int i=0;i<HALF_TRACK.length;i++) if(half==HALF_TRACK[i]) return TRACK[i];
        return half;
    }
    record Batch(ParticleCompaction compact,int maximum,GpuTextureView previous,float elapsed,float studioTime,FxTimeline.Track track) {}
    private static final ByteBuffer APPEARANCE = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder());
    static VertexFormat csvFormat() {
        return VertexFormat.builder(1).addAttribute("Center",GpuFormat.RGBA32_FLOAT)
            .addAttribute("Axes",GpuFormat.RGBA32_FLOAT).addAttribute("Tint",GpuFormat.RGBA32_FLOAT)
            .addAttribute("PriorCenter",GpuFormat.RGBA32_FLOAT).addAttribute("PriorAxes",GpuFormat.RGBA32_FLOAT).build();
    }
    static void register(RegisterRenderPipelinesEvent event) {
        event.registerOptionalPipeline(ParticleBlockLights.CSV);
        event.registerOptionalPipeline(ParticleBlockLights.GPU);
        event.registerOptionalPipeline(ParticleBlockLights.SHORTLIST);
        event.registerOptionalPipeline(ParticleBlockLights.WINNERS);
        event.registerOptionalPipeline(ParticleBlockLights.LIGHT);
        event.registerOptionalPipeline(ParticleFineProbe.GPU);
        event.registerOptionalPipeline(ParticleFineProbe.CSV);
        for (var pipeline : PIPES) event.registerOptionalPipeline(pipeline);
        for (var pipeline : MODELS) event.registerOptionalPipeline(pipeline);
        for (var pipeline : WEIGHTED) event.registerOptionalPipeline(pipeline);
        event.registerOptionalPipeline(ParticleLayer.RESOLVE);
        event.registerOptionalPipeline(ParticleLayer.UPSAMPLE);
        event.registerOptionalPipeline(ParticleLayer.DETAIL);
        for (var pipeline:HALF) event.registerOptionalPipeline(pipeline);
        for (var pipeline:HALF_TRACK) event.registerOptionalPipeline(pipeline);
        for (var pipeline:TRACK) event.registerOptionalPipeline(pipeline);
        for(var pipe:ParticleDepthProbe.PIPES) event.registerOptionalPipeline(pipe);
        ParticleCompaction.register(event);
        ParticleTemporal.register(event);
    }
    private static RenderPipeline pipeline(boolean gpu, boolean additive) { return pipeline(gpu,additive,0); }
    private static RenderPipeline pipeline(boolean gpu, boolean additive, int mesh) { return pipeline(gpu,additive,mesh,false); }
    private static RenderPipeline pipeline(boolean gpu, boolean additive, int mesh,boolean weighted) { return pipeline(gpu,additive,mesh,weighted,false); }
    private static RenderPipeline pipeline(boolean gpu, boolean additive, int mesh,boolean weighted,boolean tracked) {
        return pipeline(gpu,additive,mesh,weighted,tracked,false);
    }
    private static RenderPipeline pipeline(boolean gpu, boolean additive, int mesh,boolean weighted,boolean tracked,boolean half) {
        var layout = BindGroupLayout.builder()
            .withUniform("PrismFrame", UniformType.UNIFORM_BUFFER)
            .withUniform("Projection", UniformType.UNIFORM_BUFFER)
            .withUniform("ParticleMaterial", UniformType.UNIFORM_BUFFER)
            .withUniform("ParticleLighting", UniformType.UNIFORM_BUFFER)
            .withUniform("Depth", UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("SpriteMap", UniformType.COMBINED_IMAGE_SAMPLER);
        var builder = RenderPipeline.builder()
            .withLocation(id("pipeline/niagara_" + (mesh>0 ? "mesh"+mesh : gpu ? "gpu" : "csv") + (tracked ? "_tracked" : weighted ? "_weighted" : additive ? "_add" : "_alpha") + (half?"_half":"")))
            .withVertexShader(id(mesh>0 ? "animated_mesh" : gpu ? "gpu_sprite" : "niagara")).withFragmentShader(id("niagara"))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false);
        if (half) builder.withShaderDefine("PARTICLE_HALF");
        if (tracked) {
            builder.withShaderDefine("PARTICLE_TRACK");
            layout.withUniform("ParticleCamera",UniformType.UNIFORM_BUFFER);
            if (gpu) layout.withUniform("PastPosition",UniformType.COMBINED_IMAGE_SAMPLER);
        }
        if (gpu) {
            builder.withShaderDefine("PARTICLE_LIST");
            layout.withUniform("LiveList",UniformType.COMBINED_IMAGE_SAMPLER);
            layout.withUniform("Emitter", UniformType.UNIFORM_BUFFER)
                  .withUniform("PositionAge", UniformType.COMBINED_IMAGE_SAMPLER)
                  .withUniform("VelocityMeta", UniformType.COMBINED_IMAGE_SAMPLER);
            if (mesh == 0) layout.withUniform("EventAge", UniformType.COMBINED_IMAGE_SAMPLER)
                                .withUniform("LaunchType", UniformType.COMBINED_IMAGE_SAMPLER);
            else {
                builder.withShaderDefine("PARTICLE_MESH").withVertexBinding(0, mesh==2 ? SkeletalMeshes.FORMAT : MeshRenderer.MESH);
                layout.withUniform("MeshParams",UniformType.UNIFORM_BUFFER);
                if (mesh==2) {
                    builder.withShaderDefine("SKINNED");
                    layout.withUniform("Poses",UniformType.COMBINED_IMAGE_SAMPLER);
                }
            }
        } else {
            builder.withVertexBinding(0,csvFormat());
            builder.withShaderDefine("CSV_HISTORY").withShaderDefine("CSV_INSTANCE");
        }
        if (tracked || weighted) {
            // 26.3 同一管线共用混合函数。所有累加量都放在 RGB，只有 Glow.a 需要取最远距离。
            var blend=Optional.of(new BlendFunction(ONE,ONE,BlendOp.ADD,ONE,ONE,BlendOp.MAX));
            var rgba=new ColorTargetState(blend,GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL);
            var pair=new ColorTargetState(blend,GpuFormat.RG16_FLOAT,ColorTargetState.WRITE_ALL);
            builder.withBindGroupLayout(layout.build()).withColorTargetState(0,rgba)
                .withColorTargetState(1,pair).withColorTargetState(2,rgba);
            if (tracked) builder.withColorTargetState(3,rgba).withColorTargetState(4,pair);
            else builder.withShaderDefine("PARTICLE_OIT").withShaderDefine("PARTICLE_GLOW");
            return builder.build();
        }
        var blend = new BlendFunction(SRC_ALPHA, additive ? ONE : ONE_MINUS_SRC_ALPHA, ZERO, ONE);
        return builder.withBindGroupLayout(layout.build())
            .withColorTargetState(new ColorTargetState(Optional.of(blend), GpuFormat.RGBA16_FLOAT, ColorTargetState.WRITE_ALL)).build();
    }

    static void draw(PrismGraph.Frame frame,UeMaterial material,int count,GpuBufferSlice vertices) {
        LIGHTS.draw(frame,material,count,vertices,null,null);
        render(frame,material,count,0,vertices,null,null,null,null,null,null,null);
    }
    private record Model(GpuBuffer vertices, GpuTextureView poses, GpuBufferSlice appearance) {}
    static boolean drawEmitter(PrismGraph.Frame frame, EmitterSettings config, UeMaterial material, GpuBufferSlice emitter,
                               GpuTextureView positions, GpuTextureView velocities, GpuTextureView events, GpuTextureView launches, Batch batch) {
        int slots = config.capacity();
        LIGHTS.draw(frame,material,slots,null,emitter,positions);
        int lanes=config.events().queueSize();
        int children=slots*lanes*ParticleResourceScheduler.children(config.events().count(),slots,lanes);
        boolean mesh = config.mesh()!=null && drawModels(frame,config.mesh(),slots,material,emitter,positions,velocities,batch);
        if (!mesh || children>0) render(frame,material,6*(mesh ? children : slots+children),mesh ? slots*6 : 0,
            null,emitter,positions,velocities,events,launches,null,batch);
        return mesh;
    }
    private static boolean drawModels(PrismGraph.Frame frame, MeshParticle mesh, int slots, UeMaterial material,
                                      GpuBufferSlice emitter, GpuTextureView positions, GpuTextureView velocities,Batch batch) {
        var id = Identifier.parse(mesh.model());
        GpuBuffer vertices;
        GpuTextureView poses = null;
        GlbAsset.Geometry levels=null;
        APPEARANCE.clear().putFloat(mesh.scale()).putFloat(mesh.facing().ordinal()).putFloat((float)Math.toRadians(mesh.roll())).putFloat(mesh.loop()?1:0);
        if (mesh.skinned()) {
            var skin = SkeletalMeshes.acquire(frame,id);
            if (skin==null) return false;
            var clip = skin.data().clips().get(mesh.clip());
            if (clip==null) return false;
            vertices = skin.vertices();
            levels=GlbPreview.geometry(id,skin.data());
            poses = skin.view();
            APPEARANCE.putFloat(clip.first()).putFloat(clip.intervals()).putFloat(mesh.rate()/clip.duration()).putFloat(mesh.randomPhase()?1:0);
        } else {
            var obj = StaticMeshes.acquire(id);
            if (obj==null) return false;
            vertices = obj.vertices();
            APPEARANCE.putLong(0).putLong(0);
        }
        int count = (int)(vertices.size()/(mesh.skinned()?SkinAsset.STRIDE:MeshLayout.STRIDE));
        if(levels!=null) count=levels.near(); // 备用网格与主网格共用缓冲，不重复画进粒子。
        if (!ParticleResourceScheduler.model((long)count*slots)) return false;
        var appearance = frame.encoder().transientMemory().uploadGpu(APPEARANCE.flip(),256,GpuBuffer.USAGE_UNIFORM);
        render(frame,material,count,slots,null,emitter,positions,velocities,null,null,new Model(vertices,poses,appearance),batch);
        return true;
    }
    private static void render(PrismGraph.Frame frame, UeMaterial material, int count, int offsetOrCopies, GpuBufferSlice vertices,
                               GpuBufferSlice emitter, GpuTextureView positions, GpuTextureView velocities, GpuTextureView events,
                               GpuTextureView launches, Model model,Batch batch) {
        boolean gpu = positions != null;
        boolean additive=material.blend()==UeMaterial.Blend.ADDITIVE;
        int index = (model != null ? model.poses!=null ? 2 : 0 : gpu ? 2 : 0) + (additive ? 1 : 0);
        int variant=model!=null ? model.poses!=null?3:2 : gpu?1:0;
        var candidateTrack=(LAYER.half()?HALF_TRACK:TRACK)[variant];
        boolean transparent=material.blend()==UeMaterial.Blend.TRANSLUCENT;
        if(additive || transparent) LAYER.submitted();
        boolean tracked=(additive || transparent && LAYER.enabled()) && LAYER.time.prepare(frame,candidateTrack);
        if (tracked) LAYER.time.trackMaterial(material);
        boolean weighted=!tracked && (transparent || additive && (LAYER.half() || LAYER.layered())) && LAYER.prepare(frame);
        boolean detail=(tracked || weighted) && LAYER.fineMask()!=0 && model==null;
        var selected=tracked?candidateTrack:model==null ? PIPES[index] : MODELS[index];
        if (weighted) {
            var candidate=(LAYER.half()?HALF:WEIGHTED)[variant];
            try {
                RenderSystem.getCompiledPipeline(candidate);
                if(detail) RenderSystem.getCompiledPipeline(WEIGHTED[variant]);
                selected=candidate;
            } catch (RuntimeException ex) { LAYER.disable(ex); weighted=detail=false; }
        }
        if(model==null && (tracked || weighted)) {
            LAYER.sprite();
            LAYER.demand.inspect(frame,count,offsetOrCopies,vertices,emitter,positions,events,launches);
        }
        var bands=tracked?LAYER.time.bands():weighted?LAYER.bands():ParticleDepth.Bands.SINGLE;
        int layers=bands.count();
        ParticleCompaction.ListDraw list=null;
        var nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        var map = material.texture()==null ? frame.image(DEPTH) : GlbPreview.packedMap(frame,material);
        if(map==null) map=Minecraft.getInstance().getTextureManager().getTexture(Identifier.parse(material.texture())).getTextureView();
        material.writeLighting(LIGHT.clear());
        if(batch!=null&&batch.studioTime>=0)LIGHT.putFloat(8,batch.studioTime).putFloat(12,1f);
        var lighting=frame.encoder().transientMemory().uploadGpu(LIGHT.flip(),256,GpuBuffer.USAGE_UNIFORM);
        for (int layer=0;layer<layers;layer++) {
            if(gpu && (layer==0 || detail && layer==2)) {
                list=batch.compact.build(frame,emitter,positions,events,launches,model==null?offsetOrCopies/6:0,
                    model==null?count/6:offsetOrCopies,model==null?0:count,batch.maximum,
                    model==null?bands:ParticleDepth.Bands.SINGLE,detail?LAYER.fineMask():0,layer/2);
                if(detail && list!=null) LAYER.fineLists++;
            }
            var camera=tracked?LAYER.time.camera(frame,additive,gpu?batch.elapsed:0,layer):null;
            boolean split=detail && LAYER.fine(layer);
            for(int channel=0;channel<=(split?1:0);channel++) {
            boolean fine=channel==1;
            var pipeline=RenderSystem.getCompiledPipeline(fine?(tracked?TRACK:WEIGHTED)[variant]:selected);
            if(batch!=null&&batch.track!=null)material.writeGpuProgram(PARAMS.clear(),batch.track,Math.round(batch.studioTime*FxTimeline.HZ));
            else material.writeGpuProgram(PARAMS.clear());
            LAYER.append(PARAMS);
            PARAMS.putFloat(60,bands.range(layer) | (additive?16384:0));
            // 名单已分好通道时仍保留通道号，用于检测上一帧的采样尺寸变化。
            int flags=(list==null?0:1) | (split?(fine?4:2):0) | (list!=null && list.partitioned()?8:0);
            PARAMS.putFloat(PARAMS.position()-4,flags);
            if(model==null) PARAMS.putInt(frame.width()).putInt(frame.height()).putInt(split?LAYER.code(layer):0).putInt(0);
            var params=frame.encoder().transientMemory().uploadGpu(PARAMS.flip(),256,GpuBuffer.USAGE_UNIFORM);
            try (var pass = tracked ? frame.encoder().createRenderPass(LAYER.time.descriptor(layer,fine)) : weighted ? frame.encoder().createRenderPass(LAYER.descriptor(layer,fine)) :
                    frame.encoder().createRenderPass(() -> "Prism particles", frame.image(HDR), Optional.empty())) {
                pass.setPipeline(pipeline);
                pass.setUniform("PrismFrame", frame.uniforms());
                pass.setUniform("Projection", frame.projection());
                pass.setUniform("ParticleMaterial", params);
                pass.setUniform("ParticleLighting", lighting);
                pass.setUniform("Depth", frame.image(DEPTH), nearest);
                pass.setUniform("SpriteMap", map, material.texture() == null ? nearest : RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
                if (tracked) pass.setUniform("ParticleCamera",camera);
                if (gpu) {
                    if (tracked) pass.setUniform("PastPosition",batch.previous==null?positions:batch.previous,nearest);
                    pass.setUniform("LiveList",list==null?positions:list.indices(),nearest);
                    pass.setUniform("Emitter", emitter);
                    pass.setUniform("PositionAge", positions, nearest);
                    pass.setUniform("VelocityMeta", velocities, nearest);
                    if (model==null) {
                        pass.setUniform("EventAge", events, nearest);
                        pass.setUniform("LaunchType", launches, nearest);
                    } else {
                        pass.setUniform("MeshParams",model.appearance);
                        if (model.poses!=null) pass.setUniform("Poses",model.poses,nearest);
                        pass.setVertexBuffer(0,model.vertices.slice());
                    }
                } else pass.setVertexBuffer(0, vertices);
                if (list!=null) pass.drawIndirect(list.command(layer,fine),1);
                else if (!gpu) pass.draw(6,count,0,0);
                else if (model==null) pass.draw(count,1,offsetOrCopies,0);
                else pass.draw(count,offsetOrCopies,0,0);
            }
            }
        }
    }
}
