package dev.rlpfox.prismweave;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.*;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import org.joml.Matrix4f;
import org.joml.Quaternionfc;
import org.slf4j.LoggerFactory;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static dev.rlpfox.prismweave.PrismWeave.id;

/** 资源准备与显卡上传分离；独立角色与粒子共用动画表和静态顶点。 */
public final class SkeletalMeshes {
    private SkeletalMeshes() {}
    static final VertexFormat FORMAT=VertexFormat.builder(0)
        .addAttribute("MeshPosition",GpuFormat.RGB32_FLOAT).addAttribute("MeshUV",GpuFormat.RG32_FLOAT)
        .addAttribute("MeshNormal",GpuFormat.RGB32_FLOAT).addAttribute("MeshTint",GpuFormat.RGBA8_UNORM)
        .addAttribute("Joints",GpuFormat.RGBA32_FLOAT).addAttribute("Weights",GpuFormat.RGBA32_FLOAT).build();
    static final VertexFormat INSTANCE=VertexFormat.builder(1)
        .addAttribute("ColumnX",GpuFormat.RGBA32_FLOAT).addAttribute("ColumnY",GpuFormat.RGBA32_FLOAT)
        .addAttribute("ColumnZ",GpuFormat.RGBA32_FLOAT).addAttribute("Origin",GpuFormat.RGBA32_FLOAT)
        .addAttribute("Playback",GpuFormat.RGBA32_FLOAT).build();
    private static final RenderPipeline PIPE=pipeline(false), LIT=pipeline(true);
    private static RenderPipeline pipeline(boolean lit) {
        var builder=RenderPipeline.builder().withLocation(id(lit?"pipeline/skin_actor_lit":"pipeline/skin_actor"))
        .withVertexShader(id("animated_mesh")).withFragmentShader(id("static_mesh"))
        .withShaderDefine("SKINNED").withShaderDefine("SKIN_ACTOR").withShaderDefine("MESH_BODY")
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).withVertexBinding(0,FORMAT).withVertexBinding(1,INSTANCE)
        .withBindGroupLayout(BindGroupLayout.builder().withUniform("Projection",UniformType.UNIFORM_BUFFER)
            .withUniform("PrismFrame",UniformType.UNIFORM_BUFFER).withUniform("Poses",UniformType.COMBINED_IMAGE_SAMPLER).build())
        .withDepthStencilState(DepthStencilState.DEFAULT)
        .withColorTargetState(0,new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL));
        if(lit) builder.withShaderDefine("MESH_RECEIVER").withColorTargetState(1,MeshRenderer.receiverState(false));
        return builder.build();
    }
    private static final ByteBuffer INSTANCES=ByteBuffer.allocateDirect(80*4096).order(ByteOrder.nativeOrder());
    private static volatile Map<Identifier,SkinAsset> prepared=Map.of();
    private static Map<Identifier,SkinAsset> active=Map.of();
    private static final Map<Identifier,Resident> cache=new HashMap<>();
    private static volatile boolean failed;
    static boolean failed() { return failed; }
    static void register(RegisterRenderPipelinesEvent event) {
        if(FORMAT.getVertexSize()!=SkinAsset.STRIDE || INSTANCE.getVertexSize()!=80) throw new IllegalStateException("骨骼顶点布局不匹配");
        event.registerOptionalPipeline(PIPE);
        event.registerOptionalPipeline(LIT);
    }
    static void listeners(AddClientReloadListenersEvent event) {
        event.addListener(id("skin_assets"),new SimplePreparableReloadListener<GlbPreview.Prepared>() {
            protected GlbPreview.Prepared prepare(ResourceManager manager,ProfilerFiller profiler) {
                var result=new LinkedHashMap<Identifier,SkinAsset>();
                long bytes=0;
                for(var e:manager.listResources("meshes",k->k.getPath().endsWith(".skin.json")).entrySet()) {
                    try(var input=e.getValue().open()) {
                        var raw=input.readNBytes(8_388_609);
                        if(raw.length>8_388_608) throw new IOException("单个骨骼文件不能超过 8 MiB");
                        var data=SkinAsset.read(new StringReader(new String(raw,StandardCharsets.UTF_8)));
                        bytes+=data.vertices().remaining()+data.poses().remaining();
                        if(bytes>128L*1024*1024) {
                            LoggerFactory.getLogger("PrismMesh").warn("骨骼资源超出 128 MiB，停止加载");
                            break;
                        }
                        result.put(e.getKey(),data);
                    } catch(IOException | RuntimeException error) {
                        LoggerFactory.getLogger("PrismMesh").warn("跳过无效骨骼资源 {}",e.getKey(),error);
                    }
                }
                return GlbPreview.prepareReload(manager,result);
            }
            protected void apply(GlbPreview.Prepared data,ResourceManager manager,ProfilerFiller profiler) {
                prepared=GlbPreview.applyReload(data);
            }
        });
    }
    static void replacePreview(Map<Identifier,SkinAsset> merged) { prepared=merged; }
    static Map<Identifier,SkinAsset> currentSkins() { return prepared; }
    public static boolean available(Identifier model,String clip) {
        var data=prepared.get(model);
        return data!=null && data.clips().containsKey(clip);
    }
    record Resident(SkinAsset data,GpuBuffer vertices,GpuTexture texture,GpuTextureView view) implements AutoCloseable {
        public void close() { view.close(); texture.close(); vertices.close(); }
    }
    static Resident acquire(PrismGraph.Frame frame,Identifier model) {
        var data=active.get(model);
        if(data==null) return null;
        return cache.computeIfAbsent(model,key->{
            var device=RenderSystem.getDevice();
            var texture=device.createTexture("Prism poses "+key,GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,
                GpuFormat.RGBA32_FLOAT,data.width(),data.height()+GlbPreview.clothRows(key,data),1,1);
            try {
                frame.encoder().writeToTexture(texture,data.poses().duplicate().order(ByteOrder.nativeOrder()),0,0,0,0,data.width(),data.height());
                var view=device.createTextureView(texture);
                try {
                    var buffer=device.createBuffer(()->"Prism skin "+key,GpuBuffer.USAGE_VERTEX,data.vertices().duplicate());
                    return new Resident(data,buffer,texture,view);
                } catch(RuntimeException error) { view.close(); throw error; }
            } catch(RuntimeException error) { texture.close(); throw error; }
        });
    }
    public record Animation(String clip,double seconds,boolean loop) {
        public Animation {
            if(!Double.isFinite(seconds)) throw new IllegalArgumentException("动作时间必须为有限值");
        }
        private float sample(SkinAsset data) {
            var c=data.clips().get(clip);
            return c==null ? -1 : c.frame(seconds,loop);
        }
    }
    private record Actor(Matrix4f transform,float first,float second,float blend,int tier) {
        // 低 9 位保留原有分级、诊断和环境参数，高两组各 7 位存主副动作材质。
        int mode() { return tier & 511; }
    }
    private record Batch(Identifier id,int lod) {}
    public static final class Scene {
        private final LevelRenderState level;
        private final Map<Batch,List<Actor>> batches=new LinkedHashMap<>();
        private final Map<Identifier,ByteBuffer> livePoses=new HashMap<>(),clothData=new HashMap<>();
        void cloth(Identifier model,ByteBuffer offsets) {
            var data=active.get(model);
            if(livePoses.containsKey(model) && offsets.remaining()==GlbPreview.clothRows(model,data)*data.width()*16)
                clothData.put(model,offsets);
        }
        private boolean open=true;
        private int count,vertices;
        private Scene(LevelRenderState level) { this.level=level; }
        public LevelRenderState level() { return level; }
        public boolean submit(Identifier model, Vec3 position, Quaternionfc rotation,float scale, Animation animation) {
            return submit(model,position,rotation,scale,animation,animation,0);
        }
        public boolean submit(Identifier model, Vec3 position, Quaternionfc rotation,float scale, Animation from,Animation to,float blend) {
            return submitTier(model,position,rotation,scale,from,to,blend,-1,0);
        }
        boolean submitTier(Identifier model,Vec3 position,Quaternionfc rotation,float scale,Animation from,Animation to,float blend,int tier,int channel) {
            return submitTier(model,position,rotation,scale,from,to,blend,tier,channel,null);
        }
        boolean submitTier(Identifier model,Vec3 position,Quaternionfc rotation,float scale,Animation from,Animation to,float blend,int tier,int channel,ByteBuffer pose) {
            if(!open) throw new IllegalStateException("骨骼实例收集已结束");
            var data=active.get(model);
            if(data==null || count>=4096 || !(scale>0 && scale<=1024 && blend>=0 && blend<=1) || !rotation.isFinite()
                || Math.abs(rotation.lengthSquared()-1)>.001f) return false;
            var camera=level.cameraRenderState;
            var delta=position.subtract(camera.pos);
            var geometry=GlbPreview.geometry(model,data);
            if(geometry==null) tier=0;
            else if(tier<0) tier=GlbPreview.tier(delta.length(),-1);
            int cost=geometry==null?data.vertices().remaining()/SkinAsset.STRIDE:geometry.cost(tier);
            if(vertices+cost>6_000_000) return false;
            if(!(delta.lengthSqr()<=65536.0*65536)) return false;
            float a=from.sample(data),b=from==to?a:to.sample(data);
            if(a<0 || b<0) return false;
            if(blend==1) { a=b; blend=0; }
            if(blend==0 || a==b) { b=a; blend=0; }
            if(pose!=null) {
                // GLB 着色器在整数帧不取相邻行；末尾保护行可供单个预览实例复用。
                if(pose.remaining()!=data.width()*16 || livePoses.putIfAbsent(model,pose)!=null) return false;
                a=b=data.height()-1; blend=0;
            } else if(camera.cullFrustum!=null) {
                float radius=GlbPreview.radius(model,data,a,b)*scale;
                if(radius>0 && !camera.cullFrustum.isVisible(new net.minecraft.world.phys.AABB(position,position).inflate(radius))) return false;
            }
            var mv=new Matrix4f(camera.viewRotationMatrix).translate((float)delta.x,(float)delta.y,(float)delta.z).rotate(rotation).scale(scale);
            var batch=new Batch(model,geometry==null?0:geometry.level(tier));
            // Playback.w 的低两位存分级，其余位存材质视图，不为调试拆批或扩展实例。
            batches.computeIfAbsent(batch,k->new ArrayList<>()).add(new Actor(mv,a,b,blend,tier+4*channel));
            vertices+=cost; count++;
            return true;
        }
    }
    private static boolean casts(Actor a) { return a.mode()==192 || a.mode()==193 || a.mode()==256 || a.mode()==257; }
    static void draw(PrismGraph.Frame frame) {
        var latest=prepared;
        if(latest!=active) { release(); active=latest; }
        if(failed) return;
        try {
            var scene=new Scene(frame.level());
            try { PrismGraph.SKELETONS.run(scene); } finally { scene.open=false; }
            if(scene.count==0) { GlbPreview.capture(frame,false); GlbPreview.releaseGlass(); return; }
            // 同一批两侧共享一张快照。只有近景物理材质和反射诊断需要它。
            boolean reflect=scene.batches.values().stream().flatMap(List::stream).anyMatch(a->a.mode()==256 || a.mode()==300);
            var screen=GlbPreview.capture(frame,reflect);
            INSTANCES.clear();
            for(var batch:scene.batches.entrySet()) {
                var key=batch.getKey().id;
                var resident=acquire(frame,key);
                boolean cloth=scene.clothData.containsKey(key);
                for(var actor:batch.getValue()) {
                    actor.transform.get(INSTANCES.position(),INSTANCES);
                    INSTANCES.position(INSTANCES.position()+64);
                    // 手动姿势不需要帧间混合，负值只给当前预览实例标记布料行。
                    float mix=cloth && actor.first==resident.data.height()-1?-1:actor.blend;
                    INSTANCES.putFloat(actor.first).putFloat(actor.second).putFloat(mix).putFloat(screen==null && actor.mode()>=256?actor.tier-64:actor.tier);
                }
            }
            scene.livePoses.forEach((key,pose)->{
                var skin=cache.get(key);
                frame.encoder().writeToTexture(skin.texture,pose,0,0,0,skin.data.height()-1,skin.data.width(),1);
                var cloth=scene.clothData.get(key);
                if(cloth!=null) frame.encoder().writeToTexture(skin.texture,cloth,0,0,0,skin.data.height(),skin.data.width(),cloth.remaining()/(16*skin.data.width()));
            });
            var instances=frame.encoder().transientMemory().uploadGpu(INSTANCES.flip(),16,GpuBuffer.USAGE_VERTEX);
            var target=ParticleRenderer.LIGHTS.modelTarget(frame);
            for(var key:scene.batches.keySet()) GlbPreview.prepare(frame,key.id);
            if(target!=null) {
                try {
                    for(var key:scene.batches.keySet()) RenderSystem.getCompiledPipeline(GlbPreview.pipeline(key.id,true,LIT));
                } catch (RuntimeException ex) { ParticleRenderer.LIGHTS.disableModels(ex); target=null; }
            }
            var localScene=scene.batches.keySet().stream().anyMatch(k->GlbPreview.geometry(k.id,active.get(k.id))!=null)?BlockScene.upload(frame):null;
            var looks=localScene==null?null:GlbPreview.uploadLooks(frame);
            com.mojang.renderpearl.api.textures.GpuTextureView sunMap=null;
            if(scene.batches.values().stream().flatMap(List::stream).anyMatch(SkeletalMeshes::casts)) {
                sunMap=ModelShadow.draw(frame,localScene,pass->{
                    long offset=0;
                    for(var batch:scene.batches.entrySet()) {
                        var key=batch.getKey(); var skin=cache.get(key.id);
                        // 一个批次可能还有第三方提交的同模型实例，只投射预览实例。
                        for(var actor:batch.getValue()) {
                            if(casts(actor)) {
                                pass.setUniform("Poses",skin.view,RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                                pass.setVertexBuffer(0,skin.vertices.slice()); pass.setVertexBuffer(1,instances.slice(offset,80L));
                                GlbPreview.cast(key.id,pass,1,key.lod,looks);
                            }
                            offset+=80L;
                        }
                    }
                });
            }
            boolean glass=looks!=null && scene.batches.keySet().stream().anyMatch(k->looks.hasGlass(k.id,k.lod));
            if(!glass) GlbPreview.releaseGlass();
            for(int stage=0;stage<=(glass?1:0);stage++) {
                boolean transparent=stage==1;
                var background=transparent?GlbPreview.captureGlass(frame):null;
                var source=background!=null?background:screen;
                try(var pass=frame.encoder().createRenderPass(MeshRenderer.descriptor(transparent?"Prism glass":"Prism skeletal meshes",frame,target))) {
                    long offset=0;
                    for(var batch:scene.batches.entrySet()) {
                        var key=batch.getKey().id;
                        int count=batch.getValue().size(),lod=batch.getKey().lod;
                        long start=offset; offset+=count*80L;
                        if(transparent && !looks.hasGlass(key,lod)) continue;
                        var skin=cache.get(key);
                        pass.setPipeline(RenderSystem.getCompiledPipeline(GlbPreview.pipeline(key,target!=null,target!=null?LIT:PIPE)));
                        pass.setUniform("Projection",frame.projection());
                        pass.setUniform("PrismFrame",frame.uniforms());
                        pass.setUniform("Poses",skin.view,RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                        pass.setVertexBuffer(0,skin.vertices.slice());
                        pass.setVertexBuffer(1,instances.slice(start,count*80L));
                        if(!GlbPreview.draw(key,pass,count,lod,localScene,looks,source==null?skin.view:source,sunMap==null?skin.view:sunMap,transparent))
                            pass.draw((int)(skin.vertices.size()/SkinAsset.STRIDE),count,0,0);
                    }
                }
            }
        } catch(RuntimeException error) {
            failed=true;
            GlbPreview.discardCapture();
            PreviewControls.warn("骨骼绘制失败，请重载资源。详情见日志 PrismMesh");
            LoggerFactory.getLogger("PrismMesh").error("骨骼角色绘制已暂停，重载资源后重试",error);
        }
    }
    static void release() {
        MotionFx.release();
        GlbPreview.release();
        cache.values().forEach(Resident::close);
        cache.clear(); active=Map.of(); failed=false;
    }
}
