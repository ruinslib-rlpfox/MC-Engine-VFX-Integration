package dev.rlpfox.prismweave;

import java.util.*;
import static dev.rlpfox.prismweave.FabricContactsChecks.require;

public final class Moon132Checks {
    static void depth() {
        int n=MoonShadow.SIZE;
        MoonShadow s=new MoonShadow();
        var random=new Random(132); int samples=0;
        for(int test=0;test<10;test++) {
            float[] boxes=new float[6*20];
            for(int i=0;i<boxes.length;i+=6) for(int j=0;j<3;j++) {
                float lo=random.nextFloat(-5,5);
                boxes[i+j]=lo; boxes[i+j+3]=lo+random.nextFloat(.12f,1.35f);
            }
            var scene=new MoonShadow.Scene(0,0,0,boxes); s.draw(scene,0,0,0);
            require(!s.draw(scene,.00001,0,0),"重复构图");
            double[] d=new double[3];
            for(int f=0;f<6;f++) for(int x=0;x<n;x+=2) for(int y=0;y<n;y+=2) {
                d[f/2]=f%2==0?1:-1; d[(f/2+1)%3]=(x+.5)*2/n-1; d[(f/2+2)%3]=(y+.5)*2/n-1;
                double depth=64;
                for(int i=0;i<boxes.length;i+=6) {
                    double lo=0,hi=64;
                    for(int j=0;j<3;j++) {
                        double a=boxes[i+j]/d[j],b=boxes[i+j+3]/d[j];
                        lo=Math.max(lo,Math.min(a,b)); hi=Math.min(hi,Math.max(a,b));
                    }
                    if(lo<=hi) depth=Math.min(depth,lo);
                }
                require(Math.abs(s.depth[y*6*n+f*n+x]-depth)<.0001,"深度图与直线求交不符"); samples++;
            }
        }
        int down=(n/2)*6*n+3*n+n/2;
        var roof=new MoonShadow.Scene(0,0,0,new float[]{-2,1,-2,2,1.5f,2});
        s.draw(roof,0,3,0); require(s.depth[down]==1.5f,"半砖屋顶漏光");
        s.draw(roof,0,1.2,0); require(s.depth[down]==0,"墙内发光");
        s.draw(new MoonShadow.Scene(0,0,0,new float[0]),0,3,0); require(s.depth[down]==64,"拆除屋顶后残留阴影");
        System.out.println(samples+" 条六面光线交叉验证、半砖、墙内光源与拆墙刷新通过");
    }
    public static void main(String[] args) {
        depth();
        double min=1e3,max=0;
        for(int j=0;j<=1200;j++) {
            float t=j/120f; double radius=0;
            for(int i=0;i<12;i++) {
                var p=EclipseDomain.outer(i,t); double r=Math.sqrt(p.square());
                require(r<12 && r>1,"远场轨道越界"); radius+=r/12;
                if(j>0) require(p.sub(EclipseDomain.outer(i,(j-1)/120f)).square()<.02,"轨道跳变");
            }
            min=Math.min(min,radius); max=Math.max(max,radius);
        }
        require(max-min>1 && EclipseDomain.field(EclipseDomain.cue(5.8))==12,"引力场未展开");
        System.out.printf("外圈平均轨道半径 %.2f 至 %.2f 格%n",min,max);
    }
}
