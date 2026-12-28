package dev.rlpfox.prismweave;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.*;
import org.joml.Matrix4f;
import java.nio.*;
import java.util.*;
import static dev.rlpfox.prismweave.PrismWeave.id;
import static com.mojang.renderpearl.api.pipeline.BlendFactor.*;

/** 只借用现有网格；不走角色提交、投影、灯光、玻璃或粒子路径。 */
final class PoseEcho implements AutoCloseable {
    static final RenderPipeline PIPE=RenderPipeline.builder().withLocation(id("pipeline/pose_echo"))
        .withVertexShader(id("animated_mesh")).withFragmentShader(id("pose_echo"))
        .withShaderDefine("SKINNED").withShaderDefine("SKIN_ACTOR").withShaderDefine("GLB_LEVELS").withShaderDefine("FX_ECHO")
        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false)
        .withVertexBinding(0,SkeletalMeshes.FORMAT).withVertexBinding(1,SkeletalMeshes.INSTANCE)
        .withBindGroupLayout(BindGroupLayout.builder().withUniform("Projection",UniformType.UNIFORM_BUFFER)
            .withUniform("Poses",UniformType.COMBINED_IMAGE_SAMPLER).build())
        .withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(),false))
        .withColorTargetState(new ColorTargetState(Optional.of(new BlendFunction(SRC_ALPHA,ONE_MINUS_SRC_ALPHA,ZERO,ONE)),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_COLOR)).build();
    private GpuTexture rows;
    private GpuTextureView view;
    private final Object[] uploaded=new Object[PoseHistory.ROWS];
    private final EchoCadence cadence=new EchoCadence();
    private final ByteBuffer instances=ByteBuffer.allocateDirect(EchoCadence.MAX*80).order(ByteOrder.nativeOrder());
    public void close() {
        if(view!=null) view.close();
        if(rows!=null) rows.close();
        rows=null; view=null; Arrays.fill(uploaded,null);
    }
    private void upload(PrismGraph.Frame frame,PoseHistory.Sample<MotionFx.State> sample) {
        int row=sample.row();
        if(uploaded[row]==sample) return;
        var bytes=sample.pose().duplicate().order(ByteOrder.nativeOrder());
        frame.encoder().writeToTexture(rows,bytes,0,0,0,row,bytes.remaining()/16,1);
        uploaded[row]=sample;
    }
    void draw(PrismGraph.Frame frame,MotionFx.Track track,int layers) {
        var history=track.history;
        var current=history.back(0);
        var camera=frame.level().cameraRenderState;
        var geometry=track.model.geometry();
        int lod=geometry.level(track.distance>12?2:1);
        int first=lod==0?0:geometry.near()+(lod==2?geometry.middle():0);
        int cost=geometry.cost(lod);
        int limit=Math.min(layers,1_080_000/cost);
        if(track.distance>18 || track.distance<2.2) limit=Math.min(limit,1);
        var bounds=track.model.bounds();
        cadence.record(history,bounds.low(),bounds.high(),current.state().scale());
        cadence.plan(history,limit);
        instances.clear();
        for(int i=limit;i>=1;i--) {
            var layer=cadence.layer(i-1);
            if(layer==null || current.pose()==null) continue;
            var pair=history.at(current.time()-layer.age());
            if(pair==null) continue;
            var a=pair.older(); var b=pair.newer();
            if(a.pose()==null || b.pose()==null) continue;
            if(current.pose().equals(a.pose()) && current.pose().equals(b.pose())) continue;
            if(rows==null) {
                var device=RenderSystem.getDevice();
                rows=device.createTexture("Prism past poses",GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA32_FLOAT,track.model.skin().width(),PoseHistory.ROWS,1,1);
                view=device.createTextureView(rows);
            }
            upload(frame,a); upload(frame,b); upload(frame,current);
            var delta=a.state().origin().lerp(b.state().origin(),pair.mix()).subtract(camera.pos);
            var mv=new Matrix4f(camera.viewRotationMatrix).translate((float)delta.x,(float)delta.y,(float)delta.z)
                .rotateY(a.state().yaw()).scale(a.state().scale());
            mv.m33(current.row()).get(instances.position(),instances);
            instances.position(instances.position()+64);
            instances.putFloat(a.row()).putFloat(b.row()).putFloat(pair.mix()).putFloat(Math.clamp(layer.opacity()*track.light(),0,1));
        }
        int count=instances.position()/80;
        if(count==0) return;
        var skin=SkeletalMeshes.acquire(frame,track.key);
        if(skin==null || skin.data()!=track.model.skin()) return;
        var buffer=frame.encoder().transientMemory().uploadGpu(instances.flip(),16,GpuBuffer.USAGE_VERTEX);
        var pipeline=RenderSystem.getCompiledPipeline(PIPE);
        try(var pass=frame.encoder().createRenderPass(MeshRenderer.descriptor("Prism pose echoes",frame,null))) {
            pass.setPipeline(pipeline);
            pass.setUniform("Projection",frame.projection());
            pass.setUniform("Poses",view,RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.setVertexBuffer(0,skin.vertices().slice()); pass.setVertexBuffer(1,buffer);
            pass.draw(cost,count,first,0);
        }
        track.drawn=count;
    }
}
