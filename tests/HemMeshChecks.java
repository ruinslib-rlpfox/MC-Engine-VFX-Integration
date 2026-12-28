package dev.rlpfox.prismweave;

import java.nio.*;
import java.nio.file.*;
import java.util.*;
import static dev.rlpfox.prismweave.FabricContactsChecks.*;

public final class HemMeshChecks {
    static byte[] bytes(ByteBuffer data) {
        byte[] out=new byte[data.remaining()]; data.duplicate().get(out); return out;
    }
    static void patch() {
        var buf=ByteBuffer.allocate(6*68).order(ByteOrder.nativeOrder());
        for(int i:new int[]{0,1,2,2,1,3}) {
            int at=buf.position();
            buf.putFloat(.1f*(i%2)).putFloat(-.1f*(i/2)).putFloat(0);
            buf.putFloat(at+36,i/2).putFloat(at+52,1).position(at+68);
        }
        var net=HemMesh.extract(buf,6,68,new float[]{0,1});
        require(net.vertices==4 && net.edges==5 && net.bends()==1 && net.triangles()==2,"四边片拓扑");
        require(buf.getFloat(2*68+36)==buf.getFloat(3*68+36),"接缝未合并");
        var pose=ByteBuffer.allocate(96).order(ByteOrder.nativeOrder());
        for(int i:new int[]{0,20,40,48,68,88}) pose.putFloat(i,1);
        var a=net.new State(6); var b=net.new State(6,false);
        require(a.self!=null && b.self==null,"轻量模式不应分配自碰撞缓存");
        for(int i=0;i<=240;i++) {
            var data=a.solve(pose,i/120.,1,0,.3,null);
            var calm=b.solve(pose,i/120.,1,0,0,null);
            require(data.getFloat(8)==0 && data.getFloat(40)==0 && calm.getFloat(72)==0,"固定点或两槽串扰");
            if(i==240) {
                require(data.getFloat(72)>.004 && data.getFloat(104)>.004,"风压未推动网格");
                require(Arrays.equals(bytes(data),bytes(a.solve(pose,2,1,0,1,null))),"暂停时网格漂移");
            }
        }
        require(a.solve(pose,0,1,0,1,null).getFloat(72)==0,"回退未清空变形");
        System.out.println("四顶点衣片：固定腰线、变形、接缝、双槽隔离、暂停与回退通过");
    }
    static void dump(Path dir,GlbAsset.Model model,ByteBuffer pose,ByteBuffer offsets) throws Exception {
        Files.createDirectories(dir);
        Files.write(dir.resolve("vertices.bin"),bytes(model.skin().vertices()));
        Files.write(dir.resolve("pose.bin"),bytes(pose)); Files.write(dir.resolve("offsets.bin"),bytes(offsets));
        StringBuilder parts=new StringBuilder();
        for(var part:model.parts()) {
            var img=part.base();
            parts.append(part.first()+" "+part.count()+" "+(img==null?0:img.width())+" "+(img==null?0:img.height())+" "+part.key().name()+"\n");
            if(img!=null) Files.write(dir.resolve(part.first()+".rgba"),bytes(img.pixels()));
        }
        Files.writeString(dir.resolve("parts.txt"),parts);
    }
    public static void main(String[] args) throws Exception {
        patch(); if(args.length==0) return;
        GlbAsset asset;
        try(var f=Files.newInputStream(Path.of(args[0]))) { asset=GlbAsset.prepare(f,GlbAsset.MaterialOptions.DEFAULT); }
        var model=asset.build(); var skin=model.skin(); String clip=skin.clips().keySet().iterator().next();
        var field=GlbAsset.class.getDeclaredField("hemMesh"); field.setAccessible(true);
        var net=(HemMesh)field.get(asset);
        require(net!=null && net.vertices>1000 && net.rows==asset.clothRows(),"未读取真实布料");
        System.out.printf("外部测试模型：%d 个物理顶点，%d 个三角形，%d 条边，%d 条抗弯连接，%d 行上传区%n",net.vertices,net.triangles(),net.edges,net.bends(),net.rows);
        var original=bytes(asset.pose(skin,clip,0,clip,0,0));
        for(int fps:new int[]{25,60,144,240}) {
            var d=new GlbAsset.Dynamics(asset); var g=d.contacts;
            require(d.parts.length==26 && d.parts[10].length==15,"后摆截断");
            int nodes=0; for(int i=2;i<d.parts.length;i++) nodes+=d.parts[i].length;
            long start=System.nanoTime(); double peak=0; int hits=0;
            for(int f=0;f<=fps*2;f++) {
                d.now=(double)f/fps; d.air.speed=f<fps?5.6:0; d.air.bodyYaw=1.4*Math.sin(4*d.now); d.air.exposure=1;
                var pose=asset.pose(skin,clip,0,clip,0,0,d.now,d);
                for(var chain:g.chains) verify(chain);
                for(int k=0;k<d.parts.length;k++) {
                    int[] part=d.parts[k]; var p=asset.posedBone(part[part.length-1]);
                    var pos=g.chains[k].position; int t=pos.length-3;
                    require(p.distance((float)pos[t],(float)pos[t+1],(float)pos[t+2])<.0001,"关节末端回写误差");
                }
                hits+=g.sweptPairs+g.sweptWalls+d.tail.bodyHits;
                var data=d.offsets;
                require(data.remaining()==net.rows*skin.width()*16,"上传区错位");
                for(int j=0;j<net.vertices*32;j+=32) {
                    double sum=0;
                    for(int i=0;i<3;i++) {
                        double x=data.getFloat(j+4*i); sum+=x*x;
                        require(Float.isFinite(data.getFloat(j+16+4*i)),"非法法线");
                    }
                    peak=Math.max(peak,Math.sqrt(sum)/d.unit);
                }
                if(f==fps && fps==60 && args.length>1) dump(Path.of(args[1]),model,pose,data);
            }
            require(peak>.001 && peak<=.04501,"偏移越界或缺失 "+peak);
            System.out.printf("%d 帧每秒，%d 个衣摆节点，峰值 %.5f，扫掠命中 %d，含断言每帧 %.2f 毫秒%n",fps,nodes,peak,hits,(System.nanoTime()-start)/1e6/(fps*2+1));
            d.detail=false; asset.pose(skin,clip,0,clip,0,0,d.now,d); require(d.offsets==null,"远景未停用细网格");
        }
        require(Arrays.equals(original,bytes(asset.pose(skin,clip,0,clip,0,0))),"改写了原始姿势");
        if(args.length>2) {
            var d=new GlbAsset.Dynamics(asset);
            try(var out=Files.newOutputStream(Path.of(args[2]))) {
                for(int i=0;i<600;i++) {
                    d.now=i/60.; d.air.speed=5.6*Math.pow(Math.sin(Math.PI*d.now/5),2);
                    d.air.bodyYaw=.85*Math.sin(4*d.now); d.air.exposure=1;
                    var pose=asset.pose(skin,clip,0,clip,0,0,d.now,d);
                    if(i%3==0) {
                        out.write(bytes(pose)); out.write(bytes(d.offsets));
                        var q=EclipseDomain.cue(d.now);
                        var points=ByteBuffer.allocate(EclipseDomain.CAPACITY+64).order(ByteOrder.LITTLE_ENDIAN);
                        points.putFloat(EclipseDomain.radius(q)).putFloat(EclipseDomain.wave(q)).putFloat(q.flash()).putFloat(q.cover())
                              .putFloat(q.light()*q.open()).putFloat(q.charge()).putFloat(q.spread()).putInt(0);
                        EclipseDomain.append(points,new TrailFlow.V(0,.89,-.39),new TrailFlow.V(-2.2,2.9,-4.05),d.now,
                            new TrailFlow.Motion(1,0,.66f,null),false,q);
                        points.putInt(28,points.position()-32); out.write(bytes(points.flip()));
                    }
                }
            }
        }
    }
}
