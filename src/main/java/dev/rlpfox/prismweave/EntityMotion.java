package dev.rlpfox.prismweave;

import com.google.common.reflect.TypeToken;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.util.context.ContextKey;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import net.neoforged.neoforge.client.renderstate.RegisterRenderStateModifiersEvent;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

import static dev.rlpfox.prismweave.PrismWeave.id;
import static dev.rlpfox.prismweave.PrismGraph.Image.DEPTH;

/** 主世界的模型部件历史。只保留矩阵和身份，不持有游戏实体或跨帧借用 PoseStack。 */
public final class EntityMotion {
    private static final ContextKey<UUID> OWNER = new ContextKey<>(id("motion_owner"));
    private static final ThreadLocal<EntityMotion> ACTIVE = new ThreadLocal<>();
    private static final int MAX_PARTS=4096, STRIDE=28, MAX_BYTES=MAX_PARTS*36*STRIDE;
    private static final int[] QUAD={0,1,2,0,2,3};
    private static final VertexFormat VERTEX=VertexFormat.builder(0)
        .addAttribute("CurrentPosition",GpuFormat.RGB32_FLOAT)
        .addAttribute("PreviousPosition",GpuFormat.RGB32_FLOAT)
        .addAttribute("PartTag",GpuFormat.R32_FLOAT).build();
    private static final RenderPipeline PIPE=RenderPipeline.builder().withLocation(id("pipeline/entity_motion"))
        .withVertexShader(id("entity_motion")).withFragmentShader(id("entity_motion"))
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).withVertexBinding(0,VERTEX)
        .withBindGroupLayout(BindGroupLayout.builder().withUniform("MotionFrame",UniformType.UNIFORM_BUFFER)
            .withUniform("Depth",UniformType.COMBINED_IMAGE_SAMPLER).build())
        .withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL)).build();

    private record Part(UUID owner, ModelPart.Cube cube) {}
    private record Pose(Matrix4f matrix, int slot, double x, double y, double z) {}
    private Map<Part,Pose> previous=new HashMap<>(), pending=new HashMap<>();
    private final BitSet reserved=new BitSet(MAX_PARTS*2);
    private int nextSlot;
    private UUID owner;
    private EntityRenderState state;
    private ByteBuffer vertices;
    private final ByteBuffer uniforms=allocate(208);
    private final Vector3f currentPoint=new Vector3f(), oldPoint=new Vector3f();
    private RuntimeException captureError;

    static void register(RegisterRenderPipelinesEvent event) { event.registerOptionalPipeline(PIPE); }
    static void registerOwners(RegisterRenderStateModifiersEvent event) {
        event.registerEntityModifier(new TypeToken<EntityRenderer<Entity,EntityRenderState>>() {},
            (Entity entity,EntityRenderState renderState) -> renderState.setRenderData(OWNER,entity.getUUID()));
    }
    private static ByteBuffer allocate(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }
    void begin(boolean compatible) {
        stop();
        if (!compatible) previous.clear();
        pending.clear();
        reserved.clear();
        for (Pose p:previous.values()) reserved.set(p.slot);
        nextSlot=0;
        captureError=null;
        if (vertices!=null) vertices.clear();
        ACTIVE.set(this);
    }
    void stop() {
        ACTIVE.remove();
        state=null;
        owner=null;
    }
    void reset() {
        stop();
        previous.clear();
        pending.clear();
        captureError=null;
    }
    void commit() {
        var old=previous;
        previous=pending;
        pending=old;
        pending.clear();
    }
    public static void beginModel(ModelFeatureRenderer.Submit<?> submit) {
        var m=ACTIVE.get();
        if (m==null) return;
        m.state=null;
        m.owner=null;
        if (m.captureError!=null || !(submit.state() instanceof EntityRenderState s) || s.isInvisible) return;
        try {
            var type=submit.renderType();
            var depth=type.pipeline().getDepthStencilState();
            if (type.isOutline() || depth==null || !depth.writeDepth() || submit.sheetedDecalPose()!=null) return;
            m.owner=s.getRenderData(OWNER);
            if (m.owner!=null) m.state=s;
        } catch (RuntimeException ex) { m.captureError=ex; }
    }
    public static void endModel() {
        var m=ACTIVE.get();
        if (m!=null) { m.state=null; m.owner=null; }
    }
    public static void capture(ModelPart.Cube cube,PoseStack.Pose pose) {
        var m=ACTIVE.get();
        if (m==null || m.state==null || m.captureError!=null || m.pending.size()>=MAX_PARTS) return;
        try { m.append(cube,pose.pose()); }
        catch (RuntimeException ex) { m.captureError=ex; }
    }
    private void append(ModelPart.Cube cube,Matrix4f matrix) {
        if (!matrix.isFinite() || cube.polygons.length==0) return;
        Part key=new Part(owner,cube);
        if (pending.containsKey(key)) return; // 同一部件的多次材质提交只采一次。
        int bytes=cube.polygons.length*6*STRIDE;
        if (bytes>MAX_BYTES || (vertices!=null && vertices.position()+bytes>MAX_BYTES)) return;
        if (vertices==null) vertices=allocate(Math.max(65536,bytes));
        if (vertices.remaining()<bytes) {
            var bigger=allocate(Math.min(MAX_BYTES,Math.max(vertices.position()+bytes,vertices.capacity()*2)));
            vertices=bigger.put(vertices.flip());
        }
        Pose p=previous.get(key);
        double x=state.x,y=state.y,z=state.z;
        if (p!=null && ((x-p.x)*(x-p.x)+(y-p.y)*(y-p.y)+(z-p.z)*(z-p.z)>16.0)) p=null;
        int slot;
        if (p!=null) slot=p.slot;
        else { slot=reserved.nextClearBit(nextSlot); nextSlot=slot+1; }
        pending.put(key,new Pose(new Matrix4f(matrix),slot,x,y,z));
        // 使用连续的正半精度位型，避免 2048 以上整数舍入造成身份冲突。负号表示新部件。
        float tag=Float.float16ToFloat((short)(0x3c00+slot));
        for (var face:cube.polygons) {
            var corners=face.vertices();
            if (corners.length!=4) continue;
            for (int index:QUAD) {
                var v=corners[index];
                matrix.transformPosition(v.worldX(),v.worldY(),v.worldZ(),currentPoint);
                if (p==null) oldPoint.set(currentPoint);
                else p.matrix.transformPosition(v.worldX(),v.worldY(),v.worldZ(),oldPoint);
                vertices.putFloat(currentPoint.x).putFloat(currentPoint.y).putFloat(currentPoint.z)
                    .putFloat(oldPoint.x).putFloat(oldPoint.y).putFloat(oldPoint.z).putFloat(p==null?-tag:tag);
            }
        }
    }
    void draw(PrismGraph.Frame frame,GpuTextureView target,Matrix4f shifted,Matrix4f previousStable,float dx,float dy) {
        stop();
        if (captureError!=null) throw captureError;
        var encoder=frame.encoder();
        encoder.clearColorTexture(target.texture(),new Vector4f());
        if (vertices==null || vertices.position()==0) return;
        uniforms.clear();
        shifted.get(0,uniforms);
        frame.level().cameraRenderState.viewRotationMatrix.get(64,uniforms);
        previousStable.get(128,uniforms);
        uniforms.position(192).putFloat(1f/frame.width()).putFloat(1f/frame.height()).putFloat(dx).putFloat(dy);
        var params=encoder.transientMemory().uploadGpu(uniforms.flip(),256,GpuBuffer.USAGE_UNIFORM);
        int count=vertices.position()/STRIDE;
        var buffer=encoder.transientMemory().uploadGpu(vertices.flip(),4,GpuBuffer.USAGE_VERTEX);
        var pipeline=RenderSystem.getCompiledPipeline(PIPE);
        try (var pass=encoder.createRenderPass(() -> "Prism entity motion",target,Optional.empty())) {
            pass.setPipeline(pipeline);
            pass.setUniform("MotionFrame",params);
            pass.setUniform("Depth",frame.image(DEPTH),RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.setVertexBuffer(0,buffer);
            pass.draw(count,1,0,0);
        }
    }
}
