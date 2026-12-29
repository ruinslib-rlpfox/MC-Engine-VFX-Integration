package dev.rlpfox.prismweave;
import java.nio.*;
import java.nio.file.*;
import java.io.*;

public class SkinChecks {
    static void dump(String name,ByteBuffer buf) throws IOException {
        var bytes=new byte[buf.remaining()]; buf.duplicate().get(bytes);
        Files.write(Path.of("build/inspection/"+name+".bin"),bytes);
    }
    private static void materialFixture(Path root) throws IOException {
        var raw=ByteBuffer.wrap(Files.readAllBytes(root.resolve("meshes/unity.glb"))).order(ByteOrder.LITTLE_ENDIAN);
        var utf=java.nio.charset.StandardCharsets.UTF_8;
        var doc=com.google.gson.JsonParser.parseString(new String(raw.array(),20,raw.getInt(12),utf)).getAsJsonObject();
        raw.position(28+raw.getInt(12)); int offset=raw.remaining();
        // 只在内存中构造数值样本，检查同一图片复用、透明通道和线性参数。
        var sample=new java.awt.image.BufferedImage(1,1,java.awt.image.BufferedImage.TYPE_INT_ARGB);
        sample.setRGB(0,0,0x804060ff); var buf=new ByteArrayOutputStream(); javax.imageio.ImageIO.write(sample,"png",buf);
        var views=doc.getAsJsonArray("bufferViews"); int id=views.size();
        views.add(com.google.gson.JsonParser.parseString("{\"buffer\":0,\"byteOffset\":"+offset+",\"byteLength\":"+buf.size()+"}"));
        doc.add("images",com.google.gson.JsonParser.parseString("[{\"bufferView\":"+id+",\"mimeType\":\"image/png\"}]"));
        doc.add("textures",com.google.gson.JsonParser.parseString("[{\"source\":0}]"));
        doc.getAsJsonArray("buffers").get(0).getAsJsonObject().addProperty("byteLength",offset+buf.size());
        var mat=doc.getAsJsonArray("materials").get(0).getAsJsonObject();
        mat.getAsJsonObject("pbrMetallicRoughness").add("metallicRoughnessTexture",com.google.gson.JsonParser.parseString("{\"index\":0}"));
        mat.add("normalTexture",com.google.gson.JsonParser.parseString("{\"index\":0,\"scale\":0.7,\"extensions\":{\"KHR_texture_transform\":{\"offset\":[0.5,0],\"scale\":[3,2]}}}"));
        mat.add("occlusionTexture",com.google.gson.JsonParser.parseString("{\"index\":0,\"strength\":0.4}"));
        mat.add("extensions",com.google.gson.JsonParser.parseString("""
            {"KHR_materials_anisotropy":{"anisotropyStrength":0.8,"anisotropyRotation":1.5707963,
            "anisotropyTexture":{"index":0,"extensions":{"KHR_texture_transform":{"offset":[0.25,0.5]}}}},
            "KHR_materials_sheen":{"sheenColorFactor":[0.3,0.5,0.7],"sheenRoughnessFactor":0.4,
            "sheenColorTexture":{"index":0},"sheenRoughnessTexture":{"index":0}},
            "KHR_materials_specular":{"specularFactor":0.6,"specularColorFactor":[0.7,0.8,0.9],
            "specularTexture":{"index":0},"specularColorTexture":{"index":0}},
            "KHR_materials_ior":{"ior":2},"KHR_materials_clearcoat":{"clearcoatFactor":0.8,"clearcoatRoughnessFactor":0.25,
            "clearcoatTexture":{"index":0},"clearcoatRoughnessTexture":{"index":0},"clearcoatNormalTexture":{"index":0,"scale":0.3}}}
            """));
        var parts=doc.getAsJsonArray("meshes").get(0).getAsJsonObject().getAsJsonArray("primitives");
        parts.get(1).getAsJsonObject().addProperty("material",0);
        var reduced=parts.get(1).getAsJsonObject().deepCopy();
        reduced.add("extras",com.google.gson.JsonParser.parseString("{\"prismLod\":1}"));
        parts.add(reduced);
        byte[] json=doc.toString().getBytes(utf); int n=(json.length+3)&~3,bytes=(offset+buf.size()+3)&~3;
        var glb=ByteBuffer.allocate(28+n+bytes).order(ByteOrder.LITTLE_ENDIAN);
        glb.putInt(0x46546c67).putInt(2).putInt(glb.capacity()).putInt(n).putInt(0x4e4f534a).put(json);
        while(glb.position()<20+n) glb.put((byte)32);
        glb.putInt(bytes).putInt(0x004e4942).put(raw).put(buf.toByteArray());
        int i=0;
        for(String packing:new String[]{"gltf","orm","unity","hdrp"}) {
            var model=GlbAsset.prepare(new ByteArrayInputStream(glb.array()),new GlbAsset.MaterialOptions(packing,true)).build();
            assert model.parts().size()==2 && model.imageBytes()==4;
            var part=model.parts().getFirst(); assert part.count()==906 && part.metal()==part.ao() && part.normal()==part.ao();
            assert (part.metal().pixels().get(3)&255)==128;
            var u=part.parameters().duplicate().order(ByteOrder.nativeOrder());
            assert u.remaining()==592 && u.getFloat(60)==i && u.getFloat(64)==.7f && u.getFloat(68)==-1;
            assert part.grain()==part.metal() && u.getFloat(544)==.8f && Math.abs(u.getFloat(548))<1e-5;
            assert u.getFloat(552)==1 && u.getFloat(556)==1 && u.getFloat(576)==.25f && u.getFloat(580)==.5f;
            assert part.sheen()==part.sheenRough() && part.sheen()==part.metal();
            assert u.getFloat(448)==.3f && u.getFloat(460)==.4f && u.getFloat(472)==1 && u.getFloat(476)==1;
            assert part.specular()==part.metal() && part.specularColor()==part.specular();
            assert u.getFloat(352)==.7f && u.getFloat(360)==.9f && u.getFloat(364)==.6f;
            assert u.getFloat(368)==1 && u.getFloat(372)==1 && u.getFloat(376)==1 && u.getFloat(416)==1;
            assert u.getFloat(72)==(i==3?3:1) && u.getFloat(76)==.4f;
            assert u.getFloat(336)==.8f && u.getFloat(340)==.25f && u.getFloat(344)==.3f && u.getFloat(348)==3;
            assert u.getFloat(176)==3 && u.getFloat(188)==2 && u.getFloat(192)==.5f;
            i++;
        }
    }
    private static byte[] curveModel(int rotationCount) {
        var json="""
            {"asset":{"version":"2.0"},"buffers":[{"byteLength":212}],
             "bufferViews":[{"buffer":0,"byteLength":212}],
             "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},
                {"bufferView":0,"byteOffset":36,"componentType":5126,"count":2,"type":"SCALAR"},
                {"bufferView":0,"byteOffset":44,"componentType":5126,"count":6,"type":"VEC3"},
                {"bufferView":0,"byteOffset":116,"componentType":5126,"count":%d,"type":"VEC4"}],
             "nodes":[{"mesh":0}],"meshes":[{"primitives":[{"attributes":{"POSITION":0}}]}],
             "animations":[{"name":"curve","samplers":[
                {"input":1,"output":2,"interpolation":"CUBICSPLINE"},
                {"input":1,"output":3,"interpolation":"CUBICSPLINE"}],
                "channels":[{"sampler":0,"target":{"node":0,"path":"translation"}},
                {"sampler":1,"target":{"node":0,"path":"rotation"}}]}]}
            """.formatted(rotationCount).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int n=(json.length+3)&~3;
        var out=ByteBuffer.allocate(28+n+212).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0x46546c67).putInt(2).putInt(out.capacity()).putInt(n).putInt(0x4e4f534a).put(json);
        while(out.position()<20+n) out.put((byte)32);
        out.putInt(212).putInt(0x004e4942);
        out.slice().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().put(new float[]{
            0,0,0, 1,0,0, 0,1,0, 0,2,
            0,0,0, 0,0,0, 2,0,0, -2,0,0, 2,0,0, 0,0,0,
            0,0,0,0, 0,0,0,1, 0,0,0,0, 0,0,0,0, 0,0,1,0, 0,0,0,0});
        return out.array();
    }
    private static void motionChecks() throws IOException {
        var asset=GlbAsset.prepare(new ByteArrayInputStream(curveModel(6)),GlbAsset.MaterialOptions.DEFAULT);
        var skin=asset.build().skin();
        var mixed=asset.pose(skin,"curve",0,"curve",2,.5f);
        assert Math.abs(mixed.getFloat(0))<1e-5 && Math.abs(Math.abs(mixed.getFloat(16))-1)<1e-5;
        assert mixed.getFloat(12)==1 : "混合位移不符";
        var edited=PoseKeys.Offset.ZERO.change(3,50).change(2,90);
        asset.edits.put("curve",0,30,edited);
        var pose=asset.pose(skin,"curve",1,"curve",0,0);
        assert Math.abs(pose.getFloat(12)-2.5f)<1e-5 && Math.abs(pose.getFloat(0)+1)<1e-5;
        var path=Path.of("build/inspection/edited-keys.json");
        asset.edits.save(path,asset.identity());
        asset.edits.put("curve",0,30,null);
        assert !asset.modified("curve");
        asset.edits.load(path,"other",skin.clips(),asset.bones());
        assert !asset.modified("curve");
        asset.edits.load(path,asset.identity(),skin.clips(),asset.bones());
        assert asset.edits.at(new ModelMotion.Cursor("curve",2,.25,60),0).dx()==25;
        assert asset.edits.at(new ModelMotion.Cursor("curve",2,.5,60),0).equals(edited);
        assert asset.pose(skin,"curve",0,"curve",2,0).getFloat(12)==0;
        var bend=new PoseKeys.Handles(0,100,0,100);
        assert Math.abs(bend.map(.125f)-.875f)<1e-5;
        assert bend.map(0)==0 && bend.map(1)==1;
        try { new PoseKeys.Handles(95,0,10,100); throw new AssertionError("控制点顺序错误"); }
        catch(IllegalArgumentException expected) {}
        for(var mode:PoseKeys.Ease.values()) {
            asset.edits.put("curve",0,0,mode==PoseKeys.Ease.BEZIER?PoseKeys.Offset.ZERO.bend(bend):PoseKeys.Offset.ZERO.style(mode));
            var keys=asset.edits.keys("curve",0);
            float expected=switch(mode) { case LINEAR->.25f; case IN->.0625f; case OUT->.4375f; case HOLD->0; case SMOOTH->.15625f; case BEZIER->bend.map(.25f); };
            assert PoseKeys.plot(keys,7.5,60,3)==expected*50;
            assert PoseKeys.plot(keys,30,60,3)==50;
        }
        asset.edits.save(path,asset.identity());
        var snapshot=asset.edits.snapshot(); asset.edits.put("curve",0,0,null);
        assert snapshot.keys("curve",0).get(0).equals(PoseKeys.Offset.ZERO.bend(bend));
        asset.edits.load(path,asset.identity(),skin.clips(),asset.bones());
        assert asset.edits.keys("curve",0).get(0).equals(PoseKeys.Offset.ZERO.bend(bend));
        var exported=asset.exportClip("curve","curve",0,snapshot);
        var baked=GlbAsset.read(new ByteArrayInputStream(exported)).skin();
        var values=baked.poses().duplicate().order(ByteOrder.nativeOrder());
        for(int f=0;f<=60;f++) {
            var livePose=asset.pose(skin,"curve",f/30d,"curve",0,0);
            for(int k=0;k<48;k+=4) assert Math.abs(values.getFloat(f*48+k)-livePose.getFloat(k))<1e-4 : "曲线回读不符 "+f;
        }
        var table=skin.poses().duplicate().order(ByteOrder.nativeOrder());
        assert skin.clips().get("curve").intervals()==60;
        int mid=30*48;
        assert Math.abs(table.getFloat(mid+12)-2)<1e-5;
        assert Math.abs(table.getFloat(mid))<1e-5 && Math.abs(table.getFloat(mid+16)-1)<1e-5;
        assert table.getFloat(12)==0 && table.getFloat(60*48+12)==2;
        try { GlbAsset.read(new ByteArrayInputStream(curveModel(2))); throw new AssertionError("未拦截曲线缺失切线"); }
        catch(IllegalArgumentException expected) { assert expected.getMessage().contains("动画通道"); }
        var left=new ModelMotion.Library(java.util.List.of("curve"),java.util.Map.of(),skin.clips());
        var right=new ModelMotion.Library(left.local(),java.util.Map.of(),java.util.Map.of("curve",new SkinAsset.Clip(0,120,4)));
        var libs=new ModelMotion.Library[]{left,right};
        var motion=ModelMotion.select(libs,null,-1,false,false,10);
        var frozen=ModelMotion.Clock.LIVE.toggle(11);
        assert motion.phase(0,frozen.at(30))==.5 && motion.phase(1,frozen.at(30))==.25;
        var seek=motion.seek(.75,frozen.at(30));
        assert seek.phase(0,frozen.at(40))==.75 && seek.phase(1,frozen.at(40))==.75;
        var end=motion.seek(1,frozen.at(30));
        assert end.phase(0,11)==1 && end.phase(1,11)==1;
        assert end.phase(0,11.5)==.25 && end.phase(1,11.5)==.125;
        var cursor=new ModelMotion.Cursor("curve",2,1,60);
        assert cursor.advance(1)==1 && cursor.advance(-1)==59d/60 && cursor.advance(-61)==0;
        assert skin.clips().get("curve").frame(2*end.phase(0,11),false)==60;
        var live=frozen.toggle(40);
        assert seek.phase(0,live.at(40.5))==0 && seek.phase(1,live.at(40.5))==.875;
        var follow=ModelMotion.select(libs,seek,1,false,false,live.at(40.5));
        assert follow.phase(0,live.at(41))==0 && follow.phase(1,live.at(41))==0;
        System.out.println("曲线位移、四元数归一化、错误通道、暂停定位与恢复跟拍通过");
    }
    private static void verifyBounds(GlbAsset.Model model) {
        var data=model.skin(); var v=data.vertices().duplicate().order(ByteOrder.nativeOrder());
        var p=data.poses().duplicate().order(ByteOrder.nativeOrder());
        for(int f=0;f<data.height()-1;f++) {
            float radius=model.radius(f);
            assert Float.isFinite(radius) && radius>0 && radius<10;
            for(int i=0;i<v.limit();i+=SkinAsset.STRIDE) {
                double length=0;
                for(int r=0;r<3;r++) {
                    double x=0;
                    for(int k=0;k<4;k++) {
                        double weight=v.getFloat(i+52+4*k);
                        if(weight==0) continue;
                        int a=f*data.width()*16+48*(int)v.getFloat(i+36+4*k)+16*r;
                        double pos=p.getFloat(a+12);
                        for(int c=0;c<3;c++) pos+=p.getFloat(a+4*c)*v.getFloat(i+4*c);
                        x+=weight*pos;
                    }
                    length+=x*x;
                }
                assert length<=radius*radius : "动作顶点超出绘制范围";
            }
        }
    }
    private static void transfer(Path root,String src,String dst) throws IOException {
        var a=GlbAsset.prepare(new ByteArrayInputStream(Files.readAllBytes(root.resolve("meshes/"+src+".glb"))),GlbAsset.MaterialOptions.DEFAULT);
        var b=GlbAsset.prepare(new ByteArrayInputStream(Files.readAllBytes(root.resolve("meshes/"+dst+".glb"))),GlbAsset.MaterialOptions.DEFAULT);
        var from=a.build(); var to=b.build(); var linked=b.borrow(to,a,from,java.util.Map.of());
        assert linked.matched()==7 && linked.clips().size()==2;
        assert linked.model().skin().clips().size()==4 && to.skin().clips().size()==2;
        var skin=linked.model().skin(); var poses=skin.poses().duplicate().order(ByteOrder.nativeOrder());
        var source=from.skin().poses().duplicate().order(ByteOrder.nativeOrder());
        for(var entry:linked.clips().entrySet()) {
            var clip=skin.clips().get(entry.getValue()); var orig=from.skin().clips().get(entry.getKey());
            assert clip.duration()==orig.duration() && clip.intervals()==orig.intervals();
            for(int f=0;f<=clip.intervals();f++) for(int j=0;j<skin.width()*16;j+=4) {
                // 根位移按模型尺寸调整，其他矩阵分量在同构骨架上应一致。
                if(j%16==12) continue;
                float v=poses.getFloat((clip.first()+f)*skin.width()*16+j);
                assert Math.abs(v-source.getFloat((orig.first()+f)*skin.width()*16+j))<1e-5;
            }
        }
        verifyBounds(linked.model());
        var names=new java.util.ArrayList<>(from.skin().clips().keySet());
        var first=from.skin().clips().get(names.get(0)); var second=from.skin().clips().get(names.get(1));
        var result=GlbAsset.read(new ByteArrayInputStream(a.exportClip(names.get(0),names.get(1),.4f,a.edits.snapshot())));
        assert result.skin().clips().size()==1 && result.geometry().equals(from.geometry());
        var actual=result.skin().poses().duplicate().order(ByteOrder.nativeOrder());
        for(int f=0;f<=first.intervals();f++) {
            double phase=(double)f/first.intervals();
            var expected=a.pose(from.skin(),names.get(0),phase*first.duration(),names.get(1),phase*second.duration(),.4f);
            for(int i=0;i<expected.limit();i+=4) assert Math.abs(actual.getFloat(f*expected.limit()+i)-expected.getFloat(i))<1e-4 : "混合导出不符";
        }
        int bone=a.bones().getFirst();
        a.edits.put(names.get(1),bone,0,PoseKeys.Offset.ZERO.bend(new PoseKeys.Handles(15,75,55,95)));
        a.edits.put(names.get(1),bone,second.intervals(),PoseKeys.Offset.ZERO.change(3,22));
        var layer=new PoseKeys.Layer(names.get(1),java.util.Set.of(bone),60);
        a.edits.setLayer(names.get(0),0,layer);
        assert a.modified(names.get(0));
        var layerFile=Path.of("build/inspection/layers.json");
        a.edits.save(layerFile,a.identity());
        assert a.edits.history(false) && !a.modified(names.get(0));
        a.edits.load(layerFile,a.identity(),from.skin().clips(),a.bones());
        assert layer.equals(a.edits.layer(names.get(0),0));
        var multi=GlbAsset.read(new ByteArrayInputStream(a.exportAll(a.edits.snapshot()))).skin();
        assert names.equals(new java.util.ArrayList<>(multi.clips().keySet()));
        var buffer=multi.poses().duplicate().order(ByteOrder.nativeOrder());
        for(String name:names) {
            var clip=multi.clips().get(name);
            assert clip.equals(from.skin().clips().get(name));
            for(int f=0;f<=clip.intervals();f++) {
                var pose=a.pose(from.skin(),name,clip.duration()*((double)f/clip.intervals()),name,0,0);
                for(int i=0;i<pose.limit();i+=4) assert Math.abs(buffer.getFloat((clip.first()+f)*pose.limit()+i)-pose.getFloat(i))<1e-4 : "多动作回读不符";
            }
        }
        try { b.borrow(to,a,from,java.util.Map.of("missing","body")); throw new AssertionError("无效骨名未拦截"); }
        catch(IllegalArgumentException expected) {}
    }
    private static void shelves(Path root) throws IOException {
        var dir=Files.createTempDirectory(Path.of("build/inspection"),"shelf");
        var src=root.resolve("meshes/unity.glb");
        Files.copy(src,dir.resolve("0001_Wing.glb"));
        var json="""
            {"engine":"unity","total":5,"items":[
             {"ok":true,"file":"0001_Wing.glb","bytes":%d,"summary":"两段"},
             {"ok":false,"error":"导出失败"},
             {"ok":true,"file":"../0001_Wing.glb","bytes":%d},
             {"ok":true,"file":"0001_Wing.glb","bytes":99}]}
            """.formatted(Files.size(src),Files.size(src));
        var manifest=dir.resolve("manifest.json"); Files.writeString(manifest,json);
        var batch=BatchShelf.read(dir); assert batch.side()==1 && batch.available()==1 && batch.pending()==1;
        var unity=new BatchShelf(); unity.install(batch);
        assert unity.selected().name().equals("Wing") && unity.step(1).equals("两段");
        assert unity.toggle().equals("导出失败") && !unity.selected().usable();
        Files.writeString(manifest,json.replace("unity","unreal"));
        var ue=new BatchShelf(); ue.install(BatchShelf.read(manifest));
        assert ue.match(unity).startsWith("已配对") && unity.selected().usable();
        Files.writeString(manifest,json.replace("../0001","0001")); unity.install(BatchShelf.read(dir));
        assert ue.match(unity).contains("重名");
        unity.clear(); assert unity.selected()==null;
        var library=new ModelLibrary(dir.resolve("library"));
        var report=library.store(1,null,batch.entries());
        assert report.saved()==1 && report.skipped()==3;
        assert library.store(1,null,batch.entries()).duplicate()==1;
        var model=GlbAsset.prepare(Files.newInputStream(src),GlbAsset.MaterialOptions.DEFAULT);
        assert library.store(0,new ModelLibrary.Source("../样本.glb",model),java.util.List.of()).saved()==1;
        Files.delete(dir.resolve("0001_Wing.glb"));
        var reopened=new ModelLibrary(dir.resolve("library"));
        var saved=reopened.read(1).entries().getFirst();
        assert saved.name().equals("Wing") && Files.mismatch(saved.path(),src)==-1;
        assert reopened.read(0).entries().getFirst().path().getParent().equals(dir.resolve("library/unreal"));
        var tag=new ModelLibrary.Tag(1,true);
        library.tag(1,saved,tag);
        assert reopened.tags(1).get(saved).equals(tag);
        assert reopened.tags(0).get(reopened.read(0).entries().getFirst()).equals(ModelLibrary.Tag.NONE);
        int[] pixels=ModelThumbnail.render(model.build());
        assert java.util.Arrays.stream(pixels).filter(p->p!=0).count()>20;
        System.out.println("永久素材副本、缩略图、分类收藏隔离、去重和源文件移除后重新打开通过");
        System.out.println("双引擎清单、异常筛选、路径限制和同名配对通过");
    }
    private static void multiTrack() {
        var k=new PoseKeys(); var c=new ModelMotion.Cursor("walk",1,.5,30);
        var nodes=java.util.List.of(1,4,8);
        assert k.group(c,nodes,PoseKeys.Group.CHANGE,1,10).startsWith("已修改 3");
        for(int node:nodes) assert k.keys("walk",node).get(15).y()==10;
        assert k.history(false) && !k.active("walk");
        assert k.history(true) && k.active("walk");
        k.put("walk",8,16,PoseKeys.Offset.ZERO);
        assert k.group(c,nodes,PoseKeys.Group.MOVE,0,1).contains("未移动");
        for(int node:nodes) assert k.keys("walk",node).containsKey(15);
        assert k.history(false);
        assert k.group(c,nodes,PoseKeys.Group.MOVE,0,1).startsWith("已修改 3");
        for(int node:nodes) assert k.keys("walk",node).containsKey(16) && !k.keys("walk",node).containsKey(15);
        assert k.history(false);
        Object drag=new Object();
        for(int i=0;i<80;i++) k.put("walk",1,15,PoseKeys.Offset.ZERO.change(0,i),drag);
        assert !k.history(true) && k.history(false) && k.keys("walk",1).get(15).y()==10;
        assert k.history(true) && k.keys("walk",1).get(15).x()==79;
        assert k.group(c,nodes,PoseKeys.Group.DELETE,0,0).startsWith("已修改 3") && !k.active("walk");
        assert k.history(false) && k.active("walk");
        var bend=PoseKeys.Offset.ZERO.bend(new PoseKeys.Handles(10,90,70,90));
        k.put("walk",8,23,bend);
        assert k.copy(c,nodes,true).contains("4 键");
        assert k.paste(new ModelMotion.Cursor("run",1,1,30),nodes).contains("未粘贴") && !k.active("run");
        assert k.paste(new ModelMotion.Cursor("run",1,0,30),nodes).contains("4 键");
        assert k.keys("run",8).get(8).equals(bend);
        assert k.history(false) && !k.active("run") && k.history(true);
        System.out.println("多轨按组移动、复制粘贴、冲突回滚、拖动合并与撤销重做通过");
    }
    private static void lookChecks() throws IOException {
        var demo=LookRecipe.read(new ByteArrayInputStream(LookRecipe.demo()));
        var buf=ByteBuffer.allocate(LookRecipe.BYTES).order(ByteOrder.nativeOrder());
        var transform=new org.joml.Matrix4f().translation(1,2,3);
        demo.pack(buf,0,transform);
        assert buf.remaining()==560 && buf.getFloat(8)==.87f && buf.getFloat(12)==3;
        var glassRecipe=LookRecipe.read(new ByteArrayInputStream(LookRecipe.glassDemo()));
        var pane=new GlbAsset.MaterialKey(0,"Pane",true,false,0,1.5f);
        var edge=new GlbAsset.MaterialKey(1,"Edge",true,false,0,1.5f);
        var clear=glassRecipe.resolve(0,pane);
        assert clear.transmits() && clear.rough()==.1f && clear.glow()==0;
        assert glassRecipe.resolve(1,pane).rough()==.48f;
        assert !glassRecipe.resolve(0,edge).transmits() && glassRecipe.resolve(1,edge).glowNode()==3;
        assert LookRecipe.OFF.resolve(0,new GlbAsset.MaterialKey(2,"Native",true,false,.7f,1.33f)).glass().ior()==1.33f;
        glassRecipe.pack(buf,0,transform,new float[16],null,clear,true);
        assert buf.getFloat(528)==.95f && buf.getFloat(532)==1.52f && buf.getFloat(544)==.28f;
        glassRecipe.pack(buf,0,transform,new float[16],null,clear,false);
        assert buf.getFloat(528)==0;
        String glassText=new String(LookRecipe.glassDemo(),java.nio.charset.StandardCharsets.UTF_8);
        var named=LookRecipe.read(new ByteArrayInputStream(glassText.replace("\"material\":0","\"material\":\"Pane\"").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assert named.resolve(0,pane).equals(clear) && !named.resolve(0,edge).transmits();
        for(String bad:new String[]{glassText.replace("\"version\": 4","\"version\": 3"),glassText.replace("1.52","0.5"),
            glassText.replace("\"material\":0","\"material\":0.5"),glassText.replace("0.95","1.2"),glassText.replace("0.32","-1")}) {
            try { LookRecipe.read(new ByteArrayInputStream(bad.getBytes(java.nio.charset.StandardCharsets.UTF_8))); throw new AssertionError("非法玻璃层未拒绝"); }
            catch(IllegalArgumentException expected) {}
        }
        demo.pack(buf,0,transform);
        assert Math.abs(buf.getFloat(32)+1.1)<1e-5 && buf.getFloat(44)==5;
        assert buf.getFloat(96)==7 && buf.getFloat(108)==1 && buf.getFloat(144)==0;
        demo.pack(buf,1,transform); assert buf.getFloat(8)==0;
        LookRecipe.OFF.pack(buf,0,transform);
        assert buf.getFloat(0)==-1 && buf.getFloat(8)==-1 && buf.getFloat(12)==0 && buf.getFloat(28)==1;
        assert buf.getFloat(32)==0 && buf.getFloat(96)==0;
        String valid=new String(LookRecipe.demo(),java.nio.charset.StandardCharsets.UTF_8);
        for(String bad:new String[]{valid.replace("0.87","1.01"),valid.replace("0.87","\"0.8\""),valid.replace("0.87","1e999"),
                valid.replace("\"version\": 1","\"version\": 1, \"version\": 2"),valid.replace("\"shadow\": true","\"shadow\": 1"),
                valid.replace("\"radius\"","\"range\""),valid.replace("[0.17, 0.64, 1]","[0,1]"),valid+"{}",valid+" ".repeat(16384)}) {
            try { LookRecipe.read(new ByteArrayInputStream(bad.getBytes(java.nio.charset.StandardCharsets.UTF_8))); throw new AssertionError("错误配方未拒绝"); }
            catch(IOException | IllegalArgumentException expected) {}
        }
        var graph=LookRecipe.read(new ByteArrayInputStream(LookRecipe.demo(true)));
        var values=new float[MaterialNodes.LIMIT];
        graph.nodes().evaluate(0,values);
        graph.pack(buf,0,transform,values);
        assert buf.getFloat(104)==0 && buf.getFloat(292)==0;
        assert Math.abs(buf.getFloat(308)-.58)<1e-5;
        graph.nodes().evaluate(.5f,values);
        graph.pack(buf,0,transform,values);
        assert buf.getFloat(104)==16 && buf.getFloat(112)==16;
        assert buf.getFloat(160)>0 && buf.getFloat(168)<0 && buf.getFloat(172)>buf.getFloat(224);
        assert buf.getFloat(244)==3 && buf.getFloat(248)==13 && buf.getFloat(252)==13;
        assert Math.abs(buf.getFloat(308)-.19)<1e-5 && buf.getFloat(320)==3;
        assert buf.getFloat(272+12*16)==7 && buf.getFloat(276+12*16)==43;
        graph.pack(buf,1,transform,values);
        assert buf.getFloat(256)==1;
        LookRecipe.OFF.pack(buf,1,transform);
        for(int i=160;i<256;i+=4) assert buf.getFloat(i)==0;
        for(int i=272;i<LookRecipe.BYTES;i+=4) assert buf.getFloat(i)==0;
        String example=new String(LookRecipe.demo(true),java.nio.charset.StandardCharsets.UTF_8);
        for(String bad:new String[]{example.replace("\"version\": 2","\"version\": 1"),example.replace("\"phase\"","\"script\""),
                example.replace("\"id\": \"charge\"","\"id\": \"progress\""),example.replace("[\"progress\"]","[\"charge\"]"),
                example.replace("[\"progress\"]","[1,2]"),example.replace("\"powerNode\": \"charge\"","\"powerNode\": \"flare\""),
                example.replace("[0.88, -1.6, -2]","[0,0,0]"),example.replace("\"outerDegrees\": 29","\"outerDegrees\": 12"),
                example.replace("\"glowNode\": \"flare\"","\"glowNode\": \"lost\"")}) {
            try { LookRecipe.read(new ByteArrayInputStream(bad.getBytes(java.nio.charset.StandardCharsets.UTF_8))); throw new AssertionError("错误节点未拒绝"); }
            catch(IllegalArgumentException expected) {}
        }
        var stage2=LookRecipe.read(new ByteArrayInputStream(LookRecipe.stage2()));
        assert stage2.nodes().size()==11 && stage2.hasBoneLamps();
        stage2.nodes().evaluate(.25f,37.5f,values);
        assert Math.abs(values[0]-37.5f)<1e-5 && values[3]>=0 && values[3]<1;
        var stage2Text=new String(LookRecipe.stage2(),java.nio.charset.StandardCharsets.UTF_8);
        try { LookRecipe.read(new ByteArrayInputStream(stage2Text.replace("\"version\": 3","\"version\": 2").getBytes(java.nio.charset.StandardCharsets.UTF_8))); throw new AssertionError("第二阶段节点未拒绝降级版本"); }
        catch(IllegalArgumentException expected) {}
        System.out.println("两版配方、第二阶段节点、动作灯挂点、聚光方向、材质输出、清空及错误连线检查通过");
    }
    // 只扩展内置测试样本，外部人物文件不参与构建。
    private static void checkLargeRig(Path root) throws IOException {
        var raw=ByteBuffer.wrap(Files.readAllBytes(root.resolve("meshes/unity.glb"))).order(ByteOrder.LITTLE_ENDIAN);
        var utf=java.nio.charset.StandardCharsets.UTF_8;
        var doc=com.google.gson.JsonParser.parseString(new String(raw.array(),20,raw.getInt(12),utf)).getAsJsonObject();
        raw.position(28+raw.getInt(12));
        var nodes=doc.getAsJsonArray("nodes");
        var skin=doc.getAsJsonArray("skins").get(0).getAsJsonObject();
        var joints=skin.getAsJsonArray("joints");
        skin.remove("inverseBindMatrices");
        var children=nodes.get(0).getAsJsonObject().getAsJsonArray("children");
        while(joints.size()<1000) {
            children.add(nodes.size()); joints.add(nodes.size()); nodes.add(new com.google.gson.JsonObject());
        }
        var mesh=doc.getAsJsonArray("meshes").get(0).getAsJsonObject();
        var weights=new com.google.gson.JsonArray(); mesh.add("weights",weights);
        for(int i=0;i<133;i++) weights.add(0);
        for(var e:mesh.getAsJsonArray("primitives")) {
            var part=e.getAsJsonObject(); var targets=new com.google.gson.JsonArray(); part.add("targets",targets);
            var target=new com.google.gson.JsonObject(); target.add("POSITION",part.getAsJsonObject("attributes").get("POSITION"));
            for(int i=0;i<weights.size();i++) targets.add(target);
        }
        doc.getAsJsonArray("materials").get(0).getAsJsonObject().addProperty("alphaMode","BLEND");
        var json=doc.toString().getBytes(utf); int n=5*GlbInput.MIB;
        var glb=ByteBuffer.allocate(28+n+raw.remaining()).order(ByteOrder.LITTLE_ENDIAN);
        glb.putInt(0x46546c67).putInt(2).putInt(glb.capacity()).putInt(n).putInt(0x4e4f534a).put(json);
        java.util.Arrays.fill(glb.array(),glb.position(),20+n,(byte)32);
        glb.position(20+n).putInt(raw.remaining()).putInt(0x004e4942).put(raw);
        var asset=GlbAsset.prepare(new ByteArrayInputStream(glb.array()),GlbAsset.MaterialOptions.DEFAULT);
        var model=asset.build();
        assert model.skin().width()==3000 && model.geometry().near()==906;
        assert model.parts().getFirst().parameters().duplicate().order(ByteOrder.nativeOrder()).getFloat(40)==.5f;
        assert java.util.Arrays.equals(asset.original().readAllBytes(),glb.array());
        System.out.println("千关节、133 个零权重变形目标、透明裁切、5 MiB 描述区和原文件保留检查通过");
    }
    public static void main(String[] args) throws IOException {
        lookChecks();
        multiTrack();
        var root=Path.of("src/main/resources/assets/prismweave");
        var config=Files.readString(root.resolve("niagara/manta.json"));
        var emitter=EmitterSettings.read(new StringReader(config));
        assert emitter.mesh().skinned() && emitter.capacity()==16 && emitter.events().queueSize()==2;
        try { EmitterSettings.read(new StringReader(config.replace("Velocity\"","Invalid\""))); throw new AssertionError(); } catch(IOException expected) {}
        var out=ByteBuffer.allocate(EmitterSettings.GPU_BYTES).order(ByteOrder.nativeOrder());
        emitter.writeGpu(out,0,0,0,1,false,0,0,0,new int[ParticlePhysics.GRID_WORDS]);
        Files.createDirectories(Path.of("build/inspection"));
        dump("school",out.flip());
        var text=Files.readString(root.resolve("meshes/manta.skin.json"));
        var skin=SkinAsset.read(new StringReader(text));
        assert skin.width()==21 && skin.height()==163;
        var swim=skin.clips().get("swim");
        assert swim.frame(1.6f,true)==0 && swim.frame(3,false)==64;
        assert swim.frame(-.8f,true)==32 && skin.clips().get("glide").first()==65;
        var v=skin.vertices().duplicate().order(ByteOrder.nativeOrder());
        for(int i=0;i<v.limit();i+=SkinAsset.STRIDE) {
            float sum=0; for(int j=0;j<4;j++) sum+=v.getFloat(i+52+4*j);
            assert Math.abs(sum-1)<1e-6;
        }
        var poses=skin.poses().duplicate().order(ByteOrder.nativeOrder());
        assert poses.getFloat(0)==1 && Math.abs(poses.getFloat((16*21*4+7)*4)+.06)<1e-5;
        for(int i=0;i<21*4;i++) assert Math.abs(poses.getFloat(i*4)-poses.getFloat((64*21*4+i)*4))<1e-5;
        for(var bad:new String[]{text.replace("\"parent\":\"body\"","\"parent\":\"bad\""),text.replace("\"fps\":40","\"fps\":0")}) {
            try { SkinAsset.read(new StringReader(bad)); throw new AssertionError(); } catch(IllegalArgumentException expected) {}
        }
        for (String engine : new String[]{"unreal","unity"}) {
            byte[] bytes=Files.readAllBytes(root.resolve("meshes/"+engine+".glb"));
            var model=GlbAsset.read(new ByteArrayInputStream(bytes));
            boolean unity=engine.equals("unity");
            var data=model.skin();
            assert data.width()==21 && data.vertices().remaining()==302*3*SkinAsset.STRIDE;
            assert model.parts().size()==2 && model.parts().get(1).first()==786;
            var surface=model.parts().getFirst().parameters().duplicate().order(ByteOrder.nativeOrder());
            assert surface.getFloat(32)==(unity?.08f:.86f) && surface.getFloat(36)==(unity?.72f:.21f);
            assert surface.getFloat(544)==0 && surface.getFloat(548)==1 && surface.getFloat(556)==0;
            assert data.clips().keySet().iterator().next().equals(unity?"glide":"swim");
            var motion=data.clips().get("swim");
            var table=data.poses().duplicate().order(ByteOrder.nativeOrder());
            int start=motion.first()*data.width()*16;
            int end=start+motion.intervals()*data.width()*16;
            assert Math.abs(table.getFloat(start+28)-table.getFloat(start+28+(end-start)/4))>.04;
            for (int j=0;j<data.width()*16;j+=4) assert Math.abs(table.getFloat(start+j)-table.getFloat(end+j))<1e-5;
            // 翼尖从 x=±0.5 开始旋转，首帧并非绑定姿态。两种动作的倾角分别为 4.2° 和 21°。
            double angle=Math.toRadians(unity?4.2:21);
            // 上下表面各有 0.003 的厚度，旋转后也会投影到宽度方向。
            double halfWidth=.5+.5*Math.cos(angle)+.003*Math.sin(angle);
            assert Math.abs(model.previewScale()*halfWidth-1)<1e-5 : model.previewScale();
            var geometry=data.vertices().duplicate().order(ByteOrder.nativeOrder());
            for(int i=0;i<geometry.limit();i+=SkinAsset.STRIDE) {
                float sum=0; for(int j=0;j<4;j++) sum+=geometry.getFloat(i+52+4*j);
                assert Math.abs(sum-1)<1e-6;
            }
            try { GlbAsset.read(new ByteArrayInputStream(bytes,0,bytes.length-1)); throw new AssertionError("截断模型未被拒绝"); }
            catch(IllegalArgumentException expected) { }
        }
        // 扩展原样例的 BIN 尾部，按需生成填充，不在仓库里存大文件或分配第二份快照。
        int limit=512*1024*1024;
        GlbInput.checkSize(limit);
        try { GlbInput.checkSize(limit+1L); throw new AssertionError("未拒绝超过 512 MiB 的文件"); }
        catch(java.io.IOException expected) { assert expected.getMessage().contains("512 MiB"); }
        byte[] sample=Files.readAllBytes(root.resolve("meshes/unreal.glb"));
        var header=java.nio.ByteBuffer.wrap(sample).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int json=header.getInt(12);
        int length=Runtime.getRuntime().maxMemory()>=900L*1024*1024?limit:36*1024*1024;
        header.putInt(8,length).putInt(20+json,length-28-json);
        var padding=new java.io.InputStream() {
            int left=length-sample.length;
            @Override public int read() { return left-->0?0:-1; }
            @Override public int read(byte[] b,int off,int n) {
                if(left<=0) return -1;
                int count=Math.min(left,n); java.util.Arrays.fill(b,off,off+count,(byte)0);
                left-=count; return count;
            }
        };
        try(var input=new java.io.SequenceInputStream(new ByteArrayInputStream(sample),padding)) {
            int[] last={-1};
            GlbInput.Progress report=(percent,stage)->{ assert percent>=last[0] && percent<=100; last[0]=percent; };
            var large=GlbAsset.prepare(input,GlbAsset.MaterialOptions.DEFAULT,length,report);
            assert large.build(report).geometry().near()>0 && last[0]>=86;
            assert large.original().available()==length;
        }
        System.out.println("GLB 实读与解析 "+length/1024/1024+" MiB、阶段进度、512 MiB 边界和超限拒绝通过");
        transfer(root,"unreal","unity"); transfer(root,"unity","unreal");
        materialFixture(root);
        checkLargeRig(root);
        motionChecks();
        shelves(root);
        System.out.println("双槽 GLB 材质分段、法线与遮蔽、双向动作重定向和逐帧绘制范围检查通过");
        dump("manta",v); dump("poses",poses);
        System.out.println("骨骼层级、动作循环与终点、归一化权重、网格粒子配置和无效输入检查通过");
    }
}
