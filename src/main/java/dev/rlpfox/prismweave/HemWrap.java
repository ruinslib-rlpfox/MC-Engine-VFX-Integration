package dev.rlpfox.prismweave;

import java.util.Arrays;

/** 每个毛环节点可持有三层独立布边约束，松开时逐条退绕。 */
final class HemWrap {
    private static final int N=TailCoat.TEXELS, STRIDE=3*TailCoat.SIDES, LEVELS=3, SLOTS=N*LEVELS;
    private final int[] edge=new int[SLOTS];
    private final float[] along=new float[SLOTS],hold=new float[SLOTS],cooldown=new float[SLOTS],turn=new float[SLOTS];
    private final float[] tangent=new float[3],inward=new float[3],normal=new float[3];
    private final float[] radial=new float[3],height=new float[3];
    private float length,parameter,distance,winding;
    int active,released;
    HemWrap() { clear(); }
    void clear() {
        Arrays.fill(edge,-1); Arrays.fill(cooldown,0); Arrays.fill(hold,0);
        active=released=0;
    }
    float grip(int i) { return hold[i*LEVELS]; }
    int layers(int strand) {
        int count=0; for(int j=0;j<LEVELS;j++) if(edge[strand*LEVELS+j]>=0) count++;
        return count;
    }
    private void release(int i) {
        released++;
        edge[i]=-1; hold[i]=0; cooldown[i]=.065f;
    }
    private static int corner(int[] faces,int e,int offset) {
        return 3*faces[e-e%3+(e%3+offset)%3];
    }
    // 在垂直于布边的截面上累计两段有向转角。肩部须分居布片两侧，弯折点在布外。
    private boolean measure(int e,int p,int[] faces,float[] x,float[] fur,float unit) {
        int a=3*faces[e],b=corner(faces,e,1),c=corner(faces,e,2);
        float l2=0;
        for(int k=0;k<3;k++) { float t=x[b+k]-x[a+k]; tangent[k]=t; l2+=t*t; }
        length=(float)Math.sqrt(l2);
        if(!(length>.001f*unit)) return false;
        float t=0,u=0;
        for(int k=0;k<3;k++) {
            tangent[k]/=length;
            t+=(fur[p+k]-x[a+k])*tangent[k]; u+=(x[c+k]-x[a+k])*tangent[k];
        }
        parameter=t/length;
        float r2=0;
        for(int k=0;k<3;k++) { float r=x[c+k]-x[a+k]-u*tangent[k]; inward[k]=r; r2+=r*r; }
        if(!(r2>1e-9f*unit*unit)) return false;
        float inv=1/(float)Math.sqrt(r2);
        for(int k=0;k<3;k++) inward[k]*=inv;
        for(int k=0;k<3;k++) {
            int j=(k+1)%3,l=(k+2)%3;
            normal[k]=tangent[j]*inward[l]-tangent[l]*inward[j];
        }
        for(int j=0;j<3;j++) {
            float r=0,h=0;
            for(int k=0;k<3;k++) {
                float delta=fur[p+(j-1)*STRIDE+k]-x[a+k];
                r-=delta*inward[k]; h+=delta*normal[k];
            }
            radial[j]=r; height[j]=h;
        }
        distance=(float)Math.hypot(radial[1],height[1]);
        winding=0;
        if(radial[1]<.001f*unit || height[0]*height[2]>=-1e-5f*unit*unit) return true;
        // 排除近乎笔直地擦过外缘的毛束。只有两段都朝同一方向绕行才形成包角。
        if(radial[1]-.5f*(radial[0]+radial[2])<.004f*unit) return true;
        float first=arc(0),second=arc(1);
        if(first*second>0) winding=first+second;
        return true;
    }
    private float arc(int j) {
        return (float)Math.atan2(radial[j]*height[j+1]-height[j]*radial[j+1],
            radial[j]*radial[j+1]+height[j]*height[j+1]);
    }
    // 复用碰撞宽相的候选，仅在开边附近测试三个连续毛环。不会因遍历预算用尽而丢失已有约束。
    void offer(int f,int bits,int strand,int[] faces,float[] x,float[] fur,float unit) {
        int p=3*strand,base=strand*LEVELS;
        if(bits==0 || p<STRIDE || p+STRIDE>=fur.length) return;
        for(int j=0;j<3;j++) {
            if((bits&(1<<j))==0) continue;
            int e=f+j,free=-1; boolean exists=false;
            for(int q=0;q<LEVELS;q++) {
                if(edge[base+q]==e) { exists=true; break; }
                if(edge[base+q]<0 && cooldown[base+q]<=0 && free<0) free=base+q;
            }
            if(exists || free<0) continue;
            if(!measure(e,p,faces,x,fur,unit) || parameter<0 || parameter>1 || distance>.019f*unit || Math.abs(winding)<2.05f) continue;
            edge[free]=e; along[free]=parameter; turn[free]=Math.signum(winding);
            return;
        }
    }
    void solve(int[] faces,float[] mass,HemMesh.Fabric[] cloth,float[] x,float[] fur,float[] wet,float h,float unit) {
        active=released=0;
        for(int i=0;i<SLOTS;i++) {
            int strand=i/LEVELS,e=edge[i],p=3*strand;
            if(e<0) { cooldown[i]=Math.max(0,cooldown[i]-h); continue; }
            if(!measure(e,p,faces,x,fur,unit) || distance>.048f*unit || parameter<-.12f || parameter>1.12f) {
                release(i); continue;
            }
            int a=3*faces[e],b=corner(faces,e,1);
            float water=wet[strand],thick=.5f*(cloth[a/3].thick+cloth[b/3].thick);
            float angle=winding*turn[i],gap=unit*(.011f+.004f*thick-.004f*water);
            float stretch=Math.max(0,distance-gap),slip=(parameter-along[i])*length;
            // 松开反转、过拉或滑到边端的环。湿毛增大摩擦，但不会永久焊在布上。
            boolean unwind=angle<1.65f || stretch>unit*(.012f+.005f*water) || parameter<0 || parameter>1;
            if(unwind) {
                hold[i]=Math.max(0,hold[i]-h*(angle<0?35:16-5*water));
                if(hold[i]==0) { release(i); continue; }
            } else hold[i]=Math.min(1,hold[i]+h*(14+8*water));
            if(hold[i]>=.20f) active++;
            // 绳绕柱摩擦近似：包角越大，能维持的张力差越大。超出静摩擦的部分沿布边滑走。
            float mu=(.19f+.27f*water)*thick;
            float grip=(float)(1-Math.exp(-mu*Math.max(0,angle)));
            float limit=grip*(.005f*unit+stretch);
            float stuck=Math.clamp(slip,-limit,limit);
            along[i]=Math.clamp(parameter-stuck/length,0,1);
            float wa=1-along[i],wb=along[i],ma=wa*mass[a/3],mb=wb*mass[b/3],mp=.82f-.32f*water;
            float force=hold[i]*Math.min(1,120*h)*(.22f+.52f*grip)/(mp+wa*ma+wb*mb);
            float pull=Math.min(.005f*unit,stretch)/Math.max(distance,1e-8f*unit);
            // 只拉回多出来的绳长，不把毛往布面里推；反作用分给两端，自由度为零的顶点不受力。
            for(int k=0;k<3;k++) {
                float outward=-radial[1]*inward[k]+height[1]*normal[k];
                float impulse=force*(outward*pull+stuck*tangent[k]);
                fur[p+k]-=mp*impulse; x[a+k]+=ma*impulse; x[b+k]+=mb*impulse;
            }
        }
    }
}
