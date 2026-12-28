package dev.rlpfox.prismweave;

import java.util.Arrays;

/** 每个预览槽独立的接触组。0 狐尾，1 发束，后面按衣片排列。不依赖游戏世界对象。 */
final class FabricContacts {
    final SpringChain[] chains;
    private double last=Double.NaN,cos,sin;
    private final double[] walls=new double[64*6];
    private int used;
    long sampledTick=Long.MIN_VALUE;
    int contacts,sweptPairs,sweptWalls;
    private final SweepContact hit=new SweepContact();
    // 细网格在蒙皮后才求解。保留同一帧每一小步的真实轨迹，不能拿最后一步重复扫整帧。
    private final double[][] track=new double[2][];
    private final double[] spheres=new double[40*7];
    private final long[] bands=new long[64];
    private double bottom,perUnit;
    private static final int MAX_STEPS=24;
    private int trackSteps;
    int stepsForCloth(int base) {
        return trackSteps==0?base:trackSteps*((base+trackSteps-1)/trackSteps);
    }
    boolean detail;

    FabricContacts(SpringChain tail,SpringChain hair,int strips) {
        chains=new SpringChain[2+strips]; chains[0]=tail; chains[1]=hair;
    }
    void strip(int index,int length,boolean sewn) {
        var c=chains[index+2]=new SpringChain(length,true);
        c.cloth=true; c.stitched=sewn;
    }
    void clearWalls(double yaw) {
        used=0; cos=Math.cos(yaw); sin=Math.sin(yaw);
    }
    // 盒子在世界轴方向，以模型原点为零、按预览缩放换回模型单位。
    boolean wall(double x,double y,double z,double X,double Y,double Z) {
        if(used==walls.length) return false;
        walls[used++]=x; walls[used++]=y; walls[used++]=z;
        walls[used++]=X; walls[used++]=Y; walls[used++]=Z;
        return used<walls.length;
    }
    void solve(double now,double unit) {
        boolean same=last==now;
        for(var c:chains) if(c.active) same&=c.unchanged(now);
        if(same) return;
        double dt=now-last;
        boolean reset=!(dt>=1e-7 && dt<=.11);
        int steps=reset?1:Math.max(1,(int)Math.ceil(dt*120-1e-9));
        contacts=sweptPairs=sweptWalls=0;
        for(var c:chains) if(c.active) c.prepare(now);
        // 高速时按尾链扫过的距离加密，衣片与尾链必须使用同一条分段路径。
        if(!reset && chains[0].active) steps=Math.min(MAX_STEPS,Math.max(steps,chains[0].sweepSteps(unit)));
        double h=reset?1./120:dt/steps;
        double stiffness=Math.min(1,h*120);
        trackSteps=detail && !reset?steps:0;
        if(trackSteps>0) remember(0);
        for(int s=1;s<=steps;s++) {
            for(var c:chains) if(c.active) {
                c.predict(now,h,(double)s/steps);
                Arrays.fill(c.correction,0);
            }
            for(int i=0;i<chains.length;i++) {
                var c=chains[i]; if(!c.active) continue;
                if(c.stitched && chains[i-1].active) seam(chains[i-1],c,stiffness);
                // 衣片之间由缝线约束，避免衣摆根部的重叠保护球互相顶开。
                for(int j=0;j<Math.min(2,i);j++) if(chains[j].active)
                    separate(chains[j],j,c,i,unit,stiffness);
                if(used!=0) blocks(c,i,unit,stiffness);
            }
            for(var c:chains) if(c.active) c.resolve(h,unit);
            if(trackSteps>0) remember(s);
        }
        for(var c:chains) if(c.active) c.finish(now);
        last=now;
    }
    private static void add(SpringChain c,int j,double x,double y,double z,double w) {
        c.correction[j]+=w*x; c.correction[j+1]+=w*y; c.correction[j+2]+=w*z;
    }
    private static double radius(int type,int j,int len) {
        double f=(double)j/(len-3);
        if(type==0) return Math.min(1,j/12.)*(.092+.047*Math.sin(Math.PI*f));
        return type==1?.065-.022*f:.032;
    }
    private void separate(SpringChain a,int typeA,SpringChain b,int typeB,double unit,double k) {
        double[] p=a.position,q=b.position;
        for(int i=3;i<p.length;i+=3) {
            double ra=radius(typeA,i,p.length);
            for(int j=3;j<q.length;j+=3) {
                double y=q[j+1]-p[i+1],sy=b.start[j+1]-a.start[i+1];
                if(y>.21*unit && sy>.21*unit || y<-.21*unit && sy<-.21*unit) continue;
                double x=q[j]-p[i],z=q[j+2]-p[i+2];
                double r=unit*(ra+radius(typeB,j,q.length)),d2=x*x+y*y+z*z;
                double sx=b.start[j]-a.start[i],sz=b.start[j+2]-a.start[i+2];
                if(x>r && sx>r || x< -r && sx< -r || z>r && sz>r || z< -r && sz< -r) continue;
                double wa=(typeA==0?.31:1)*Math.min(1,i/12.),wb=(typeB==1?1:1.45)*Math.min(1,j/9.);
                if(a.continuous && b.continuous && hit.spheres(sx,sy,sz,x,y,z,r)) {
                    double push=hit.push/(wa+wb);
                    a.barrier(i,-hit.nx,-hit.ny,-hit.nz,push*wa);
                    b.barrier(j,hit.nx,hit.ny,hit.nz,push*wb);
                    sweptPairs++; contacts++; continue;
                }
                if(d2>=r*r) continue;
                // 同点时选取稳定法线，不向随机方向抖动。重尾较难推动，但同样接受反作用力。
                double d=Math.sqrt(d2);
                if(d<unit*1e-8) { x=1; y=z=0; } else { x/=d; y/=d; z/=d; }
                double force=k*.28*(r-d)/(wa+wb);
                add(a,i,x,y,z,-wa*force); add(b,j,x,y,z,wb*force); contacts++;
            }
        }
    }
    // 相邻行使用当前动画的横向间距而不是固定宽度，允许褶皱，抑制拉伸和错位。
    private static void seam(SpringChain a,SpringChain b,double k) {
        double[] p=a.position,q=b.position;
        for(int j=3;j<Math.min(p.length,q.length);j+=3) {
            double x=q[j]-p[j],y=q[j+1]-p[j+1],z=q[j+2]-p[j+2];
            double u=b.guide[j]-a.guide[j],v=b.guide[j+1]-a.guide[j+1],w=b.guide[j+2]-a.guide[j+2];
            double dist=Math.sqrt(x*x+y*y+z*z),rest=Math.sqrt(u*u+v*v+w*w);
            double t=Math.clamp(1-rest/Math.max(1e-10,dist),-.35,1);
            x=x*t+.18*(x-u); y=y*t+.18*(y-v); z=z*t+.18*(z-w);
            add(a,j,x,y,z,.19*k); add(b,j,x,y,z,-.19*k);
        }
    }
    private void remember(int step) {
        for(int i=0;i<2;i++) if(chains[i].active) {
            double[] p=chains[i].position;
            if(track[i]==null) track[i]=new double[p.length*(MAX_STEPS+1)];
            System.arraycopy(p,0,track[i],step*p.length,p.length);
        }
    }
    // 外毛端点插值只描述首尾，补回尾骨在同一帧内折返的路径。
    float tailCurve(int component,float u) {
        if(trackSteps==0 || u>=1 || !chains[0].continuous) return 0;
        double[] p=track[0]; int len=chains[0].position.length;
        float q=u*trackSteps; int step=Math.min((int)q,trackSteps-1),i=step*len+component;
        double straight=p[component]+u*(p[trackSteps*len+component]-p[component]);
        return (float)(p[i]+(q-step)*(p[i+len]-p[i])-straight);
    }
    private int band(double y) { return Math.clamp((int)((y-bottom)*perUnit),0,63); }
    void slice(int step,int steps,double unit) {
        Arrays.fill(bands,0);
        if(trackSteps==0 || steps%trackSteps!=0) return;
        // 衣片高速折叠时一段骨骼路径可细分成若干步，但不能跳过原路径的转折点。
        int pieces=steps/trackSteps,index=(step-1)%pieces;
        double t0=(double)index/pieces,t1=(double)(index+1)/pieces;
        step=(step-1)/pieces+1;
        bottom=Double.POSITIVE_INFINITY; perUnit=20/unit;
        for(int i=0;i<2;i++) if(chains[i].active && chains[i].continuous) {
            double[] p=track[i]; int len=chains[i].position.length;
            for(int j=(step-1)*len+4;j<step*len;j+=3) bottom=Math.min(bottom,Math.min(p[j],p[j+len]));
        }
        bottom-=.16*unit;
        int n=0;
        for(int i=0;i<2;i++) if(chains[i].active && chains[i].continuous) {
            double[] p=track[i]; int len=chains[i].position.length;
            for(int j=3;j<len && n<40;j+=3,n++) {
                int a=(step-1)*len+j,b=a+len;
                double r=unit*(radius(i,j,len)*.88+.008);
                for(int l=0;l<3;l++) {
                    double delta=p[b+l]-p[a+l];
                    spheres[n*7+l]=p[a+l]+t0*delta; spheres[n*7+3+l]=p[a+l]+t1*delta;
                }
                spheres[n*7+6]=r;
                int max=band(Math.max(p[a+1],p[b+1])+r);
                for(int k=band(Math.min(p[a+1],p[b+1])-r);k<=max;k++) bands[k]|=1L<<n;
            }
        }
    }
    // 以高度带筛掉无关的尾节和发束。顶点运动跨带时检查途经的所有带。
    void brush(float[] from,float[] to,int j,double mobility) {
        int a=band(Math.min(from[j+1],to[j+1])),b=band(Math.max(from[j+1],to[j+1]));
        long mask=bands[a]; for(int k=a+1;k<=b;k++) mask|=bands[k];
        double dx=0,dy=0,dz=0,best=0;
        while(mask!=0) {
            int i=7*Long.numberOfTrailingZeros(mask); mask&=mask-1;
            double r=spheres[i+6],x=from[j]-spheres[i],X=to[j]-spheres[i+3];
            if(x>r && X>r || x< -r && X< -r) continue;
            double z=from[j+2]-spheres[i+2],Z=to[j+2]-spheres[i+5];
            if(z>r && Z>r || z< -r && Z< -r) continue;
            double y=from[j+1]-spheres[i+1],Y=to[j+1]-spheres[i+4];
            if(hit.spheres(x,y,z,X,Y,Z,r)) {
                if(hit.push>best) { best=hit.push; dx=hit.nx; dy=hit.ny; dz=hit.nz; }
            } else {
                double d=Math.sqrt(X*X+Y*Y+Z*Z),push=.32*mobility*(r-d);
                if(push>best && d>1e-9) { best=push; dx=X/d; dy=Y/d; dz=Z/d; }
            }
        }
        to[j]+=dx*best; to[j+1]+=dy*best; to[j+2]+=dz*best;
    }
    // 细网格只补偿动画皮肤以外的接触，不再重复给主骨链加冲量。
    void surface(float[] from,float[] to,int j,double r) {
        if(used==0) return;
        double sx=cos*from[j]+sin*from[j+2],sy=from[j+1],sz=cos*from[j+2]-sin*from[j];
        double x=cos*to[j]+sin*to[j+2],y=to[j+1],z=cos*to[j+2]-sin*to[j];
        double earliest=2,dx=0,dy=0,dz=0;
        for(int i=0;i<used;i+=6) {
            if(Math.min(y,sy)-r>=walls[i+4] || Math.max(y,sy)+r<=walls[i+1]) continue;
            if(hit.box(sx,sy,sz,x,y,z,r,walls,i) && hit.time<earliest) {
                earliest=hit.time; dx=hit.nx*hit.push; dy=hit.ny*hit.push; dz=hit.nz*hit.push;
            } else if(earliest>1) {
                double a=x-Math.clamp(x,walls[i],walls[i+3]),b=y-Math.clamp(y,walls[i+1],walls[i+4]),c=z-Math.clamp(z,walls[i+2],walls[i+5]);
                double d=a*a+b*b+c*c;
                if(d>1e-18 && d<r*r) { double k=r/Math.sqrt(d)-1; dx=a*k; dy=b*k; dz=c*k; }
            }
        }
        to[j]+=cos*dx-sin*dz; to[j+1]+=dy; to[j+2]+=cos*dz+sin*dx;
    }
    private void blocks(SpringChain c,int type,double unit,double k) {
        double[] p=c.position;
        for(int j=3;j<p.length;j+=3) {
            double x=cos*p[j]+sin*p[j+2],y=p[j+1],z=cos*p[j+2]-sin*p[j];
            double r=unit*radius(type,j,p.length);
            double sx=cos*c.start[j]+sin*c.start[j+2],sy=c.start[j+1],sz=cos*c.start[j+2]-sin*c.start[j];
            for(int i=0;i<used;i+=6) {
                if(c.continuous && hit.box(sx,sy,sz,x,y,z,r,walls,i)) {
                    c.barrier(j,cos*hit.nx-sin*hit.nz,hit.ny,cos*hit.nz+sin*hit.nx,hit.push);
                    sweptWalls++; continue;
                }
                if(y+r<=walls[i+1] || y-r>=walls[i+4] || x+r<=walls[i] || x-r>=walls[i+3] || z+r<=walls[i+2] || z-r>=walls[i+5]) continue;
                double dx=x-Math.clamp(x,walls[i],walls[i+3]),dy=y-Math.clamp(y,walls[i+1],walls[i+4]),dz=z-Math.clamp(z,walls[i+2],walls[i+5]);
                double d=Math.sqrt(dx*dx+dy*dy+dz*dz);
                if(d>=r) continue;
                if(d<1e-10) {
                    // 若采样点已进入实体，沿最近的面退出。
                    double ex=x-walls[i]<walls[i+3]-x?walls[i]-x:walls[i+3]-x;
                    double ey=y-walls[i+1]<walls[i+4]-y?walls[i+1]-y:walls[i+4]-y;
                    double ez=z-walls[i+2]<walls[i+5]-z?walls[i+2]-z:walls[i+5]-z;
                    double min=Math.min(Math.abs(ex),Math.min(Math.abs(ey),Math.abs(ez)));
                    if(min==Math.abs(ey)) dy=y-walls[i+1]<walls[i+4]-y?-1:1;
                    else if(min==Math.abs(ex)) dx=x-walls[i]<walls[i+3]-x?-1:1;
                    else dz=z-walls[i+2]<walls[i+5]-z?-1:1;
                    d=-min;
                } else { dx/=d; dy/=d; dz/=d; }
                add(c,j,cos*dx-sin*dz,dy,cos*dz+sin*dx,.65*k*(r-d));
            }
        }
    }
}
