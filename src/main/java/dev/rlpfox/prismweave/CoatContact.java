package dev.rlpfox.prismweave;

import java.util.Arrays;

/** 毛束接触球对运动三角面。三轴区间交集筛掉远处的点，面、缝边、角点共用最近点约束。 */
final class CoatContact {
    private static final int BINS=64, WORDS=(TailCoat.TEXELS+63)/64;
    private final long[] lower=new long[3*BINS*WORDS], upper=new long[lower.length];
    private final float[] origin=new float[3],limit=new float[3];
    private final int[] query=new int[6];
    private final float[] a=new float[3],b=new float[3],c=new float[3],normal=new float[3];
    private float wa,wb,wc,scale;
    int hits,tests;
    boolean limited;
    private int cursor;
    private int bin(int k,float value) {
        return (k*BINS+Math.clamp((int)((value-origin[k])*scale),0,BINS-1))*WORDS;
    }
    private void index(float[] from,float[] to,float unit) {
        Arrays.fill(lower,0); Arrays.fill(upper,0);
        Arrays.fill(origin,Float.POSITIVE_INFINITY); Arrays.fill(limit,Float.NEGATIVE_INFINITY);
        scale=22/unit;
        float pad=.021f*unit;
        for(int j=0;j<from.length;j+=3) for(int k=0;k<3;k++) {
            origin[k]=Math.min(origin[k],Math.min(from[j+k],to[j+k])-pad);
            limit[k]=Math.max(limit[k],Math.max(from[j+k],to[j+k])+pad);
        }
        for(int i=0;i<from.length/3;i++) for(int k=0;k<3;k++) {
            int j=3*i+k;
            lower[bin(k,Math.min(from[j],to[j])-pad)+(i>>6)]|=1L<<i;
            upper[bin(k,Math.max(from[j],to[j])+pad)+(i>>6)]|=1L<<i;
        }
        // 每个桶同时保留左侧已经开始、右侧尚未结束的扫掠区间。
        for(int k=0;k<3;k++) for(int t=WORDS;t<BINS*WORDS;t++) {
            int l=k*BINS*WORDS+t,r=(k+1)*BINS*WORDS-1-t;
            lower[l]|=lower[l-WORDS]; upper[r]|=upper[r+WORDS];
        }
    }
    final HemWrap wraps=new HemWrap();
    void solve(int[] faces,float[] mass,HemMesh.Fabric[] cloth,float[] old,float[] x,
               float[] start,float[] end,float[] wet,float unit) {
        solve(faces,mass,cloth,old,x,start,end,wet,unit,null,0);
    }
    void solve(int[] faces,float[] mass,HemMesh.Fabric[] cloth,float[] old,float[] x,
               float[] start,float[] end,float[] wet,float unit,byte[] openEdges,float h) {
        hits=tests=0; limited=false;
        index(start,end,unit);
        outer: for(int j=0;j<faces.length;j+=3) {
            int f=(cursor+j)%faces.length;
            int A=3*faces[f],B=3*faces[f+1],C=3*faces[f+2];
            for(int k=0;k<3;k++) {
                float lo=Math.min(Math.min(x[A+k],old[A+k]),Math.min(Math.min(x[B+k],old[B+k]),Math.min(x[C+k],old[C+k])));
                if(lo>limit[k]) continue outer;
                float hi=Math.max(Math.max(x[A+k],old[A+k]),Math.max(Math.max(x[B+k],old[B+k]),Math.max(x[C+k],old[C+k])));
                if(hi<origin[k]) continue outer;
                query[k]=bin(k,hi); query[k+3]=bin(k,lo);
            }
            for(int word=0;word<WORDS;word++) {
                long mask=lower[query[0]+word]&upper[query[3]+word]&lower[query[1]+word]&upper[query[4]+word]
                    &lower[query[2]+word]&upper[query[5]+word];
                while(mask!=0) {
                    int strand=64*word+Long.numberOfTrailingZeros(mask); mask&=mask-1;
                    if(++tests>8192) { cursor=(f+3)%faces.length; limited=true; break outer; }
                    if(contact(A,B,C,3*strand,mass,cloth,old,x,start,end,wet[strand],unit)) hits++;
                    if(openEdges!=null && openEdges[f/3]!=0) wraps.offer(f,openEdges[f/3],strand,faces,x,end,unit);
                }
            }
        }
        if(!limited) cursor=0;
        if(openEdges!=null) wraps.solve(faces,mass,cloth,x,end,wet,h,unit);
    }
    private static float dot(float[] u,float[] v) { return u[0]*v[0]+u[1]*v[1]+u[2]*v[2]; }
    // 原点为球心。求三角形上最近点的重心坐标，投影在面外时转到有限边或角点。
    private boolean closest() {
        float aa=dot(a,a),ab=dot(a,b),ac=dot(a,c),bb=dot(b,b),bc=dot(b,c),cc=dot(c,c);
        float d1=aa-ab,d2=aa-ac,d3=ab-bb,d4=ab-bc,d5=ac-bc,d6=ac-cc;
        if(d1<=0 && d2<=0) { wa=1; wb=wc=0; return true; }
        if(d3>=0 && d4<=d3) { wb=1; wa=wc=0; return true; }
        if(d6>=0 && d5<=d6) { wc=1; wa=wb=0; return true; }
        float vc=d1*d4-d3*d2,vb=d5*d2-d1*d6,va=d3*d6-d5*d4;
        if(vc<=0 && d1>=0 && d3<=0 && d1>d3) { wb=d1/(d1-d3); wa=1-wb; wc=0; }
        else if(vb<=0 && d2>=0 && d6<=0 && d2>d6) { wc=d2/(d2-d6); wa=1-wc; wb=0; }
        else if(va<=0 && d4>=d3 && d5>=d6 && d4-d3+d5-d6>0) { wc=(d4-d3)/(d4-d3+d5-d6); wb=1-wc; wa=0; }
        else {
            float sum=va+vb+vc;
            if(!(sum>0)) return false;
            wa=va/sum; wb=vb/sum; wc=vc/sum;
            if(wa<0 || wb<0 || wc<0) return false;
        }
        return true;
    }
    private boolean contact(int A,int B,int C,int P,float[] mass,HemMesh.Fabric[] cloth,float[] old,float[] x,
                            float[] start,float[] end,float wet,float unit) {
        float thickness=(cloth[A/3].thick+cloth[B/3].thick+cloth[C/3].thick)/3;
        float gap=unit*(.011f+.004f*thickness-.004f*wet);
        float t=0;
        for(int it=0;it<10;it++) {
            for(int k=0;k<3;k++) {
                float p=start[P+k]+t*(end[P+k]-start[P+k]);
                a[k]=old[A+k]+t*(x[A+k]-old[A+k])-p;
                b[k]=old[B+k]+t*(x[B+k]-old[B+k])-p;
                c[k]=old[C+k]+t*(x[C+k]-old[C+k])-p;
            }
            if(!closest()) return false;
            for(int k=0;k<3;k++) normal[k]=-wa*a[k]-wb*b[k]-wc*c[k];
            float dist=(float)Math.sqrt(dot(normal,normal));
            if(dist<unit*1e-7f) {
                // 完全重合取面法线，退化三角形不给任意方向的冲量。
                normal[0]=(b[1]-a[1])*(c[2]-a[2])-(b[2]-a[2])*(c[1]-a[1]);
                normal[1]=(b[2]-a[2])*(c[0]-a[0])-(b[0]-a[0])*(c[2]-a[2]);
                normal[2]=(b[0]-a[0])*(c[1]-a[1])-(b[1]-a[1])*(c[0]-a[0]);
                float len=(float)Math.sqrt(dot(normal,normal)); if(!(len>1e-12f*unit*unit)) return false;
                for(int k=0;k<3;k++) normal[k]/=len;
            } else for(int k=0;k<3;k++) normal[k]/=dist;
            if(dist<=gap*1.0005f) break;
            // 沿当前支撑平面推算最早可能到达的时刻。三个顶点分别运动，不能把布当静态平面。
            float u=0,v=0,w=0;
            for(int k=0;k<3;k++) {
                float dp=end[P+k]-start[P+k];
                u+=normal[k]*(x[A+k]-old[A+k]-dp);
                v+=normal[k]*(x[B+k]-old[B+k]-dp);
                w+=normal[k]*(x[C+k]-old[C+k]-dp);
            }
            float approach=Math.max(u,Math.max(v,w));
            if(approach<=0 || it==9) return false;
            t+=(dist-gap)/approach;
            if(t>1) return false;
        }
        float delta=0,slide=0;
        for(int k=0;k<3;k++) {
            float current=end[P+k]-wa*x[A+k]-wb*x[B+k]-wc*x[C+k];
            float prior=start[P+k]-wa*old[A+k]-wb*old[B+k]-wc*old[C+k];
            a[k]=current-prior; delta+=normal[k]*current; slide+=normal[k]*a[k];
        }
        float push=Math.min(.032f*unit,gap-delta); if(!(push>0)) return false;
        for(int k=0;k<3;k++) a[k]-=normal[k]*slide;
        float drag=Math.min(.65f,(.16f+.54f*wet)*thickness*push/(float)Math.sqrt(dot(a,a)+1e-20));
        float ma=wa*mass[A/3],mb=wb*mass[B/3],mc=wc*mass[C/3],mp=.82f-.32f*wet;
        float inverse=1/(mp+wa*ma+wb*mb+wc*mc);
        for(int k=0;k<3;k++) {
            float impulse=(push*normal[k]-drag*a[k])*inverse;
            end[P+k]+=mp*impulse;
            x[A+k]-=ma*impulse; x[B+k]-=mb*impulse; x[C+k]-=mc*impulse;
        }
        return true;
    }
}
