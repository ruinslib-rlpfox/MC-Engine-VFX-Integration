package dev.rlpfox.prismweave;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import static dev.rlpfox.prismweave.PrismWeave.id;
import static dev.rlpfox.prismweave.MeshLayout.*;
import static dev.rlpfox.prismweave.StaticMeshes.*;
import static com.mojang.renderpearl.api.pipeline.BlendFactor.*;

final class MeshRenderer {
    static final VertexFormat MESH = VertexFormat.builder(0)
        .addAttribute("MeshPosition", GpuFormat.RGB32_FLOAT).addAttribute("MeshUV", GpuFormat.RG32_FLOAT)
        .addAttribute("MeshNormal", GpuFormat.RGB32_FLOAT).addAttribute("MeshTint", GpuFormat.RGBA8_UNORM).build();
    private static final VertexFormat TRANSFORM = VertexFormat.builder(1)
        .addAttribute("ColumnX", GpuFormat.RGBA32_FLOAT).addAttribute("ColumnY", GpuFormat.RGBA32_FLOAT)
        .addAttribute("ColumnZ", GpuFormat.RGBA32_FLOAT).addAttribute("Origin", GpuFormat.RGBA32_FLOAT).build();
    private static final EnumMap<Layer, RenderPipeline> PIPES = new EnumMap<>(Layer.class), LIT = new EnumMap<>(Layer.class);
    private static final Optional<BlendFunction> WATER_BLEND=Optional.of(new BlendFunction(SRC_ALPHA, ONE_MINUS_SRC_ALPHA, ZERO, ONE));
    static ColorTargetState receiverState(boolean water) {
        return new ColorTargetState(water?WATER_BLEND:Optional.empty(),GpuFormat.RGBA8_UNORM,water?0:ColorTargetState.WRITE_ALL);
    }
    static RenderPassDescriptor descriptor(String name,PrismGraph.Frame frame,GpuTextureView receiver) {
        return descriptor(name,frame,receiver,frame.image(PrismGraph.Image.HDR));
    }
    private static RenderPassDescriptor descriptor(String name,PrismGraph.Frame frame,GpuTextureView receiver,GpuTextureView canvas) {
        var pass=RenderPassDescriptor.builder(()->name).withColorAttachment(canvas)
            .withDepthAttachment(frame.image(PrismGraph.Image.DEPTH));
        if(receiver!=null) pass.withColorAttachment(receiver);
        return pass.build();
    }
    private static final ByteBuffer MATRICES = ByteBuffer.allocateDirect(LIMIT * 64).order(ByteOrder.nativeOrder());
    private static final Result EMPTY = new Result(0, 0);
    record Result(int calls, long triangles) {}
    private record Batch(Resident mesh, Lod lod, int start, int size) {}

    static void register(RegisterRenderPipelinesEvent event) {
        if (MESH.getVertexSize() != STRIDE || TRANSFORM.getVertexSize() != 64) throw new IllegalStateException("静态网格布局不匹配");
        for (boolean lit : new boolean[]{false,true}) for (Layer layer : Layer.values()) {
            boolean water = layer == Layer.WATER;
            Optional<BlendFunction> blend = water ? WATER_BLEND : Optional.empty();
            var builder = RenderPipeline.builder().withLocation(id("pipeline/mesh_" + layer.name().toLowerCase(Locale.ROOT)+(lit?"_lit":"")))
                .withVertexShader(id("static_mesh")).withFragmentShader(id("static_mesh"))
                .withShaderDefine("MESH_" + layer.name()).withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
                .withVertexBinding(0, MESH).withVertexBinding(1, TRANSFORM)
                .withBindGroupLayout(BindGroupLayout.builder().withUniform("PrismFrame", UniformType.UNIFORM_BUFFER)
                    .withUniform("Projection", UniformType.UNIFORM_BUFFER).build())
                .withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), !water))
                .withColorTargetState(0,new ColorTargetState(blend, GpuFormat.RGBA16_FLOAT, ColorTargetState.WRITE_ALL));
            // 水刃不写深度，也不能覆盖后面的实体材质。
            if (lit) builder.withShaderDefine("MESH_RECEIVER").withColorTargetState(1,receiverState(water));
            var pipe=builder.build();
            (lit?LIT:PIPES).put(layer, pipe);
            event.registerOptionalPipeline(pipe);
        }
    }
    static Result draw(PrismGraph.Frame frame, List<Instance> instances, Map<Identifier, Resident> resident) {
        if (instances.isEmpty()) return EMPTY;
        // 全局按相机深度排水刃；只合并连续同模型同细节的实例，不破坏透明顺序。
        instances.sort(Comparator.comparingDouble(Instance::depth).reversed());
        var batches = new ArrayList<Batch>();
        MATRICES.clear();
        for (int i = 0; i < instances.size();) {
            int first = i;
            var head = instances.get(i);
            do {
                instances.get(i).transform().get(i * 64, MATRICES);
                i++;
            } while (i < instances.size() && instances.get(i).model().equals(head.model()) && instances.get(i).lod() == head.lod());
            batches.add(new Batch(resident.get(head.model()), head.lod(), first, i - first));
        }
        var transforms = frame.encoder().transientMemory().uploadGpu(MATRICES.limit(instances.size() * 64), 64, GpuBuffer.USAGE_VERTEX);
        int calls = 0;
        long triangles = 0;
        var target=ParticleRenderer.LIGHTS.modelTarget(frame);
        if (target!=null) {
            try { for (var pipe:LIT.values()) RenderSystem.getCompiledPipeline(pipe); }
            catch (RuntimeException ex) { ParticleRenderer.LIGHTS.disableModels(ex); target=null; }
        }
        GpuTextureView canvas;
        if(frame instanceof PrismWeave.Context context && target==null && instances.size()<=128) {
            var bounds=context.regionBuilder();
            if(bounds!=null) for(var instance:instances) bounds.include(instance.transform(),instance.bounds());
            canvas=context.meshCanvas(bounds);
        } else canvas=frame.image(PrismGraph.Image.HDR);
        try (var pass = frame.encoder().createRenderPass(descriptor("Prism static meshes",frame,target,canvas))) {
            for (var entry : (target!=null?LIT:PIPES).entrySet()) {
                Layer layer = entry.getKey();
                boolean bound = false;
                for (int i = 0; i < batches.size();) {
                    var batch = batches.get(i++);
                    var range = batch.mesh.ranges().get(layer);
                    int count = range.count(batch.lod);
                    if (count == 0) continue;
                    // 不同档位也可能共享相同的发光或水刃前缀，仍能一次画完。
                    int copies = batch.size;
                    while (i < batches.size()) {
                        var next = batches.get(i);
                        if (next.mesh != batch.mesh || range.count(next.lod) != count) break;
                        copies += next.size;
                        i++;
                    }
                    if (!bound) {
                        pass.setPipeline(RenderSystem.getCompiledPipeline(entry.getValue()));
                        pass.setUniform("Projection", frame.projection());
                        pass.setUniform("PrismFrame", frame.uniforms());
                        bound = true;
                    }
                    pass.setVertexBuffer(0, batch.mesh.vertices().slice());
                    pass.setVertexBuffer(1, transforms.slice(batch.start * 64L, copies * 64L));
                    pass.draw(count, copies, range.first(), 0);
                    calls++;
                    triangles += (long)(count / 3) * copies;
                }
            }
        }
        return new Result(calls, triangles);
    }
}
