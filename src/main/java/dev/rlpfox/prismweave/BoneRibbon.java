package dev.rlpfox.prismweave;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.world.phys.Vec3;
import java.nio.*;
import java.util.Optional;
import static dev.rlpfox.prismweave.PrismWeave.id;
import static com.mojang.renderpearl.api.pipeline.BlendFactor.*;

/** 以世界空间的两条骨骼轨迹为边界，每对截面最多生成两个三角形。 */
final class BoneRibbon {
    private static final VertexFormat FORMAT=VertexFormat.builder(0).addAttribute("Point",GpuFormat.RGB32_FLOAT)
        .addAttribute("TrailUV",GpuFormat.RGBA32_FLOAT).addAttribute("Decor",GpuFormat.RG32_FLOAT).build();
    static final RenderPipeline PIPE=RenderPipeline.builder().withLocation(id("pipeline/bone_ribbon"))
        .withVertexShader(id("bone_ribbon")).withFragmentShader(id("bone_ribbon"))
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).withVertexBinding(0,FORMAT)
        .withBindGroupLayout(BindGroupLayout.builder().withUniform("Projection",UniformType.UNIFORM_BUFFER)
            .withUniform("PrismFrame",UniformType.UNIFORM_BUFFER).build())
        .withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(),false))
        .withColorTargetState(new ColorTargetState(Optional.of(new BlendFunction(SRC_ALPHA,ONE,ZERO,ONE)),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_COLOR)).build();
    private static final ByteBuffer bytes=ByteBuffer.allocateDirect(TrailFlow.CAPACITY+EclipseDomain.CAPACITY).order(ByteOrder.nativeOrder());
    static int draw(PrismGraph.Frame frame,MotionFx.Track t,double lifetime,boolean eclipse,boolean low,boolean trail,boolean domain) {
        Vec3 camera=frame.level().cameraRenderState.pos;
        var eye=new TrailFlow.V(camera.x,camera.y,camera.z);
        bytes.clear();
        int segments=trail?TrailFlow.mesh(bytes,t.history,t.motion,eye,lifetime,eclipse,low,t.light()):0;
        int start=bytes.position();
        if(domain) {
            var head=t.history.back(0);
            Vec3 c=head.state().center();
            EclipseDomain.append(bytes,new TrailFlow.V(c.x,c.y,c.z),eye,head.time(),t.motion,low,t.cue);
        }
        boolean drewDomain=bytes.position()>start;
        int count=bytes.position()/TrailFlow.STRIDE;
        if(count==0) return 0;
        var buffer=frame.encoder().transientMemory().uploadGpu(bytes.flip(),16,GpuBuffer.USAGE_VERTEX);
        var pipeline=RenderSystem.getCompiledPipeline(PIPE);
        try(var pass=frame.encoder().createRenderPass(MeshRenderer.descriptor("Prism bone ribbon",frame,null))) {
            pass.setPipeline(pipeline); pass.setVertexBuffer(0,buffer);
            pass.setUniform("Projection",frame.projection()); pass.setUniform("PrismFrame",frame.uniforms());
            pass.draw(count,1,0,0);
        }
        t.domainDrawn=drewDomain;
        return segments;
    }
}
