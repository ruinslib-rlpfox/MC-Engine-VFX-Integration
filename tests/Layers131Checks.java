package dev.rlpfox.prismweave;

import java.util.*;
import static dev.rlpfox.prismweave.FabricContactsChecks.*;

public final class Layers131Checks {
    static LayerContacts.State sheet(float[] pose,float[] free,int... faces) {
        var edges=new LinkedHashSet<Integer>();
        for(int i=0;i<faces.length;i+=3) for(int k=0;k<3;k++) {
            int a=faces[i+k],b=faces[i+(k+1)%3]; edges.add(Math.min(a,b)*100+Math.max(a,b));
        }
        int[] links=new int[edges.size()*2]; int j=0;
        for(int pair:edges) { links[j++]=pair/100; links[j++]=pair%100; }
        var net=new LayerContacts(faces,links,edges.size(),free);
        var s=net.new State(); s.reset(pose); return s;
    }
    public static void main(String[] args) {
        float[] rest={-.1f,-.1f,0,.1f,-.1f,0,0,.1f,0,0,0,.03f};
        var rng=new Random(131); int passes=0;
        var s=sheet(rest,new float[]{0,0,0,1},0,1,2);
        for(int i=0;i<2500;i++) {
            float[] p=rest.clone(),q=rest.clone();
            p[9]=rng.nextFloat(-.12f,.12f); q[9]=rng.nextFloat(-.12f,.12f); q[11]=-.03f;
            float mid=Math.abs(.5f*(p[9]+q[9]));
            s.solve(p,q,1);
            if(mid<.049f) { require(q[11]>.00449 && s.crossings==1,"跨面漏检 "+i); passes++; }
            if(mid>.051f) require(q[11]==-.03f,"空隙误挡");
            for(int k=0;k<9;k++) require(q[k]==p[k],"固定层发生位移");
        }
        float[] moving=rest.clone(); moving[2]=moving[5]=moving[8]=.05f;
        var both=sheet(rest,new float[]{1,1,1,1},0,1,2); both.solve(rest,moving,1);
        require(moving[11]>.03 && moving[2]<.05 && both.crossings==1,"运动面没有双向反力");
        float[] rim={-.08f,0,0,.08f,0,0,0,.012f,0,0,-.08f,.02f,0,.08f,.02f,.012f,0,.02f};
        var border=sheet(rim,new float[]{0,0,0,1,1,1},0,1,2,3,4,5);
        float[] end=rim.clone(); for(int j=11;j<18;j+=3) end[j]=-.02f;
        border.solve(rim,end,1);
        require(border.rimHits>0 && (end[11]+end[14])*.5f>.0044f,"开衩自由边穿越");
        float[] flat={-.1f,-.1f,0,.1f,-.1f,0,0,.1f,0,-.06f,-.06f,.02f,.06f,-.06f,.02f,0,.06f,.02f,0,0,.04f};
        var stack=sheet(flat,new float[]{0,0,0,1,1,1,1},0,1,2,3,4,5);
        float[] next=flat.clone(); next[11]=next[14]=next[17]=.002f; next[20]=.003f;
        for(int step=0;step<4;step++) stack.solve(flat,next,1);
        require(next[11]>.0044 && next[14]>.0044 && next[17]>.0044 && next[20]>.0088,"三层夹击未分离 "+Arrays.toString(next));
        float[] crease={-.1f,-.1f,0,.1f,-.1f,0,0,.1f,0, .25f,.1f,0, .25f,.2f,0, .2f,.3f,0, 0,0,.03f};
        var fold=sheet(crease,new float[]{0,0,0,0,0,0,1},0,1,2,1,2,3,2,3,4,3,4,5,4,5,6);
        float[] folded=crease.clone(); folded[20]=-.03f; fold.solve(crease,folded,1);
        require(folded[20]>.0044,"同片折回未挡住");
        rest[11]=.001f; s.reset(rest); float[] thin=rest.clone(); s.solve(rest,thin,1);
        require(Arrays.equals(thin,rest),"原始窄缝被撑开");
        System.out.printf("2500 条轨迹中 %d 条明确跨面，另通过运动层、自由边、三层夹击、同片折回与窄缝检查%n",passes);
    }
}
