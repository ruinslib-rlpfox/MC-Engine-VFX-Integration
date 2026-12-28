package dev.rlpfox.prismweave;

import java.util.Arrays;

/** 共边铰链：角度相对随动画移动的衣片计算，正负分别代表山折和谷折。 */
final class HemFolds {
    private final int[] points;
    private final float[] mass, stiffness, yield, creep;
    final int count;

    HemFolds(int[] points,float[] mass,HemMesh.Fabric[] fabrics) {
        this.points=points; this.mass=mass; count=points.length/4;
        stiffness=new float[count]; yield=new float[count]; creep=new float[count];
        for(int i=0;i<count;i++) {
            float k=0;
            for(int j=4*i;j<4*i+4;j++) k+=.25f*fabrics[points[j]].bend;
            stiffness[i]=k; yield[i]=.44f+1.65f*k; creep[i]=1.6f*(1-2*k);
        }
    }

    // 正向面法线为 AB × AC，背向为 AD × AB。可选输出四个顶点的解析角度梯度。
    static double angle(float[] p,int a,int b,int c,int d,double[] g) {
        double x=p[b]-p[a],y=p[b+1]-p[a+1],z=p[b+2]-p[a+2];
        double u=p[c]-p[a],v=p[c+1]-p[a+1],w=p[c+2]-p[a+2];
        double U=p[d]-p[a],V=p[d+1]-p[a+1],W=p[d+2]-p[a+2];
        double nx=y*w-z*v,ny=z*u-x*w,nz=x*v-y*u;
        double mx=V*z-W*y,my=W*x-U*z,mz=U*y-V*x;
        double e2=x*x+y*y+z*z,n2=nx*nx+ny*ny+nz*nz,m2=mx*mx+my*my+mz*mz;
        if(e2<1e-20 || Math.min(n2,m2)<1e-9*e2*e2) return Double.NaN;
        double len=Math.sqrt(e2);
        if(g!=null) {
            double t=(x*u+y*v+z*w)/e2,s=(x*U+y*V+z*W)/e2;
            g[6]=-len*nx/n2; g[7]=-len*ny/n2; g[8]=-len*nz/n2;
            g[9]=-len*mx/m2; g[10]=-len*my/m2; g[11]=-len*mz/m2;
            for(int j=0;j<3;j++) {
                g[3+j]=-t*g[6+j]-s*g[9+j];
                g[j]=-g[3+j]-g[6+j]-g[9+j];
            }
        }
        return Math.atan2(-len*(nx*U+ny*V+nz*W),nx*mx+ny*my+nz*mz);
    }
    static double wrap(double a) {
        return a>Math.PI?a-2*Math.PI:a< -Math.PI?a+2*Math.PI:a;
    }
    final class State {
        private final double[] gradient=new double[12];
        private final float[] crease=new float[count];
        private boolean reverse;
        void clear() { Arrays.fill(crease,0); reverse=false; }
        float memory(int i) { return crease[i]; }
        void project(float[] x,float[] guide,float dt,float unit) {
            float k=Math.min(1,120*dt);
            for(int l=0;l<count;l++) {
                int i=reverse?count-1-l:l,j=4*i;
                int a=3*points[j],b=3*points[j+1],c=3*points[j+2],d=3*points[j+3];
                double reference=angle(guide,a,b,c,d,null);
                double delta=wrap(angle(x,a,b,c,d,gradient)-reference-crease[i]);
                if(!Double.isFinite(delta) || Math.abs(delta)<1e-5) continue;
                double denom=0;
                for(int q=0;q<4;q++) {
                    int t=3*q; double u=gradient[t],v=gradient[t+1],w=gradient[t+2];
                    denom+=mass[points[j+q]]*(u*u+v*v+w*w);
                }
                if(denom<1e-15) continue;
                // 只有超过屈服角的持续折叠才留下永久折痕。按秒累积，不随求解次数增长。
                double excess=Math.abs(delta)-yield[i];
                if(excess>0) crease[i]=(float)Math.clamp(crease[i]+Math.copySign(Math.min(1,excess)*dt*creep[i],delta),-.56,.56);
                double scale=-Math.clamp(delta,-.85,.85)*k*stiffness[i]/denom;
                // 限制单次位移；在夹扁的细三角形或近固定点处不放大扰动。
                double limit=.003*unit*k;
                for(int q=0;q<4;q++) {
                    int id=points[j+q]; double f=scale*mass[id];
                    for(int r=0;r<3;r++) x[3*id+r]+=(float)Math.clamp(f*gradient[3*q+r],-limit,limit);
                }
            }
            reverse=!reverse;
        }
    }
}
