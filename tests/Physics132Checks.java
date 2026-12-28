package dev.rlpfox.prismweave;

import java.nio.*;
import java.nio.file.*;
import java.util.*;
import static dev.rlpfox.prismweave.FabricContactsChecks.require;

public final class Physics132Checks {
    static void crossTwice() {
        // 三角面 z=t*x，运动点的有向高度为 -.5(t-.25)(t-.75)，起末同号。
        for(int i=0;i<2;i++) {
            float x=i==0?.15f:-.25f;
            float[] a={0,0,0, 1,0,0, 0,1,0, x,.2f,-.09375f};
            float[] b=a.clone(); b[5]=1; b[9]=x+.5f; b[11]=x+.5f-.09375f;
            var s=Layers131Checks.sheet(a,new float[]{0,0,0,1},0,1,2);
            s.solve(a,b,1);
            require(s.crossings==1,"同号两次穿越漏检");
            // 接触点随运动面一起到达终点，其高度为命中时的重心权重 x+t/2。
            double t=i==0?.25:.75;
            double signed=b[11]-t*b[9]-(1-t)*(x+t*.5);
            require(i==0?signed<-.004:signed>.004,"面外根遮住有效接触 "+signed);
        }
    }
    static void crush() {
        int n=4500;
        float[] a=new float[9+3*n],m=new float[n+3]; a[0]=-2; a[1]=-2; a[3]=2; a[4]=-2; a[7]=2;
        for(int i=0;i<n;i++) {
            a[9+i*3]=(i%75-37)*.018f; a[10+i*3]=(i/75-30)*.015f; a[11+i*3]=.04f; m[i+3]=1;
        }
        var s=Layers131Checks.sheet(a,m,0,1,2); float[] b=a.clone();
        for(int i=0;i<n;i++) b[11+3*i]=-.08f;
        s.solve(a,b,1);
        require(!s.limited && s.crossings==n,"挤压丢失接触");
        for(int i=0;i<n;i++) require(b[11+3*i]>.00449f,"未撑开");
        System.out.println("同一步两次穿越、面外假根、4500 个点同时压入通过");
    }
    static float drape(HemMesh.Fabric f) {
        var data=ByteBuffer.allocate(6*68).order(ByteOrder.nativeOrder());
        for(int i:new int[]{0,1,2,2,1,3}) {
            int j=data.position(); data.putFloat(.1f*(i%2)).putFloat(-.1f*(i/2));
            data.putFloat(j+36,i/2).putFloat(j+52,1).position(j+68);
        }
        var cloth=new HemMesh.Fabric[6]; Arrays.fill(cloth,f);
        var net=HemMesh.extract(data,6,68,new float[]{0,1},cloth,0);
        var s=net.new State(6); var pose=ByteBuffer.allocate(96).order(ByteOrder.nativeOrder());
        for(int i:new int[]{0,20,40,48,68,88}) pose.putFloat(i,1);
        float z=0;
        for(int i=0;i<=120;i++) z=s.solve(pose,i/120.,1,0,.25,null).getFloat(72);
        return z;
    }
    static void coat(Path path) throws Exception {
        GlbAsset asset;
        try(var f=Files.newInputStream(path)) { asset=GlbAsset.prepare(f,GlbAsset.MaterialOptions.DEFAULT); }
        var model=asset.build(); var skin=model.skin(); var clip=skin.clips().keySet().iterator().next();
        var buf=skin.vertices().duplicate().order(ByteOrder.nativeOrder()); int n=0;
        for(var part:model.parts()) for(int i=part.first();i<part.first()+part.count();i++) {
            if(buf.getFloat(i*68+48)%1==0) continue;
            require(part.key().name().contains("Fur_Tail"),"饰品被当作毛发"); n++;
        }
        require(n>10000,"毛发编码过少 "+n);
        var field=GlbAsset.class.getDeclaredField("hemMesh"); field.setAccessible(true);
        var net=(HemMesh)field.get(asset);
        require(net!=null && net.bends()>1000,"外部测试模型未建立真实折角");
        var d=new GlbAsset.Dynamics(asset); double peak=0,split=0,drapePeak=0;
        float soaked=0; int wetId=-1,dryId=-1,contacts=0,capped=0;
        for(int i=0;i<=150;i++) {
            d.now=i/60.; d.strike=d.now-.8; d.air.exposure=.15;
            // 覆盖干燥—浸湿—重新干燥阶段，检查束间接触和湿态阻尼不会积出 NaN。
            d.air.wetness=i<45?0:i<105?.85:Math.max(0,.85-(i-105)*.018);
            asset.pose(skin,clip,0,clip,0,0,Double.NaN,d);
            require(d.fur!=null && d.cloth!=null && d.cloth.self!=null,"毛束或多层衣摆缺失");
            contacts+=d.fur.clothHits; if(d.fur.limited) capped++;
            if(i==0) {
                float[] y=new float[TailCoat.TEXELS]; int[] k={0};
                d.fur.sampleWater((x,h,z)->{ y[k[0]++]=h; return false; });
                wetId=dryId=0;
                for(int j=1;j<k[0];j++) { if(y[j]<y[wetId]) wetId=j; if(y[j]>y[dryId]) dryId=j; }
                float surface=.5f*(y[wetId]+y[dryId]);
                d.fur.sampleWater((x,h,z)->h<surface);
            }
            if(i==20) {
                soaked=d.fur.moisture(wetId);
                require(soaked>.8 && d.fur.moisture(dryId)==0,"局部浸水污染了干毛束");
                d.fur.sampleWater((x,h,z)->false);
            }
            if(i==44) require(d.fur.moisture(wetId)<soaked && d.fur.moisture(wetId)>.5,"离水后未缓慢恢复");
            var data=d.offsets; int start=data.capacity()-16*TailCoat.TEXELS;
            for(int k=0;k<net.vertices*32;k+=32) {
                double len=0;
                for(int j=k;j<k+12;j+=4) {
                    float shift=data.getFloat(j); len+=shift*shift;
                    require(Float.isFinite(data.getFloat(j+16)),"外部测试模型衣摆法线失稳");
                }
                drapePeak=Math.max(drapePeak,Math.sqrt(len)/d.unit);
            }
            double min=100,max=-100;
            for(int k=start;k<data.capacity();k+=16) {
                float x=data.getFloat(k),y=data.getFloat(k+4),z=data.getFloat(k+8);
                double r=Math.sqrt(x*x+y*y+z*z)/d.unit;
                require(r<.135,"毛束失稳 "+r); peak=Math.max(peak,r);
                if(k>=start+12*16*15 && k<start+12*16*16) { min=Math.min(min,x); max=Math.max(max,x); }
            }
            split=Math.max(split,(max-min)/d.unit);
            if(i==54) {
                byte[] snapshot=HemMeshChecks.bytes(data);
                asset.pose(skin,clip,0,clip,0,0,Double.NaN,d);
                require(Arrays.equals(snapshot,HemMeshChecks.bytes(d.offsets)),"暂停漂移");
            }
        }
        System.out.printf("实模 151 帧毛布接触 %d 次，触及预算 %d 帧%n",contacts,capped);
        require(peak>.032 && split>.015,"毛束未独立受力");
        require(drapePeak>.001 && drapePeak<=.04501,"实模折角偏移异常 "+drapePeak);
        System.out.printf("外部测试模型 %d 顶点、%d 个铰链，多层衣摆峰值 %.5f；局部浸湿 %.3f，离水缓干通过%n",net.vertices,net.bends(),drapePeak,soaked);
        System.out.printf("外毛生效三角面角点 %d，最大偏移 %.4f，同截面最大横向差 %.4f%n",n,peak,split);
    }
    public static void main(String[] args) throws Exception {
        crossTwice(); crush();
        float prior=Float.MAX_VALUE;
        for(var f:HemMesh.Fabric.values()) {
            float z=drape(f); require(z>0 && z<prior,"软硬未区分"); prior=z; System.out.println(f+" 风压偏移 "+z);
        }
        coat(Path.of(args[0]));
    }
}
