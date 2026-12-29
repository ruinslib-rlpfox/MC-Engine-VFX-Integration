package dev.rlpfox.prismweave;

import java.nio.FloatBuffer;
import java.util.Arrays;

/** 按屏幕覆盖取样。每个区间左闭右开，最后一个区间没有上限。 */
final class ParticleDepth {
    static final int WIDTH=64, HEIGHT=36, BYTES=WIDTH*HEIGHT*16, MAX=4;
    record Bands(int a,int b,int c) {
        static final Bands SINGLE=new Bands(0,0,0);
        int count() { return c>0?4:b>0?3:a>0?2:1; }
        int edge(int i) { return switch(i) { case 1->a; case 2->b; case 3->c; default->0; }; }
        // 对应着色器 Program.w：低七位下限，接下来七位上限，最高一位为发光。
        int range(int i) { return edge(i) | edge(i+1)<<7; }
        String label() { return count()+" 层"+(a==0?"":" · "+a+(b==0?"":"/"+b)+(c==0?"":"/"+c)+" 格"); }
        static Bands fixed(int first,int count) {
            if(count<=1 || first==0) return SINGLE;
            int a=Math.clamp(first,1,66-count);
            int b=count>2?Math.min(67-count,2*a):0;
            return new Bands(a,b,count>3?Math.min(64,2*b):0);
        }
    }
    private final float[] samples=new float[BYTES/4];
    private final int[] votes=new int[MAX], next=new int[MAX];
    private Bands bands=Bands.SINGLE, fallback=Bands.SINGLE;
    private int empty;
    private final ParticleAllocation.Layers scheduler=new ParticleAllocation.Layers();
    private boolean schedule,move;
    void reset(Bands fixed) { reset(fixed,false,true); }
    void reset(Bands fixed,boolean automatic,boolean adaptEdges) {
        schedule=automatic; move=adaptEdges;
        scheduler.reset(fixed.count());
        fallback=fixed;
        resize(automatic?scheduler.count():fixed.count());
    }
    private void resize(int count) {
        bands=Bands.fixed(fallback.a(),count);
        Arrays.fill(votes,0); empty=0;
    }
    void cost(double ms,double limit) { scheduler.cost(ms,limit); }
    Bands bands() { return bands; }
    void accept(FloatBuffer depths) {
        int n=0, count=bands.count();
        while(depths.hasRemaining() && n<samples.length) {
            float z=depths.get();
            if(z>0 && Float.isFinite(z)) samples[n++]=Math.min(128,z);
        }
        Arrays.sort(samples,0,n);
        if(schedule) {
            scheduler.vote(samples,n);
            if(scheduler.count()!=count) { resize(scheduler.count()); return; }
        }
        if(!move || count==1) return;
        if(n<3*count) {
            Arrays.fill(votes,0);
            if(++empty>=8) resize(count);
            return;
        }
        empty=0;
        int below=0;
        for(int i=1;i<count;i++) {
            int here=bands.edge(i);
            while(below<n && samples[below]<here) below++;
            // 每条边界取相邻两组中心的几何平均；平衡时不追逐空隙中的噪声。
            float lo=samples[n*(2*i-1)/(2*count)], hi=samples[n*(2*i+1)/(2*count)];
            int target=Math.clamp(Math.round(Math.sqrt(lo*hi)),i,64-(count-1-i));
            int sign=Integer.compare(target,here);
            next[i]=here;
            if(Math.abs(below*count-i*n)*3<=n || sign==0 || Math.abs(target-here)<here*.08) votes[i]=0;
            else {
                votes[i]=votes[i]*sign>0?votes[i]+sign:sign;
                if(Math.abs(votes[i])>=2) {
                    votes[i]=0;
                    next[i]+=sign*Math.min(Math.abs(target-here),Math.max(1,here/2));
                }
            }
            next[i]=Math.clamp(next[i],next[i-1]+1,64-(count-1-i));
        }
        bands=new Bands(next[1],count>=3?next[2]:0,count==4?next[3]:0);
    }
}
