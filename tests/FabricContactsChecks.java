package dev.rlpfox.prismweave;

import java.util.*;

public final class FabricContactsChecks {
    static void require(boolean ok,String text) { if(!ok) throw new AssertionError(text); }
    static void verify(SpringChain c) {
        var x=c.position;
        for(int i=0;i<3;i++) require(x[i]==c.target[i],"根部移动");
        for(int i=3;i<x.length;i+=3) {
            double d=SpringChainChecks.length(c.target,i);
            require(Math.abs(d-SpringChainChecks.length(x,i))<1e-8,"骨长变化");
            double dot=0;
            for(int j=i;j<i+3;j++) dot+=(x[j]-x[j-3])*(c.target[j]-c.target[j-3]);
            require(dot>.55*d*d,"关节翻折 "+dot/(d*d));
        }
    }
    static FabricContacts make() {
        var g=new FabricContacts(new SpringChain(10,false),new SpringChain(10,true),2);
        g.strip(0,10,false); g.strip(1,10,true);
        for(int i=0;i<4;i++) for(int j=0;j<10;j++) {
            var p=g.chains[i].target; p[3*j]=i; p[3*j+1]=-.06*j;
        }
        return g;
    }
    static void pair(int a,int b,int fps) {
        var g=make(); var l=g.chains[a]; var r=g.chains[b];
        g.chains[3].active=false;
        for(int i=0;i<=fps;i++) {
            for(int j=0;j<10;j++) r.target[3*j]=a+.3-(b==2&&a==1?.239:.187)*Math.min(1,i*2./fps);
            g.solve((double)i/fps,1); verify(l); verify(r);
        }
        double left=l.target[18]-l.position[18],right=r.position[18]-r.target[18];
        require(left>.001 && right>.001,"未产生双向推力 "+left+" "+right);
        double[] p=r.position.clone(); g.solve(1,1); require(Arrays.equals(p,r.position),"暂停漂移");
        for(int i=1;i<=fps;i++) {
            for(int j=0;j<10;j++) r.target[3*j]=a+.31;
            g.solve(1.+(double)i/fps,1);
        }
        require(Math.abs(l.position[18]-a)<.001,"未恢复");
        System.out.printf("%d 帧，部件 %d ↔ %d，分别避让 %.4f / %.4f%n",fps,a,b,left,right);
    }
    static double seam(boolean stitch) {
        var g=make(); g.chains[3].stitched=stitch;
        var a=g.chains[2]; var b=g.chains[3];
        for(int j=0;j<10;j++) b.target[3*j]=2.05;
        g.clearWalls(Math.PI/2); g.wall(-.2,-.9,-2.006,.2,-.36,-1.9);
        for(int i=0;i<60;i++) { g.solve(i/60.,1); verify(a); verify(b); }
        require(a.position[24]>2.01,"旋转后的墙面没有推动衣片");
        return b.position[24]-b.target[24];
    }
    // 读入真实骨骼的世界坐标。在测试中用绕腰线的等效轴旋转实现展开。
    static void fox() throws java.io.IOException {
        var lines=new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
        var air=new PreviewAir(); var g=new FabricContacts(new SpringChain(20,false),new SpringChain(18,true),24);
        int count=0,frames=0;
        for(String line;(line=lines.readLine())!=null;) {
            var input=new StringTokenizer(line);
            double t=Double.parseDouble(input.nextToken());
            air.exposure=1; air.speed=4.6; air.bodyYaw=.7*Math.sin(2*t); air.update(t,0,0,0,1);
            var tail=g.chains[0]; tail.clearBody();
            for(int i=0;i<4;i++) {
                double[] v=new double[7];
                for(int j=0;j<7;j++) v[j]=Double.parseDouble(input.nextToken());
                tail.capsule(v[0],v[1],v[2],v[3],v[4],v[5],v[6]);
            }
            double cx=Double.parseDouble(input.nextToken()),cz=Double.parseDouble(input.nextToken());
            for(int i=0;i<g.chains.length;i++) {
                int n=Integer.parseInt(input.nextToken());
                if(g.chains[i]==null) g.strip(i-2,n,i!=2 && i!=9);
                var c=g.chains[i]; var a=c.target;
                for(int j=0;j<a.length;j++) a[j]=Double.parseDouble(input.nextToken());
                c.windX=air.windX*(c.cloth?.36:1); c.windZ=air.windZ*(c.cloth?.36:1);
                if(!c.cloth) continue;
                double x=a[0]-cx,z=a[2]-cz,r=Math.hypot(x,z); x/=r; z/=r;
                for(int j=0;j<a.length-3;j+=3) {
                    double angle=air.bend(j/3,n-1),cos=Math.cos(angle),sin=Math.sin(angle);
                    for(int k=j+3;k<a.length;k+=3) {
                        double rad=(a[k]-a[j])*x+(a[k+2]-a[j+2])*z,y=a[k+1]-a[j+1];
                        double shift=(cos-1)*rad-sin*y;
                        a[k]+=x*shift; a[k+1]=a[j+1]+sin*rad+cos*y; a[k+2]+=z*shift;
                    }
                }
            }
            g.solve(t,1); count+=g.contacts; frames++;
            var out=new StringJoiner(",","[","]");
            for(var chain:g.chains) {
                verify(chain);
                for(double v:chain.position) out.add(Float.toString((float)v));
            }
            System.out.println(out);
        }
        require(count>0,"真实动作没有接触");
        System.err.printf("外部测试模型 %d 帧，共 %d 次骨骼采样点接触%n",frames,count);
    }
    public static void main(String[] args) throws java.io.IOException {
        if(args.length!=0) { fox(); return; }
        for(int fps:new int[]{25,60,144,240}) {
            pair(0,1,fps); pair(0,2,fps); pair(1,2,fps);
        }
        require(seam(true)>.003 && Math.abs(seam(false))<1e-6,"衣片间未传递受力");
        System.out.println("环境接触与相邻衣片传力通过");
    }
}
