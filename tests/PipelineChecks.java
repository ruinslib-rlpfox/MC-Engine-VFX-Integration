package dev.rlpfox.prismweave;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.*;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import java.util.HashMap;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.List;
import static com.mojang.renderpearl.api.pipeline.BlendFactor.*;

/** 走客户端相同的注册入口，不创建窗口或显卡设备。 */
public final class PipelineChecks {
    private static NiagaraClip.Sprite sample(NiagaraClip clip,double t) {
        var points=new java.util.ArrayList<NiagaraClip.Sprite>();
        clip.sample(t,points::add);
        assert points.size()==1;
        return points.getFirst();
    }
    private static NiagaraClip clip(String text) throws java.io.IOException {
        return NiagaraClip.read(new java.io.StringReader(text));
    }
    private static void imports() throws java.io.IOException {
        var unity=clip(java.nio.file.Files.readString(java.nio.file.Path.of("tools/unity_preview.csv")));
        var ue=clip(java.nio.file.Files.readString(java.nio.file.Path.of("tools/unreal_preview.csv")));
        assert unity.duration()==2 && ue.duration()==2;
        for(int i=0;i<=120;i++) {
            var a=sample(unity,i/60d); var b=sample(ue,i/60d);
            assert a.id()==-1 && Math.abs(a.x()-b.x())<.0001 && Math.abs(a.y()-b.y())<.0001 && Math.abs(a.z()-b.z())<.0001;
            assert Math.abs(a.width()-b.width())<.0001 && Math.abs(a.height()-b.height())<.0001;
            assert a.degrees()==b.degrees() && a.r()==b.r() && a.g()==b.g() && a.b()==b.b() && a.alpha()==b.alpha();
        }
        assert sample(unity,.25).degrees()==360;
        String header="#prism unreal 24\nFrame,ID.Index,ID.AcquireTag,X,Y,Z,size,r,g,b,a\n";
        var generations=clip(header+"0,2,1,9,0,0,1,1,1,1,1\n12,2,2,99,0,0,1,1,1,1,1\n24,empty,,,,,,,,,\n");
        assert sample(generations,.25).x()==9 && sample(generations,.5).x()==99;
        generations.sample(1,p->{throw new AssertionError("空帧残留");});
        for(String bad:List.of(header.replace("24","0"),header+"-1,2,1,9,0,0,1,1,1,1,1\n",header+"0,empty,,,,,,,,,\n0,2,1,9,0,0,1,1,1,1,1\n")) {
            try { clip(bad); throw new AssertionError("错误表格未拦截"); } catch(java.io.IOException expected) {}
        }
        try(var reader=java.nio.file.Files.newBufferedReader(java.nio.file.Path.of("src/main/resources/assets/prismweave/niagara/preview.csv"))) {
            assert NiagaraClip.read(reader).duration()>0;
        }
        System.out.println("双引擎快照 121 个时刻、ID 重用、空帧、旧表兼容与错误拦截通过");
    }
    private static void region() {
        int w=1921,h=1081;
        var p=new org.joml.Matrix4f().perspective(1.2f,(float)w/h,.05f,1000);
        var bounds=new MeshLayout.Bounds(.3f,1.7f,.2f);
        var builder=new AssetRegion.Builder(p);
        var model=new org.joml.Matrix4f().translation(1,1,-5).rotateZ(.3f);
        builder.include(model,bounds);
        var r=builder.finish(w,h);
        assert r!=null && r.width()*r.height()<w*h/2;
        var random=new java.util.Random(49);
        for(int i=0;i<10000;i++) {
            var v=new org.joml.Vector4f((2*random.nextFloat()-1)*bounds.x(),(2*random.nextFloat()-1)*bounds.y(),(2*random.nextFloat()-1)*bounds.z(),1).mul(model).mul(p);
            float x=(v.x/v.w+1)*w/2,y=(v.y/v.w+1)*h/2;
            if(x>=0 && x<w && y>=0 && y<h) assert x>=r.x() && x<r.x()+r.width() && y>=r.y() && y<r.y()+r.height();
        }
        var regions=new java.util.ArrayList<AssetRegion>(); regions.add(r);
        r.outside(w,h,regions::add);
        var mask=new byte[w*h];
        for(var part:regions) for(int y=part.y();y<part.y()+part.height();y++) for(int x=part.x();x<part.x()+part.width();x++) mask[y*w+x]++;
        for(byte hits:mask) assert hits==1;
        builder.include(new org.joml.Matrix4f(),bounds);
        assert builder.finish(w,h)==null;
        assert ParticleRenderer.csvFormat().getStepRate()==1 && ParticleRenderer.csvFormat().getVertexSize()==NiagaraBridge.STRIDE;
        System.out.println("独立素材范围投影、全屏补齐和粒子实例布局通过");
    }
    private static void stability() throws java.io.IOException {
        var settings=new PrismSettings(new java.util.Properties());
        assert PrismGraph.FramePlan.select(settings.snapshot())==PrismGraph.FramePlan.ASSET_ONLY;
        for(int i=0;i<24;i++) {
            settings.set(PrismSettings.Key.QUALITY,1+i%3);
            var world=PrismGraph.FramePlan.select(settings.snapshot());
            assert world==PrismGraph.FramePlan.WORLD && world.models;
            assert world.sequence.equals(PrismGraph.stages(1));
            settings.set(PrismSettings.Key.DIFF,1);
            var diff=PrismGraph.FramePlan.select(settings.snapshot());
            assert diff==PrismGraph.FramePlan.DIFFERENCE && !diff.models;
            settings.compareGrid(PrismSettings.LIGHT_PANELS);
            var grid=PrismGraph.FramePlan.select(settings.snapshot());
            assert grid==PrismGraph.FramePlan.COMPARISON && !grid.models;
            assert grid.sequence.equals(List.of(PrismGraph.CAPTURE,PrismGraph.SIMULATION,PrismGraph.LIGHTING));
            settings.set(PrismSettings.Key.QUALITY,0);
            assert PrismGraph.FramePlan.select(settings.snapshot())==PrismGraph.FramePlan.ASSET_ONLY;
        }
        var dir=java.nio.file.Files.createTempDirectory("prism-batch-");
        var file=dir.resolve("manifest.json");
        var model=dir.resolve("Wing.glb");
        try {
            for(String engine:List.of("unity","unreal")) {
                var src=java.nio.file.Path.of("src/main/resources/assets/prismweave/meshes/"+engine+".glb");
                var data=java.nio.file.Files.readAllBytes(src);
                java.nio.file.Files.write(model,data);
                String valid="""
                    {"format":"prismweave.models","version":1,"engine":"%s","total":3,"success":1,"failed":1,"cancelled":true,
                    "items":[{"ok":true,"file":"Wing.glb","bytes":%d},{"ok":false,"error":"失败"}]}
                    """.formatted(engine,data.length);
                java.nio.file.Files.writeString(file,valid);
                var batch=BatchShelf.read(dir);
                assert batch.available()==1 && batch.pending()==1 && batch.side()==(engine.equals("unity")?1:0);
                for(String bad:List.of(valid.replace("\"version\":1","\"version\":2"),valid.replace("\"total\":3","\"total\":4097"),
                    valid.replace("\"success\":1","\"success\":0"),valid.replace("\"cancelled\":true","\"cancelled\":false"),
                    valid.replace("\"ok\":true","\"ok\":\"true\""))) {
                    java.nio.file.Files.writeString(file,bad);
                    try { BatchShelf.read(dir); throw new AssertionError("坏批次未被拦截"); }
                    catch(BatchShelf.InvalidManifest expected) {}
                }
                java.nio.file.Files.writeString(file,valid);
                for(int offset:new int[]{0,4,8}) {
                    var broken=data.clone(); broken[offset]^=1;
                    java.nio.file.Files.write(model,broken);
                    var failed=BatchShelf.read(dir);
                    assert failed.available()==0 && failed.entries().getFirst().note().contains("文件头");
                }
            }
        } finally {
            java.nio.file.Files.deleteIfExists(file); java.nio.file.Files.deleteIfExists(model); java.nio.file.Files.deleteIfExists(dir);
        }
        System.out.println("四种帧路径反复切换、双引擎批次版本、取消、计数及同大小坏文件检查通过");
    }
    private static ActionCues linkedSample(Path sample) throws IOException {
        GlbAsset asset;
        try(var stream=Files.newInputStream(sample)) { asset=GlbAsset.prepare(stream,GlbAsset.MaterialOptions.DEFAULT); }
        var model=asset.build(); var name=asset.localNames().getFirst(); int bone=asset.bones().getFirst();
        var cue=new ActionCues.Cue(ActionCues.Finish.ICE,true,bone,ActionCues.Window.CENTER);
        var settings=ActionCues.EMPTY.with(0,name,cue);
        assert settings.get(1,name).equals(ActionCues.Cue.DEFAULT);
        assert settings.with(0,name,cue.change("cueClear",asset.bones())).equals(ActionCues.EMPTY);
        settings.validate(0,model.skin().clips().keySet(),asset.bones());
        try { settings.validate(0,java.util.Set.of(),asset.bones()); throw new AssertionError("不存在的动作"); }
        catch(IllegalArgumentException expected) {}
        try { settings.validate(0,model.skin().clips().keySet(),List.of()); throw new AssertionError("不存在的骨骼"); }
        catch(IllegalArgumentException expected) {}
        assert cue.window().progress(.25)==0 && cue.window().progress(.75)==1 && cue.window().progress(.5)==.5;
        assert cue.style(.2,1)==0 && cue.style(.5,0)==0 && cue.style(.5,1)==125;
        double t=model.skin().clips().get(name).duration()*.5;
        asset.pose(model.skin(),name,t,name,t,0);
        var anchor=asset.posedBone(bone);
        assert anchor.isFinite();
        var particle=new NiagaraClip.Sprite(1,10,20,30,8,8,0,1,1,1,1);
        var attached=NiagaraBridge.attach(particle,new org.joml.Vector3f(1,2,3),0,1,.5f);
        assert attached.x()==-280 && attached.y()==90 && attached.z()==230 && attached.alpha()==.5f;
        return settings;
    }
    private static GlbAsset asset(Path file) throws IOException {
        try(var in=Files.newInputStream(file)) { return GlbAsset.prepare(in,GlbAsset.MaterialOptions.DEFAULT); }
    }
    private static void checkPlayback(GlbAsset asset,GlbAsset.Model model,int side,ActionCues cues,ParticleTake take) {
        cues.validate(side,model.skin().clips().keySet(),asset.bones());
        for(String name:asset.localNames()) {
            var cue=cues.get(side,name);
            String target=name.equals("swim")?"tail":side==0?"leftTip":"rightTip";
            assert asset.boneName(cue.bone()).equals(target):name+" 挂点错误";
            var clip=model.skin().clips().get(name);
            var track=new ModelMotion.Track(0,name,clip.duration(),clip.duration(),0);
            var motion=new ModelMotion(-1,false,0,track,track);
            var frozen=ModelMotion.Clock.LIVE.toggle(clip.duration()/2);
            double now=frozen.at(1000);
            assert motion.phase(side,now)==.5;
            var paused=ActionCues.sample(cue,motion.phase(side,frozen.at(2000)),cue,0,0);
            assert paused.progress()==.5 && paused.seconds(take.clip())==take.clip().duration()/2;
            var reverse=new ModelMotion.Cursor(name,clip.duration(),1,clip.intervals());
            var multiple=cue.change("cueAdd",asset.bones()).change("cueAdd",asset.bones()).change("cueAdd",asset.bones());
            assert multiple.anchors().size()==4 && multiple.bone()==cue.bone();
            pointEffects(multiple,asset.bones(),take,name);
            assert multiple.change("cueRemove",asset.bones()).anchors().size()==3;
            try { multiple.change("cueAdd",asset.bones()); throw new AssertionError("挂点上限失效"); }
            catch(IllegalArgumentException expectedError) {}
            for(int f=clip.intervals();f>=0;f--) {
                double expected=(double)f/clip.intervals();
                var seek=motion.seek(reverse.advance(f-clip.intervals()),now);
                double phase=seek.phase(side,frozen.at(3000));
                var link=ActionCues.sample(cue,phase,cue,0,0);
                assert link.progress()==expected && link.weight()==1 && !link.secondary();
                double t=phase*clip.duration();
                asset.pose(model.skin(),name,t,name,t,0);
                var anchor=asset.posedBone(cue.bone());
                var particle=sample(take.clip(),link.seconds(take.clip()));
                assert particle.equals(sample(take.clip(),expected*take.clip().duration()));
                var offsets=multiple.anchors().stream().map(id->id<0?new org.joml.Vector3f(model.center()):asset.posedBone(id)).toList();
                var batch=new GlbPreview.Linked(take,name,multiple,link,net.minecraft.world.phys.Vec3.ZERO,0,offsets,t/clip.duration());
                double seconds=link.seconds(take.clip());
                assert batch.driftMillis(seconds)<1e-6;
                assert Math.abs(batch.driftMillis(seconds+.015)-15)<1e-6;
                var unique=new java.util.HashSet<Long>();
                NiagaraBridge.distribute(batch,seconds,(index,p)->{
                    assert unique.add(NiagaraBridge.historyKey(index,p.id()));
                    assert p.equals(NiagaraBridge.attach(particle,offsets.get(index),1,0,1));
                });
                assert unique.size()==4;
                var attached=NiagaraBridge.attach(particle,anchor,1,0,link.weight());
                assert Math.abs((attached.y()-particle.y())*.01-anchor.x)<.00001;
                assert Math.abs((attached.z()-particle.z())*.01-anchor.y)<.00001;
                assert Math.abs((attached.x()-particle.x())*.01+anchor.z)<.00001;
            }
            var window=new ActionCues.Cue(cue.finish(),true,cue.bone(),ActionCues.Window.CENTER);
            assert ActionCues.sample(window,.249,cue,0,0)==null;
            assert ActionCues.sample(window,.25,cue,0,0).progress()==0;
            assert ActionCues.sample(window,.75,cue,0,0).progress()==1;
            assert ActionCues.sample(window,.751,cue,0,0)==null;
            assert ActionCues.sample(cue,.25,cue,.75,.6f).secondary();
            assert ActionCues.sample(cue,.25,cue,.75,.5f).progress()==.25;
            assert ActionCues.sample(cue,.25,ActionCues.Cue.DEFAULT,.75,1)==null;
            assert motion.phase(side,clip.duration())==0;
        }
    }
    private static void pointEffects(ActionCues.Cue original,List<Integer> bones,ParticleTake take,String name) {
        var cue=original.change("pointSize",bones,1).change("pointWindow",bones,1);
        for(int i=1;i<4;i++) for(int j=0;j<i;j++) cue=cue.change("pointEffect",bones,i);
        assert cue.effects().getFirst().equals(ActionCues.PointFx.DEFAULT);
        assert cue.change("cueWindow",bones).change("cueFinish",bones).effects().equals(cue.effects());
        assert cue.change("cueRemove",bones).effects().equals(cue.effects().subList(0,3));
        var offsets=java.util.Collections.nCopies(4,new org.joml.Vector3f());
        for(double phase:new double[]{.25,.75,.5,.25,0,1}) {
            var next=phase==.5?cue.change("pointOn",bones,2):cue;
            var sample=ActionCues.sample(next,phase,next,0,0);
            var batch=new GlbPreview.Linked(take,name,next,sample,net.minecraft.world.phys.Vec3.ZERO,0,offsets,phase);
            var drawn=new HashMap<Integer,NiagaraClip.Sprite>();
            double seconds=sample.seconds(take.clip());
            assert NiagaraBridge.distribute(batch,seconds,drawn::put)<1e-6;
            assert drawn.size()==next.activePoints(phase);
            assert drawn.get(0).equals(NiagaraBridge.attach(sample(take.clip(),seconds),offsets.get(0),1,0,1));
            assert drawn.containsKey(1)==(phase<=.5);
            if(phase<=.5) {
                var icy=drawn.get(1);
                assert icy.width()==sample(take.clip(),seconds*2).width()*1.5f;
                assert icy.b()>icy.r();
            }
            assert drawn.containsKey(2)==(phase!=.5);
            if(phase!=.5) assert drawn.get(2).r()>drawn.get(2).b();
            assert drawn.get(3).b()>drawn.get(3).g();
        }
        for(int i=0;i<4;i++) cue=cue.change("pointOn",bones,i);
        assert ActionCues.sample(cue,.25,cue,0,0)==null;
        assert ActionCues.sample(cue,.25,original,.75,.4f).secondary();
    }
    private static void transfer(Path ue,Path unity) throws IOException {
        Path root=Files.createTempDirectory("prism-transfer-");
        try {
            var source=Files.createDirectory(root.resolve("来源"));
            var dest=Files.createDirectories(root.resolve("另一台/config/prismweave/packs"));
            var takes=new HashMap<Integer,ParticleTake>();
            var cues=ActionCues.EMPTY;
            for(int i=0;i<2;i++) {
                String key=i==0?"unreal_preview":"unity_preview";
                var csv=source.resolve(key+".csv"); var json=source.resolve(key+".json");
                Files.writeString(csv,Files.readString(Path.of("tools",key+".csv")).replace("0.12","0.23"));
                Files.copy(Path.of("tools",key+".json"),json);
                takes.put(i,ParticleTake.load(source,key,null,null));
                Files.delete(csv); Files.delete(json);
                var a=asset(i==0?ue:unity); a.build();
                cues=cues.fill(i,a.localNames(),a.bones(),a::boneName);
                var edited=cues.with(i,"swim",new ActionCues.Cue(ActionCues.Finish.STEEL,false,-1,ActionCues.Window.LAST));
                assert edited.fill(i,a.localNames(),a.bones(),a::boneName).equals(edited);
            }
            var saved=saveCopy(source,ue,unity,cues,takes);
            var moved=Files.move(saved.manifest().getParent(),dest.resolve("改名组合"));
            Files.delete(source);
            var entry=PrismResourceManager.scan(dest).entries().getFirst();
            assert entry.problem().isEmpty();
            var pack=PrismResourceManager.readComposite(entry.manifest());
            assert pack.root().equals(moved.toRealPath()) && pack.cues().equals(cues);
            for(int i=0;i<2;i++) {
                var loaded=pack.particles().get(i);
                assert loaded.tableText().equals(takes.get(i).tableText());
                assert loaded.material().packedJson().equals(takes.get(i).material().packedJson());
                var a=asset(i==0?pack.pair().unreal():pack.pair().unity());
                checkPlayback(a,a.build(),i,pack.cues(),loaded);
            }
            var copy=saveCopy(dest,pack.pair().unreal(),pack.pair().unity(),pack.cues(),pack.particles());
            assert PrismResourceManager.readComposite(copy.manifest()).particles().size()==2;
            var csv=moved.resolve("unity_preview.csv");
            Files.writeString(csv,takes.get(0).tableText());
            try { PrismResourceManager.readComposite(entry.manifest()); throw new AssertionError("串侧粒子被接受"); }
            catch(IOException expected) {}
            Files.writeString(csv,takes.get(1).tableText());
            Files.delete(moved.resolve("unreal_particle.json"));
            try { PrismResourceManager.readComposite(entry.manifest()); throw new AssertionError("丢失粒子材质未拦截"); }
            catch(IOException expected) {}
            assert PrismResourceManager.scan(dest).entries().stream().filter(e->!e.problem().isEmpty()).count()==1;
            System.out.println("双侧四段动作逐帧、暂停与时段边界、换目录恢复、二次保存、粒子缺失和串侧检查通过");
        } finally {
            try(var walk=Files.walk(root)) {
                for(var file:walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
    }
    private static PrismResourceManager.Entry saveCopy(Path root,Path ue,Path unity,ActionCues cues,java.util.Map<Integer,ParticleTake> takes) throws IOException {
        try(var a=Files.newInputStream(ue);var b=Files.newInputStream(unity)) {
            return PrismResourceManager.save(root,"换机测试",a,b,cues,takes);
        }
    }
    private static void portable(Path root,Path ue,Path unity) throws IOException {
        var snapshots=new HashMap<Integer,PrismResourceManager.Snapshot>();
        var takes=new HashMap<Integer,ParticleTake>();
        var cues=ActionCues.EMPTY;
        var config="{\"prismPacking\":\"orm\",\"prismFlipNormalY\":true,\"bones\":{\"tail\":\"tail\"}}";
        var tint=UeMaterial.read(new java.io.StringReader("""
            {"TextureParameterValues":[{"ParameterName":"ParticleTexture","ParameterValue":"example:textures/wing.png"}]}
            """));
        // 用内存中的色值做 PNG 通道顺序测试，不依赖机器上的资源包。
        var image=new java.awt.image.BufferedImage(2,1,java.awt.image.BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0,0,0xb0123456); image.setRGB(1,0,0xff654321);
        var data=new java.io.ByteArrayOutputStream(); javax.imageio.ImageIO.write(image,"png",data);
        var key=new PoseKeys.Offset(11,0,1,0,0,-9,PoseKeys.Ease.BEZIER);
        for(int i=0;i<2;i++) {
            var model=asset(i==0?ue:unity); model.build();
            int node=model.bones().getFirst();
            model.edits.put("swim",node,1,key);
            model.edits.setLayer("swim",0,new PoseKeys.Layer("glide",java.util.Set.of(node),30));
            snapshots.put(i,new PrismResourceManager.Snapshot(config,model.identity(),model.edits.snapshot()));
            cues=cues.fill(i,model.localNames(),model.bones(),model::boneName);
            cues=cues.with(i,"glide",cues.get(i,"glide").change("cueAdd",model.bones()).change("pointEffect",model.bones(),1)
                .change("pointWindow",model.bones(),1).change("pointSize",model.bones(),0).change("pointOn",model.bones(),0));
            var source=ParticleTake.load(Path.of("tools"),i==0?"unreal_preview":"unity_preview",null,null);
            takes.put(i,new ParticleTake(source.clip(),tint,true,source.tableText()));
        }
        PrismResourceManager.Entry entry;
        try(var a=Files.newInputStream(ue); var b=Files.newInputStream(unity)) {
            entry=PrismResourceManager.save(root,"依赖",a,b,cues,takes,snapshots,path->new java.io.ByteArrayInputStream(data.toByteArray()));
        }
        var moved=Files.move(entry.manifest().getParent(),root.resolve("无外部资源"));
        var file=moved.resolve("prismweave-pack.json");
        var pack=PrismResourceManager.readComposite(file);
        assert pack.cues().equals(cues);
        for(int i=0;i<2;i++) {
            var state=pack.states().get(i);
            assert state.config().equals(config);
            var saved=pack.particles().get(i).spriteMap();
            assert java.util.Arrays.equals(saved.png(),data.toByteArray());
            assert saved.image().pixels().getInt(0)==0x123456b0;
            var model=asset(i==0?pack.pair().unreal():pack.pair().unity()); var built=model.build();
            var clips=built.skin().clips();
            model.edits.restore(state.poses(),model.identity(),clips,model.bones(),true);
            assert key.equals(model.edits.keys("swim",model.bones().getFirst()).get(1));
            assert model.edits.layer("swim",0).percent()==30;
            try { model.edits.restore(state.poses(),"wrong",clips,model.bones(),true); throw new AssertionError("接受了其他模型的编辑"); }
            catch(IOException expected) {}
            snapshots.put(i,new PrismResourceManager.Snapshot(state.config(),model.identity(),model.edits.snapshot()));
        }
        try(var a=Files.newInputStream(pack.pair().unreal()); var b=Files.newInputStream(pack.pair().unity())) {
            var copy=PrismResourceManager.save(root,"迁移后再存",a,b,pack.cues(),pack.particles(),snapshots,path->{throw new AssertionError("访问了外部资源");});
            assert PrismResourceManager.readComposite(copy.manifest()).particles().get(0).spriteMap()!=null;
        }
        Path inbox=root.resolve("接收方/packs"), exports=root.resolve("发出");
        for(int i=0;i<2;i++) try(var a=Files.newInputStream(pack.pair().unreal()); var b=Files.newInputStream(pack.pair().unity())) {
            Path archive=PrismArchive.export(exports,"测试包",a,b,cues,pack.particles(),snapshots,path->{throw new AssertionError("依赖外部贴图");});
            assert PrismArchive.accepts(archive);
            var incoming=PrismArchive.stage(inbox,archive);
            Files.delete(archive);
            assert incoming.cues().equals(cues);
            assert PrismResourceManager.scan(inbox).entries().size()==i;
            assert incoming.states().equals(pack.states());
            assert incoming.particles().get(0).spriteMap()!=null;
            var ready=PrismArchive.publish(incoming);
            assert Files.mismatch(ue,ready.unreal())==-1 && Files.mismatch(unity,ready.unity())==-1;
            assert PrismResourceManager.scan(inbox).entries().size()==i+1;
        }
        try(var files=Files.list(exports)) { assert files.count()==0; }
        var broken=exports.resolve("broken.prismpack");
        for(String bad:List.of("../escaped","unreal.glb","prismweave-pack.json","truncated")) {
            try(var out=new java.util.zip.ZipOutputStream(Files.newOutputStream(broken))) {
                out.putNextEntry(new java.util.zip.ZipEntry(bad)); out.write(1); out.closeEntry();
            }
            if(bad.equals("truncated")) Files.writeString(broken,"broken");
            try { PrismArchive.stage(inbox,broken); throw new AssertionError("接受坏包"); } catch(IOException expected) {}
            try(var files=Files.list(inbox)) { assert files.count()==2; }
        }
        String manifest=Files.readString(file);
        for(String invalid:List.of(manifest.replace("FROST","UNKNOWN"),manifest.replace("\"on\":false","\"on\":0"),manifest.replace("\"pointEffects\":[","\"pointEffects\":[{},"))) {
            assert !invalid.equals(manifest);
            Files.writeString(file,invalid);
            try { PrismResourceManager.readComposite(file); throw new AssertionError("接受无效单点设置"); } catch(IOException expected) {}
        }
        System.out.println("逐点特效、大小、时段、单文件迁移、同名保留与失败清理检查通过");
        for(var bad:List.of("[-1,-1]","[1,2,3,4]","[1.5]","[\"1\"]")) {
            String invalid=manifest.replaceAll("\"extraBones\":\\[[^\\]]+\\]","\"extraBones\":"+bad);
            assert !invalid.equals(manifest);
            Files.writeString(file,invalid);
            try { PrismResourceManager.readComposite(file); throw new AssertionError("接受无效挂点"); } catch(IOException expected) {}
        }
        Files.writeString(file,manifest);
        for(String name:List.of("unity_particle.png","unreal_poses.json")) {
            var dep=moved.resolve(name); var bytes=Files.readAllBytes(dep); Files.delete(dep);
            try { PrismResourceManager.readComposite(file); throw new AssertionError("接受缺失依赖"); } catch(IOException expected) {}
            Files.write(dep,bytes);
        }
        Files.writeString(moved.resolve("unreal_particle.png"),"broken");
        try { PrismResourceManager.readComposite(file); throw new AssertionError("接受损坏贴图"); } catch(IOException expected) {}
        System.out.println("四挂点共用时间与独立历史、包内贴图通道、关键帧、分层及无外部资源二次保存检查通过");
    }
    private static void composite() throws IOException {
        var root=Files.createTempDirectory("prism-pair-");
        var samples=Path.of("src/main/resources/assets/prismweave/meshes");
        var ue=samples.resolve("unreal.glb"); var unity=samples.resolve("unity.glb");
        try {
            transfer(ue,unity);
            assert PrismResourceManager.scan(root).entries().isEmpty();
            for(int n=0;n<2;n++) try(var a=Files.newInputStream(ue); var b=Files.newInputStream(unity)) {
                var cues=n==0?ActionCues.EMPTY:linkedSample(ue);
                var saved=PrismResourceManager.save(root,"同名试验",a,b,cues);
                var pair=PrismResourceManager.readComposite(saved.manifest());
                assert pair.cues().equals(cues);
                if(n==1) {
                    var text=Files.readString(saved.manifest());
                    for(String bad:List.of(text.replace("ICE","INVALID"),text.replace("true","1"),text.replace("CENTER","INVALID"))) {
                        Files.writeString(saved.manifest(),bad);
                        try { PrismResourceManager.readComposite(saved.manifest()); throw new AssertionError("无效联动被接受"); }
                        catch(IOException expected) {}
                    }
                    Files.writeString(saved.manifest(),text);
                    System.out.println("动作材质权重、骨骼挂点、粒子时段、旧包兼容与联动读回检查通过");
                }
                assert pair.name().equals("同名试验") && Files.mismatch(ue,pair.pair().unreal())==-1;
                assert Files.mismatch(unity,pair.pair().unity())==-1;
            }
            var list=PrismResourceManager.scan(root).entries();
            assert list.size()==2 && !list.get(0).manifest().equals(list.get(1).manifest());
            var file=list.getFirst().manifest();
            var valid=Files.readString(file);
            for(String bad:List.of(valid.replace("unity.glb","../unity.glb"),valid.replace("unity.glb","unreal.glb"),
                valid.replace("unity.glb",""), valid.replace("\"version\":1","\"version\":2"))) {
                Files.writeString(file,bad);
                try { PrismResourceManager.readComposite(file); throw new AssertionError("无效组合包被接受"); }
                catch(IOException expected) {}
            }
            Files.writeString(file,valid);
            var damaged=Files.readAllBytes(unity); damaged[0]=0;
            Files.write(file.resolveSibling("unity.glb"),damaged);
            var checked=PrismResourceManager.scan(root).entries();
            assert checked.getFirst().problem().contains("Unity") && checked.getLast().problem().isEmpty();
            try(var a=Files.newInputStream(ue); var b=new java.io.ByteArrayInputStream(damaged)) {
                PrismResourceManager.save(root,"坏包",a,b); throw new AssertionError("未阻止坏包写入");
            } catch(IOException expected) {}
            try(var dirs=Files.list(root)) { assert dirs.count()==2; }
            portable(root,ue,unity);
        } finally {
            try(var walk=Files.walk(root)) {
                for(var path:walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("组合包原件读回、同名保留、坏包隔离与失败清理通过");
    }
    private static void quickEffects() {
        for(int width:new int[]{320,355,427,640,1920}) for(int height:new int[]{200,240,270,360,1080}) {
            var layout=EffectPanel.Layout.fit(width,height,6);
            assert layout.left()>0 && layout.y()>=0 && layout.bottom()<=height && layout.right()<=width;
            assert layout.rowWidth()>=135 && layout.width()<=210 && layout.x()<width/8;
            int bar=layout.right()-8;
            assert layout.onBar(bar,layout.top());
            assert layout.scrollTo(layout.top()-10,20)==0;
            assert layout.scrollTo(layout.bottom(),20)==14;
            for(int first=0;first<=14;first++) {
                int thumbY=layout.thumbY(first,20);
                assert layout.scrollTo(thumbY,20)==first;
                assert thumbY>=layout.top() && thumbY+layout.thumb(20)<=layout.top()+layout.track();
            }
            for(int i=0;i<6;i++) {
                double y=layout.top()+(i+.5)*layout.step();
                assert layout.hit(layout.left()+16,y)==i;
                assert layout.hit(layout.left()+layout.rowWidth()-19,y)==i;
                assert layout.hit(bar,y)==-1;
                assert layout.hit(layout.left()+16,layout.top()+(i+1)*layout.step()-.5)==-1;
            }
            assert layout.hit(layout.right()-41,layout.bottom()-16)==6;
            assert layout.hit(layout.right()-17,layout.y()+15)==7;
            assert layout.hit(layout.x()-1,layout.y()+15)==-1;
        }
        var state=new java.util.concurrent.atomic.AtomicReference<>(EffectPanel.Status.OFF);
        var row=new EffectPanel.Row("回放",0,state::get,()->{
            state.set(EffectPanel.Status.waiting("读取中")); return "开始";
        },()->state.set(EffectPanel.Status.OFF));
        var panel=new EffectPanel(List.of(row),row.stop());
        row.toggle(); assert row.status().enabled();
        row.toggle(); assert !row.status().enabled();
        state.set(EffectPanel.Status.live("循环中"));
        var reopened=new EffectPanel(panel.rows,panel.stopAll);
        assert reopened.rows.getFirst().status().enabled();
        reopened.stopAll.run(); assert !row.status().enabled();
        state.set(EffectPanel.Status.fault("读取失败"));
        assert !row.status().enabled();
        row.toggle(); assert row.status().mode()==EffectPanel.Mode.WAIT;
        var blocked=new EffectPanel.Row("喷泉",0,()->EffectPanel.Status.OFF,()->"太近",()->{throw new AssertionError();});
        assert blocked.toggle().equals("太近") && !blocked.status().enabled();
        System.out.println("快捷特效面板：行命中、取消等候、外部状态同步、全部关闭与失败重试通过");
    }
    private static void settingsUpgrade() throws IOException {
        var dir=Files.createTempDirectory("prismweave-settings-");
        var old=dir.resolve("prism-fx.properties");
        var current=dir.resolve("prismweave.properties");
        try {
            Files.writeString(old,"QUALITY=1\n");
            var settings=new PrismSettings(PrismSettings.load(dir));
            assert settings.get(PrismSettings.Key.QUALITY)==1;
            settings.set(PrismSettings.Key.QUALITY,0);
            settings.save(dir);
            assert Files.isRegularFile(current) && Files.readString(old).equals("QUALITY=1\n");
            assert "0".equals(PrismSettings.load(dir).getProperty("QUALITY"));
        } finally {
            Files.deleteIfExists(current);
            Files.deleteIfExists(old);
            Files.delete(dir);
        }
    }
    public static void main(String[] args) throws java.io.IOException {
        settingsUpgrade();
        quickEffects();
        composite();
        stability();
        imports();
        region();
        var pipelines = new HashMap<String, List<ColorTargetState>>();
        PrismWeave.register(new RegisterRenderPipelinesEvent((pipe, optional) -> {
            var name = pipe.getLocation().getPath();
            var targets = pipe.getColorTargetStates();
            if (pipelines.put(name, targets) != null) throw new AssertionError("重复注册：" + name);
            assert targets.stream().map(ColorTargetState::blendFunction).distinct().count() <= 1 : name;
        }));
        var settings = new PrismSettings(new java.util.Properties());
        assert settings.get(PrismSettings.Key.QUALITY) == 0;
        assert PrismGraph.stages(0).equals(List.of(PrismGraph.CAPTURE, PrismGraph.SIMULATION, PrismGraph.HDR_EFFECTS));
        for (var name : List.of("base", "view")) {
            var target = pipelines.get("pipeline/prism_asset_" + name).getFirst();
            boolean output = name.equals("view");
            assert target.format() == (output ? GpuFormat.RGBA8_UNORM : GpuFormat.RGBA16_FLOAT);
            assert target.writeMask() == (output ? ColorTargetState.WRITE_COLOR : ColorTargetState.WRITE_ALL);
            assert target.blendFunction().isEmpty();
        }
        for (int mode = 1; mode <= 3; mode++) {
            var props = new java.util.Properties();
            props.setProperty("QUALITY", Integer.toString(mode));
            props.setProperty("AA_MODE", "2");
            settings = new PrismSettings(props);
            assert settings.get(PrismSettings.Key.QUALITY) == mode && settings.snapshot().temporal();
            assert PrismGraph.stages(mode).containsAll(List.of(PrismGraph.HDR_EFFECTS, PrismGraph.LIGHTING, PrismGraph.COMPOSITE));
            settings.set(PrismSettings.Key.DIFF, 1);
            settings.set(PrismSettings.Key.MOTION_VIEW, 1);
            settings.compareGrid(PrismSettings.LIGHT_PANELS);
            assert settings.comparing();
            settings.set(PrismSettings.Key.QUALITY, 0);
            assert !settings.comparing();
            settings.compareGrid(PrismSettings.POST_PANELS);
            assert !settings.comparing() && !settings.snapshot().temporal();
            assert !settings.snapshot().on(PrismSettings.Key.DIFF) && !settings.snapshot().on(PrismSettings.Key.MOTION_VIEW);
            assert settings.snapshot().on(PrismSettings.Key.PARTICLE_LIGHTS);
            settings.set(PrismSettings.Key.QUALITY, mode);
            assert settings.snapshot().temporal();
        }
        System.out.println("原版画面素材通道、旧配置、光影开关往返与对照退出通过");
        var sum = new BlendFunction(ONE, ONE, BlendOp.ADD, ONE, ONE, BlendOp.MAX);
        for (var type : List.of("csv", "gpu", "mesh1", "mesh2")) {
            for (var scale : List.of("", "_half")) {
                for (var tracked : List.of(false, true)) {
                    var name = "pipeline/niagara_" + type + (tracked ? "_tracked" : "_weighted") + scale;
                    var targets = pipelines.get(name);
                    assert targets.size() == (tracked ? 5 : 3) : name;
                    int stride = 0;
                    for (int i = 0; i < targets.size(); i++) {
                        var target = targets.get(i);
                        assert target.blendFunction().orElseThrow().equals(sum) : name;
                        assert target.format() == (i == 1 || i == 4 ? GpuFormat.RG16_FLOAT : GpuFormat.RGBA16_FLOAT) : name;
                        stride += ParticleMemory.channelBytes(i);
                    }
                    assert stride == new ParticleMemory(true,tracked,false,false,1,false).stride() : name;
                }
            }
        }
        for (var suffix : List.of("", "_half", "_detail")) {
            var targets = pipelines.get("pipeline/particle_history" + suffix);
            assert targets.size() == 2;
            assert targets.get(0).blendFunction().orElseThrow().equals(new BlendFunction(ONE, ONE_MINUS_SRC_ALPHA, ONE, ZERO));
            assert targets.get(0).writeMask() == ColorTargetState.WRITE_COLOR;
            assert targets.get(1).writeMask() == ColorTargetState.WRITE_ALL;
        }
        System.out.println("绘图管线注册通过：" + pipelines.size() + " 条，含 16 条分层粒子管线和 3 条历史合成管线");
    }
}
