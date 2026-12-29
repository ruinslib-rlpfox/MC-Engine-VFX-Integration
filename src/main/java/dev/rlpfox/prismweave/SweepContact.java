package dev.rlpfox.prismweave;

/** 单个物理步内的首次进入。法线朝外，push 是终点退回接触切平面需要的距离。 */
final class SweepContact {
    double time,nx,ny,nz,push;
    private final double[] cuts=new double[8];

    // 相对运动的两球。起点已重叠时交给静态解算，不能阻止分离。
    boolean spheres(double x,double y,double z,double X,double Y,double Z,double r) {
        double a=X-x,b=Y-y,c=Z-z;
        double d=x*x+y*y+z*z-r*r,v=a*a+b*b+c*c,k=x*a+y*b+z*c;
        if(d< -1e-10*r*r || k>=0 || v<1e-24) return false;
        double disc=k*k-v*d;
        if(disc<=0) return false;
        double t=Math.max(0,d)/(-k+Math.sqrt(disc));
        if(t>=1) return false;
        time=t; nx=(x+t*a)/r; ny=(y+t*b)/r; nz=(z+t*c)/r;
        push=-(1-t)*(nx*a+ny*b+nz*c);
        return push>r*1e-9;
    }
    private int cut(int n,double t) {
        if(t>0 && t<1) {
            int k=n++;
            while(k>0 && cuts[k-1]>t) { cuts[k]=cuts[k-1]; k--; }
            cuts[k]=t;
        }
        return n;
    }
    // 以六个面分割路径，每段点到盒子的距离平方都是二次式。边和角按真实圆角，
    // 不用简单膨胀盒子，否则高速擦过台阶的空角也会被卡住。
    boolean box(double x,double y,double z,double X,double Y,double Z,double r,double[] w,int i) {
        if(Math.max(x,X)+r<=w[i] || Math.min(x,X)-r>=w[i+3] || Math.max(y,Y)+r<=w[i+1] ||
           Math.min(y,Y)-r>=w[i+4] || Math.max(z,Z)+r<=w[i+2] || Math.min(z,Z)-r>=w[i+5]) return false;
        double a=X-x,b=Y-y,c=Z-z;
        cuts[0]=0; int n=1;
        if(a!=0) n=cut(cut(n,(w[i]-x)/a),(w[i+3]-x)/a);
        if(b!=0) n=cut(cut(n,(w[i+1]-y)/b),(w[i+4]-y)/b);
        if(c!=0) n=cut(cut(n,(w[i+2]-z)/c),(w[i+5]-z)/c);
        cuts[n]=1;
        for(int j=0;j<n;j++) {
            double l=cuts[j],h=cuts[j+1]; if(h<=l) continue;
            double u=x+a*l,v=y+b*l,s=z+c*l,U=x+a*h,V=y+b*h,S=z+c*h;
            if(spheres(u-Math.clamp(u,w[i],w[i+3]),v-Math.clamp(v,w[i+1],w[i+4]),s-Math.clamp(s,w[i+2],w[i+5]),
                       U-Math.clamp(U,w[i],w[i+3]),V-Math.clamp(V,w[i+1],w[i+4]),S-Math.clamp(S,w[i+2],w[i+5]),r)) {
                time=l+time*(h-l);
                push=-(1-time)*(nx*a+ny*b+nz*c);
                return push>1e-9*r;
            }
        }
        return false;
    }
    // 运动胶囊：用两端的最大相对速度给出安全步长，允许胶囊轴旋转和长度变化。
    // start/end 格式为起点、轴向量、半径。返回首次碰撞处的轴参数对应的末帧支撑面。
    boolean capsule(double x,double y,double z,double X,double Y,double Z,double[] start,double[] end,int i,double radius) {
        double a=x-start[i],b=y-start[i+1],c=z-start[i+2];
        double vx=X-end[i]-a,vy=Y-end[i+1]-b,vz=Z-end[i+2]-c;
        double u=start[i+3],v=start[i+4],w=start[i+5];
        double du=end[i+3]-u,dv=end[i+4]-v,dw=end[i+5]-w;
        double speed=Math.sqrt(Math.max(vx*vx+vy*vy+vz*vz,(vx-du)*(vx-du)+(vy-dv)*(vy-dv)+(vz-dw)*(vz-dw)));
        if(speed<radius*1e-8) return false;
        double t=0;
        for(int j=0;j<24 && t<1;j++) {
            double dx=a+t*vx,dy=b+t*vy,dz=c+t*vz,ax=u+t*du,ay=v+t*dv,az=w+t*dw;
            double m=Math.clamp((dx*ax+dy*ay+dz*az)/Math.max(1e-24,ax*ax+ay*ay+az*az),0,1);
            dx-=ax*m; dy-=ay*m; dz-=az*m;
            double d=Math.sqrt(dx*dx+dy*dy+dz*dz);
            if(d<=radius*1.000001) {
                if(d<radius*.99999) return false;
                time=t; nx=dx/d; ny=dy/d; nz=dz/d;
                push=-(1-t)*(nx*(vx-m*du)+ny*(vy-m*dv)+nz*(vz-m*dw));
                return push>radius*1e-7;
            }
            t+=(d-radius)/speed;
        }
        return false;
    }
}
