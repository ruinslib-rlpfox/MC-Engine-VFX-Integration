package dev.rlpfox.prismweave;

import java.nio.ShortBuffer;
import java.util.Arrays;

/** 一格一个需求桶。保存距离而非旧层号，移动分界后仍能把需求交给正确的层。 */
final class ParticleAllocation {
    // 4×4 屏幕块，每块独立维护 65 个距离桶。每行 16 个块横排在同一张读回图上。
    static final int TILES=16, BINS=65*TILES, BYTES=BINS*8, LEASE=8;
    private final int[] life=new int[BINS];
    private final int[] priority=new int[4*TILES];
    final int[] masks=new int[4];
    int wanted,allocated;
    void reset() { Arrays.fill(life,0); clear(); }
    void clear() { Arrays.fill(masks,0); wanted=allocated=0; }
    void accept(ShortBuffer samples) {
        for(int i=0;i<BINS;i++) life[i]=(samples.get(i*4)&0x7fff)!=0?LEASE:Math.max(0,life[i]-1);
    }
    int demand(ParticleDepth.Bands bands) {
        int mask=0;
        Arrays.fill(priority,0);
        for(int tile=0;tile<TILES;tile++) {
            int layer=0;
            for(int z=0;z<65;z++) {
                if(layer+1<bands.count() && z>=bands.edge(layer+1)) layer++;
                int age=life[tile*65+z];
                if(age>0) {
                    mask|=1<<layer;
                    int k=layer*TILES+tile;
                    priority[k]=Math.max(priority[k],age);
                }
            }
        }
        return mask;
    }
    // 先分配最近看见的块，同龄时保留常驻块。打包顺序固定，不跟随粒子顺序变化。
    int plan(ParticleDepth.Bands bands,boolean fallback,int w,int h,long pixels) {
        demand(bands);
        if(fallback) Arrays.fill(priority,0,bands.count()*TILES,LEASE);
        int[] old=masks.clone(); clear();
        int active=0;
        for(int age=LEASE;age>0;age--) for(int keep=1;keep>=0;keep--) {
            for(int k=0;k<bands.count()*TILES;k++) {
                int i=k/TILES,bit=1<<(k%TILES);
                if(priority[k]!=age || ((old[i]&bit)!=0)!=(keep==1)) continue;
                wanted++;
                int n=Integer.bitCount(masks[i]);
                long extra=area(w,h,n+1)-area(w,h,n);
                if(extra>pixels) continue;
                pixels-=extra; allocated++; masks[i]|=bit; active|=1<<i;
            }
        }
        return active;
    }
    // 每块四周留 8 像素，旋转后的精灵和亚像素抖动仍完整落在所属块内。
    // 1/2/3/4 列，按整行增长。达到整屏费用时直接改用全屏布局。
    static int cols(int n) { return n<=2?n:n<=4?2:n<=9?3:4; }
    static long area(int w,int h,int n) {
        if(n==0) return 0;
        int c=cols(n);
        return Math.min((long)w*h,(long)c*Math.ceilDiv(n,c)*(Math.ceilDiv(w,4)+16)*(Math.ceilDiv(h,4)+16));
    }
    int columns(int w,int h,int i) {
        int n=Integer.bitCount(masks[i]);
        return area(w,h,n)==(long)w*h?0:cols(n);
    }
    int width(int w,int h,int i) {
        int c=columns(w,h,i);
        return c==0?w:c*(Math.ceilDiv(w,4)+16);
    }
    int height(int w,int h,int i) {
        int c=columns(w,h,i);
        return c==0?h:Math.ceilDiv(Integer.bitCount(masks[i]),c)*(Math.ceilDiv(h,4)+16);
    }
    long pixels(int w,int h) {
        long total=0;
        for(int mask:masks) total+=area(w,h,Integer.bitCount(mask));
        return total;
    }
    int code(int w,int h,int i) { return masks[i] | columns(w,h,i)<<16; }
    static int select(int wanted,int resident,int capacity) {
        // 同等条件先保留已经在用的层，其次选择近层；回收后再建新图，不允许瞬时超支。
        int mask=0;
        while(capacity-->0 && wanted!=0) {
            int existing=wanted&resident;
            int bit=Integer.lowestOneBit(existing!=0?existing:wanted);
            mask|=bit; wanted^=bit;
        }
        return mask;
    }

    /** 一次深度读回只投一票。拥挤程度与有效深度跨度共同决定需要的层数。 */
    static final class Layers {
        private int ceiling,count,up,down,hold;
        private boolean pressure;
        void reset(int maximum) { ceiling=maximum; count=Math.min(2,maximum); up=down=hold=0; pressure=false; }
        int count() { return count; }
        void cost(double ms,double limit) {
            if(ms<0 || limit<=0 || ms<limit*.78) pressure=false;
            else if(ms>limit*1.12) pressure=true;
        }
        void vote(float[] sorted,int n) {
            if(hold>0) { hold--; return; }
            int want=1;
            if(n>=12) {
                float near=sorted[n/10], far=sorted[n-1-n/10];
                if(far-near>=Math.max(1,near*.26f) && near<64) want=2;
                if(n>=64 && want==2 && far-near>=Math.max(3,near*.9f)) want=3;
                if(n>=192 && want==3 && far-near>=Math.max(6,near*2)) want=4;
            }
            want=Math.min(want,ceiling);
            if(pressure) want=Math.min(want,Math.max(1,count-1));
            up=want>count?up+1:0;
            down=want<count?down+1:0;
            if(up>=4 || down>=(pressure?3:8)) {
                count+=up>0?1:-1;
                up=down=0; hold=6;
            }
        }
    }
}
