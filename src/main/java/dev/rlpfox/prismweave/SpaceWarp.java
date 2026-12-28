package dev.rlpfox.prismweave;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.*;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;
import java.nio.*;
import java.util.Optional;
import static dev.rlpfox.prismweave.PrismWeave.id;

/** 两个预览槽共用一次画面交换。不读取玻璃、反射或上帧的颜色。 */
final class SpaceWarp {
    static final RenderPipeline PIPE=pipeline(false), AIR=pipeline(true);
    private static TextureTarget mist;
    private static final DomainBudget budget=new DomainBudget();
    static String budgetStatus() { return budget.status(); }
    private static RenderPipeline pipeline(boolean volume) {
        var layout=BindGroupLayout.builder().withUniform("WarpData",UniformType.UNIFORM_BUFFER)
            .withUniform("WorldDepth",UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("SourceBlocks",UniformType.COMBINED_IMAGE_SAMPLER)
            .withUniform("MoonDepth",UniformType.COMBINED_IMAGE_SAMPLER);
        var builder=RenderPipeline.builder().withLocation(id(volume?"pipeline/moon_air":"pipeline/space_warp"))
            .withVertexShader(Identifier.fromNamespaceAndPath("minecraft","core/screenquad")).withFragmentShader(id("space_warp"))
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false);
        if(volume) builder.withShaderDefine("MOON_AIR");
        else layout.withUniform("Canvas",UniformType.COMBINED_IMAGE_SAMPLER).withUniform("MoonAir",UniformType.COMBINED_IMAGE_SAMPLER);
        return builder.withBindGroupLayout(layout.build())
            .withColorTargetState(new ColorTargetState(Optional.empty(),GpuFormat.RGBA16_FLOAT,ColorTargetState.WRITE_ALL)).build();
    }
    // 每槽一个跟随场、一个定点事件和一个神域。六位分块掩码共用一次画面交换。
    private static final int LIMIT=6;
    private static final ByteBuffer data=ByteBuffer.allocateDirect(16*(6*LIMIT+7)).order(ByteOrder.nativeOrder());
    private static final MoonShadow[] shadows={new MoonShadow(),new MoonShadow()};
    private static final ByteBuffer[] shadowData=new ByteBuffer[2];
    private static final ByteBuffer waterData=ByteBuffer.allocateDirect(4*MoonShadow.WIDTH).order(ByteOrder.nativeOrder());
    private static MoonShadow.Scene waterScene,inspected;
    private static double floorHeight=Double.NaN;
    private static GpuTexture atlas;
    private static GpuTextureView atlasView;
    static void release() {
        if(mist!=null) mist.destroyBuffers();
        mist=null; budget.reset();
        if(atlasView!=null) atlasView.close();
        if(atlas!=null) atlas.close();
        if(blockView!=null) blockView.close();
        if(blocks!=null) blocks.close();
        atlasView=blockView=null; atlas=blocks=null; waterScene=inspected=null; floorHeight=Double.NaN;
        tiles=uploaded=null; masks=null;
        for(var s:shadows) s.reset();
    }
    private static ByteBuffer masks;
    private static int[] tiles,uploaded;
    private static GpuTexture blocks;
    private static GpuTextureView blockView;
    private static int blockWidth,blockHeight;
    private static final int TILE=16;
    private record Field(float x,float y,float radius,float depth,int kind,float clock,float gain,float angle,
                         float range,float wave,float age,float lens,Vector4f moon,TrailFlow.V source,float reach) {}
    private record Sources(org.joml.Matrix4f vp,org.joml.Matrix4f view,net.minecraft.world.phys.Vec3 eye,int w,int h,float focal,float axisX,float axisY,Field[] fields) {
        Vector4f project(TrailFlow.V p) {
            return vp.transform(new Vector4f((float)(p.x()-eye.x),(float)(p.y()-eye.y),(float)(p.z()-eye.z),1));
        }
        void add(TrailFlow.V center,TrailFlow.V previous,float size,int kind,float clock,float gain) {
            add(center,previous,size,kind,clock,gain,null);
        }
        void add(TrailFlow.V center,TrailFlow.V previous,float size,int kind,float clock,float gain,EclipseDomain.Cue cue) {
            float angle=cue==null?0:cue.cover();
            if(gain<.005f) return;
            var point=project(center);
            if(!point.isFinite() || point.w<=.35f) return;
            float x=(.5f+.5f*point.x/point.w)*w,y=(.5f+.5f*point.y/point.w)*h;
            float lens=Math.min(.78f*h,size*focal/point.w),r=lens;
            if(cue!=null) {
                float extent=1.7f+Math.max(size,EclipseDomain.gravity(cue)+cue.flash()<.001f?0:EclipseDomain.field(cue));
                r=EclipseDomain.projected(extent,point.w,focal,(float)Math.hypot(x-axisX,y-axisY));
                lens=Math.min(1.05f*h,(2.9f+1.35f*cue.charge()+1.1f*cue.spread())*focal/point.w);
                r=Math.max(r,lens);
            }
            if(r<1 || x < -r || y < -r || x>w+r || y>h+r) return;
            if(previous!=null) {
                var from=project(previous);
                if(from.isFinite() && from.w>.35f) angle=(float)Math.atan2(y-(.5f+.5f*from.y/from.w)*h,x-(.5f+.5f*from.x/from.w)*w);
            }
            Vector4f well=null; TrailFlow.V source=null;
            if(cue!=null) {
                var origin=new TrailFlow.V(eye.x,eye.y,eye.z);
                var moon=EclipseDomain.moon(center.sub(origin),cue);
                source=moon.add(origin);
                well=view.transform(new Vector4f((float)moon.x(),(float)moon.y(),(float)moon.z(),1));
                well.z=-well.z; well.w=EclipseDomain.gravity(cue);
            }
            Field f=new Field(x,y,r,point.w,kind,clock,gain,angle,size,
                cue==null?0:EclipseDomain.wave(cue),cue==null?0:cue.age(),lens,well,source,cue==null?0:EclipseDomain.field(cue));
            for(int i=0;i<LIMIT;i++) {
                if(fields[i]==null) { fields[i]=f; return; }
                if(f.depth<fields[i].depth) { var later=fields[i]; fields[i]=f; f=later; }
            }
        }
        void collect(MotionFx.Track track,MotionFx.Warp mode) {
            var sample=track.history.back(0);
            float clock=(float)((sample.time()/6.4)%1);
            if(mode!=MotionFx.Warp.ECLIPSE) {
                var c=sample.state().center();
                add(new TrailFlow.V(c.x,c.y,c.z),null,1.7f,mode.ordinal(),clock,1);
                return;
            }
            var m=track.motion;
            var pair=track.history.at(sample.time()-.085);
            var from=pair==null?null:pair.older().state().span().tip().lerp(pair.newer().state().span().tip(),pair.mix());
            add(sample.state().span().tip(),from,.42f+.39f*m.energy(),5,clock,m.energy()*track.light());
            var q=track.cue;
            if(q!=null && track.distance<=18) {
                var c=sample.state().center();
                double range=eye.distanceTo(c);
                if(range>.62 && Math.hypot(c.x-eye.x,c.z-eye.z)>.001) {
                    float fade=EclipseDomain.proximity(range)*(float)Math.clamp((18-track.distance)*.5,0,1);
                    add(new TrailFlow.V(c.x,c.y,c.z),null,EclipseDomain.radius(q),7,q.flash(),q.light()*q.open()*fade,q);
                }
            }
            if(q!=null && q.age()>=6 && q.age()<7.25f) {
                var c=sample.state().center();
                add(new TrailFlow.V(c.x,c.y,c.z),null,2.35f,6,(q.age()-6)/1.25f,q.flash());
            } else {
                var pulse=m.pulse();
                if(pulse!=null) add(pulse.origin(),null,1.23f,6,(float)((sample.time()-pulse.time())/.54),pulse.power()*track.light());
            }
        }
        void write(float strength) {
            data.clear();
            int count=0;
            for(var f:fields) {
                if(f==null) data.putLong(0).putLong(0);
                else { data.putFloat(f.x).putFloat(f.y).putFloat(f.radius).putFloat(f.depth); count++; }
            }
            for(var f:fields) {
                if(f==null) data.putLong(0).putLong(0);
                else data.putFloat(f.kind).putFloat(f.clock).putFloat(f.gain).putFloat(f.angle);
            }
            for(var f:fields) {
                if(f==null) data.putLong(0).putLong(0);
                else data.putFloat(f.range).putFloat(f.wave).putFloat(f.age).putFloat(f.lens);
            }
            data.putFloat(count).putFloat(strength).putFloat(MotionFx.scattering()).putFloat(budget.mobile()?1:0);
        }
    }
    private static void uploadShadows(PrismGraph.Frame frame,Sources sources,MoonShadow.Scene scene) {
        int w=MoonShadow.WIDTH,h=MoonShadow.HEIGHT;
        int slot=0;
        if(scene!=inspected) {
            floorHeight=scene==null?Double.NaN:scene.floorHeight();
            inspected=scene;
        }
        for(var field:sources.fields) {
            if(field==null || field.source==null || scene==null || slot>=2) { data.putLong(0).putLong(0); continue; }
            if(field.source.y()>floorHeight && sources.eye.y>floorHeight) {
                // 平地只需一个相对高度，不再每次月轮移动都重投六面并上传深度图。
                data.putFloat(0).putFloat((float)(floorHeight-field.source.y())).putFloat(0).putFloat(-1);
                continue;
            }
            if(atlas==null) {
                var device=RenderSystem.getDevice();
                atlas=device.createTexture("Prism moon depth",GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.R32_FLOAT,w,h*2+1,1,1);
                atlasView=device.createTextureView(atlas);
            }
            var moon=field.source; var shadow=shadows[slot];
            if(shadow.draw(scene,moon.x(),moon.y(),moon.z())) {
                if(shadowData[slot]==null) shadowData[slot]=ByteBuffer.allocateDirect(w*h*4).order(ByteOrder.nativeOrder());
                var bytes=shadowData[slot]; shadow.pack(bytes.clear().asFloatBuffer());
                int rows=(1+2*shadow.layers)*MoonShadow.SIZE;
                frame.encoder().writeToTexture(atlas,bytes.limit(w*rows*4),0,0,0,h*slot,w,rows);
            }
            data.putFloat((float)(moon.x()-shadow.x)).putFloat((float)(moon.y()-shadow.y)).putFloat((float)(moon.z()-shadow.z)).putFloat(++slot+shadow.layers*.125f+shadow.glassFaces/512f);
        }
        if(slot>0 && scene!=waterScene) {
            waterData.clear();
            for(int bits:scene.water()) waterData.putFloat(bits);
            frame.encoder().writeToTexture(atlas,waterData.rewind(),0,0,0,2*h,w,1);
            waterScene=scene;
        }
        for(var field:sources.fields) {
            data.putFloat(field==null?0:field.reach);
            if(scene==null) data.putFloat(0).putLong(0);
            else data.putFloat((float)(sources.eye.x-scene.x())).putFloat((float)(sources.eye.y-scene.y())).putFloat((float)(sources.eye.z-scene.z()));
        }
    }
    private static void uploadBlocks(PrismGraph.Frame frame,Sources sources,double airScale) {
        int width=(sources.w+TILE-1)/TILE,height=(sources.h+TILE-1)/TILE;
        if(blocks==null || width!=blockWidth || height!=blockHeight) {
            if(blockView!=null) blockView.close();
            if(blocks!=null) blocks.close();
            blocks=RenderSystem.getDevice().createTexture("Prism warp source tiles",GpuTexture.USAGE_COPY_DST|GpuTexture.USAGE_TEXTURE_BINDING,
                GpuFormat.R32_FLOAT,width,height,1,1);
            blockView=RenderSystem.getDevice().createTextureView(blocks); blockWidth=width; blockHeight=height;
            masks=ByteBuffer.allocateDirect(width*height*4).order(ByteOrder.nativeOrder());
            tiles=new int[width*height]; uploaded=new int[width*height];
            uploaded[0]=-1;
        } else java.util.Arrays.fill(tiles,0);
        for(int index=0;index<LIMIT;index++) {
            var f=sources.fields[index]; if(f==null) continue;
            // 高六位只覆盖可见空气球，预留重建滤波边缘。引力仍用整个场。
            float air=airScale>0 && f.kind==7 && f.moon.z>.05f?EclipseDomain.projected(Math.min(2.72f,f.range),f.depth,sources.focal,
                (float)Math.hypot(f.x-sources.axisX,f.y-sources.axisY))+(float)(1.5/airScale):0;
            EclipseDomain.mark(tiles,width,height,TILE,f.x,f.y,f.radius,1<<index);
            if(air>0) EclipseDomain.mark(tiles,width,height,TILE,f.x,f.y,air,1<<(index+LIMIT));
        }
        // 相机不动、场已铺满时，复用上帧的分块纹理，不再等待重复上传。
        if(java.util.Arrays.equals(tiles,uploaded)) return;
        masks.clear();
        for(int mask:tiles) masks.putFloat(mask);
        frame.encoder().writeToTexture(blocks,masks.flip(),0,0,0,0,width,height);
        int[] swap=tiles; tiles=uploaded; uploaded=swap;
    }
    static String draw(PrismGraph.Frame frame,TemporalView temporal,boolean resolved,MotionFx.Track[] tracks,MotionFx.Warp mode,int strength,boolean limited) {
        if(frame.quality()==0) return "请开世界光影";
        if(ShadowPass.externalOptics()) return "外部光影";
        var projection=temporal.worldProjection(resolved);
        if(projection==null || !projection.isFinite() || Math.abs(projection.m23()+1)>.001f || Math.abs(projection.m33())>.001f
            || projection.m32()<=0 || Math.abs(projection.m11())<.001f || Math.abs(projection.m00())<.001f) return "投影不兼容";
        var camera=frame.level().cameraRenderState;
        int w=frame.width(),h=frame.height();
        var sources=new Sources(new org.joml.Matrix4f(projection).mul(camera.viewRotationMatrix),new org.joml.Matrix4f(camera.viewRotationMatrix),camera.pos,
            w,h,.5f*Math.max(w*Math.abs(projection.m00()),h*Math.abs(projection.m11())),
            (1-projection.m20())*.5f*w,(1-projection.m21())*.5f*h,new Field[LIMIT]);
        for(var track:tracks) if(track.active && track.distance<=32) sources.collect(track,mode);
        if(sources.fields[0]==null) return mode==MotionFx.Warp.ECLIPSE?"待动作入镜":"范围外";
        var depth=frame.image(PrismGraph.Image.DEPTH);
        if(depth.getWidth(0)!=w || depth.getHeight(0)!=h) return "深度不匹配";
        var source=frame.image(PrismGraph.Image.HDR);
        if(source.getWidth(0)!=w || source.getHeight(0)!=h) return "画面不匹配";
        var gpu=RenderSystem.getDevice().getDeviceInfo();
        budget.select(mode==MotionFx.Warp.ECLIPSE?MotionFx.profile:DomainBudget.Profile.DESKTOP,gpu.name());
        sources.write(strength*.01f);
        data.putFloat(projection.m32()).putFloat(projection.m22()).putFloat(gpu.isZZeroToOne()?1:0).putFloat(Math.min(16f,h*8f/1080));
        data.putFloat(resolved?temporal.jitterX():0).putFloat(resolved?temporal.jitterY():0).putFloat(1f/w).putFloat(1f/h);
        data.putFloat((1-projection.m20())*.5f*w).putFloat((1-projection.m21())*.5f*h)
            .putFloat(2f/(projection.m00()*w)).putFloat(2f/(projection.m11()*h));
        for(var field:sources.fields) {
            if(field==null || field.moon==null) data.putLong(0).putLong(0);
            else data.putFloat(field.moon.x).putFloat(field.moon.y).putFloat(field.moon.z).putFloat(field.moon.w);
        }
        var view=sources.view;
        float airFar=0;
        if(MotionFx.scattering()>0) for(var f:sources.fields) if(f!=null && f.kind==7 && f.moon.z>.05f)
            airFar=Math.max(airFar,f.depth+Math.min(2.72f,f.range));
        boolean scatter=airFar>0;
        int quality=frame.quality();
        if(scatter) budget.sample(System.nanoTime()); else budget.reset();
        double airScale=scatter?budget.scale(w,h,quality,limited):0;
        uploadBlocks(frame,sources,airScale);
        var sourceBlocks=blockView;
        int steps=scatter?budget.steps(quality,limited):0;
        data.putFloat(view.m10()).putFloat(view.m11()).putFloat(-view.m12()).putFloat(steps);
        var scene=MoonBlocks.scene;
        data.putFloat(view.m00()).putFloat(view.m01()).putFloat(-view.m02()).putFloat(scene==null?0:scene.levels());
        data.putFloat(view.m20()).putFloat(view.m21()).putFloat(-view.m22()).putFloat(airFar);
        uploadShadows(frame,sources,scene);
        var moonDepth=atlasView==null?sourceBlocks:atlasView;
        var params=frame.encoder().transientMemory().uploadGpu(data.flip(),256,GpuBuffer.USAGE_UNIFORM);
        var pipeline=RenderSystem.getCompiledPipeline(PIPE);
        var cache=RenderSystem.getSamplerCache();
        if(scatter) {
            int mw=(int)Math.ceil(w*airScale),mh=(int)Math.ceil(h*airScale);
            if(mist!=null && (mist.width!=mw || mist.height!=mh)) { mist.destroyBuffers(); mist=null; }
            if(mist==null) mist=new TextureTarget("Prism moon air",mw,mh,GpuFormat.RGBA16_FLOAT,null);
            var airPipeline=RenderSystem.getCompiledPipeline(AIR);
            var desc=RenderPassDescriptor.builder(()->"Prism moon air").withColorAttachment(mist.getColorTextureView()).build();
            try(var pass=frame.encoder().createRenderPass(desc)) {
                pass.setPipeline(airPipeline);
                pass.setUniform("WarpData",params);
                pass.setUniform("WorldDepth",depth,cache.getClampToEdge(FilterMode.NEAREST));
                pass.setUniform("SourceBlocks",sourceBlocks,cache.getClampToEdge(FilterMode.NEAREST));
                pass.setUniform("MoonDepth",moonDepth,cache.getClampToEdge(FilterMode.NEAREST));
                pass.draw(3,1,0,0);
            }
        }
        var airView=scatter?mist.getColorTextureView():sourceBlocks;
        frame.replaceHdr(target->{
            if(source==target) throw new IllegalStateException("空间扭曲不能原地采样");
            var desc=RenderPassDescriptor.builder(()->"Prism space warp").withColorAttachment(target).build();
            try(var pass=frame.encoder().createRenderPass(desc)) {
                pass.setPipeline(pipeline);
                pass.setUniform("WarpData",params);
                pass.setUniform("Canvas",source,cache.getClampToEdge(FilterMode.LINEAR));
                pass.setUniform("MoonAir",airView,cache.getClampToEdge(FilterMode.NEAREST));
                pass.setUniform("WorldDepth",depth,cache.getClampToEdge(FilterMode.NEAREST));
                pass.setUniform("SourceBlocks",sourceBlocks,cache.getClampToEdge(FilterMode.NEAREST));
                pass.setUniform("MoonDepth",moonDepth,cache.getClampToEdge(FilterMode.NEAREST));
                pass.draw(3,1,0,0);
            }
        });
        return null;
    }
}
