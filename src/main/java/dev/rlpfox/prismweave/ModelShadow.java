package dev.rlpfox.prismweave;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import java.util.Optional;
import java.util.function.Consumer;
import static dev.rlpfox.prismweave.PrismWeave.id;
import static com.mojang.renderpearl.api.pipeline.BlendFactor.*;

/** 使用模型自身的骨骼表和实时姿势行；不修改世界深度，也不重复叠黑重合的三角形。 */
final class ModelShadow {
    static volatile boolean enabled=true,self=true;
    private static boolean failed;
    private static TextureTarget map;
    private static final RenderPipeline CAST=RenderPipeline.builder().withLocation(id("pipeline/glb_cast"))
        .withVertexShader(id("animated_mesh")).withFragmentShader(id("glb_cast"))
        .withShaderDefine("SKINNED").withShaderDefine("SKIN_ACTOR").withShaderDefine("GLB_LEVELS").withShaderDefine("GLB_CAST")
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
        .withVertexBinding(0,SkeletalMeshes.FORMAT).withVertexBinding(1,SkeletalMeshes.INSTANCE)
        .withBindGroupLayout(BindGroupLayout.builder().withUniform("PrismFrame",UniformType.UNIFORM_BUFFER)
            .withUniform("LocalScene",UniformType.UNIFORM_BUFFER).withUniform("Surface",UniformType.UNIFORM_BUFFER)
            .withUniform("Poses",UniformType.COMBINED_IMAGE_SAMPLER).withUniform("BaseMap",UniformType.COMBINED_IMAGE_SAMPLER).build())
        .withColorTargetState(new ColorTargetState(Optional.of(BlendFunction.MAX),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL)).build();
    private static final RenderPipeline RECEIVE=RenderPipeline.builder().withLocation(id("pipeline/glb_shadow"))
        .withVertexShader(Identifier.fromNamespaceAndPath("minecraft","core/screenquad")).withFragmentShader(id("glb_shadow"))
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
        .withBindGroupLayout(BindGroupLayout.builder().withUniform("Projection",UniformType.UNIFORM_BUFFER)
            .withUniform("PrismFrame",UniformType.UNIFORM_BUFFER).withUniform("LocalScene",UniformType.UNIFORM_BUFFER)
            .withUniform("SunMap",UniformType.COMBINED_IMAGE_SAMPLER).withUniform("WorldDepth",UniformType.COMBINED_IMAGE_SAMPLER).build())
        .withColorTargetState(new ColorTargetState(Optional.of(new BlendFunction(SRC_ALPHA,ONE_MINUS_SRC_ALPHA,ZERO,ONE)),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL)).build();
    static void register(RegisterRenderPipelinesEvent event) {
        event.registerOptionalPipeline(CAST); event.registerOptionalPipeline(RECEIVE);
    }
    static void release() { if(map!=null) map.destroyBuffers(); map=null; failed=false; }
    static com.mojang.renderpearl.api.textures.GpuTextureView draw(PrismGraph.Frame frame,GpuBufferSlice grid,Consumer<RenderPass> submit) {
        if(failed || !enabled || grid==null || Math.cos(frame.level().skyRenderState.sunAngle)<=0.02) return null;
        try {
            var cast=RenderSystem.getCompiledPipeline(CAST); var receive=RenderSystem.getCompiledPipeline(RECEIVE);
            if(map==null) map=new TextureTarget("Prism sun",512,512,GpuFormat.RGBA16_FLOAT,null);
            frame.encoder().clearColorTexture(map.getColorTexture(),new org.joml.Vector4f());
            var nearest=RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            try(var pass=frame.encoder().createRenderPass(()->"Prism sun",map.getColorTextureView(),Optional.empty())) {
                pass.setPipeline(cast);
                pass.setUniform("PrismFrame",frame.uniforms()); pass.setUniform("LocalScene",grid);
                submit.accept(pass);
            }
            var depth=frame.image(PrismGraph.Image.DEPTH);
            try(var pass=frame.encoder().createRenderPass(()->"Prism shadow",frame.image(PrismGraph.Image.HDR),Optional.empty())) {
                pass.setPipeline(receive);
                pass.setUniform("PrismFrame",frame.uniforms()); pass.setUniform("LocalScene",grid);
                pass.setUniform("Projection",frame.projection()); pass.setUniform("WorldDepth",depth,nearest);
                pass.setUniform("SunMap",map.getColorTextureView(),nearest); pass.draw(3,1,0,0);
            }
        } catch(RuntimeException error) {
            release(); failed=true;
            org.slf4j.LoggerFactory.getLogger("PrismMesh").warn("动态投影已暂停",error);
            PreviewControls.warn("动态投影不可用，模型仍可预览");
            return null;
        }
        return self?map.getColorTextureView():null;
    }
}
