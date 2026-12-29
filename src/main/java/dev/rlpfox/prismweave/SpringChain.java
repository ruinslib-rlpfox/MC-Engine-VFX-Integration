package dev.rlpfox.prismweave;

import java.util.Arrays;

/** 模型空间二次运动。输入是当前动画的位置，不用上一帧的物理解算结果作目标。 */
final class SpringChain {
    final double[] target;
    final double[] position,guide,correction,start;
    private final double[] planes;
    private final SweepContact sweep=new SweepContact();
    private final double[] startBody=new double[4*7];
    boolean continuous;
    int bodyHits;
    private final double[] previous,velocity;
    private final boolean hair;
    boolean cloth,active=true,stitched;
    private double reach;
    private boolean advancing;
    private double time=Double.NaN;
    double windX,windZ;
    EclipseDomain.Tide tide;
    private final double[] body=new double[4*7],lastBody=body.clone(),sample=body.clone();
    private int bodies,prior;
    private static double clamp(double a) { return Math.max(0,Math.min(1,a)); }
    void clearBody() { bodies=0; }
    void capsule(double x,double y,double z,double bx,double by,double bz,double radius) {
        if(!(radius>0) || bodies>=body.length) return;
        int i=bodies; bodies+=7;
        body[i]=x; body[i+1]=y; body[i+2]=z;
        body[i+3]=bx-x; body[i+4]=by-y; body[i+5]=bz-z; body[i+6]=radius;
    }
    // 外毛的碰撞半径不含中心链预留的毛层。只压回接近身体的一侧。
    void comb(float[] anchors,float[] offsets,int j,double unit) {
        for(int i=0;i<bodies;i+=7) {
            double x=anchors[j]+offsets[j]-body[i],y=anchors[j+1]+offsets[j+1]-body[i+1],z=anchors[j+2]+offsets[j+2]-body[i+2];
            double a=body[i+3],b=body[i+4],c=body[i+5];
            double t=clamp((x*a+y*b+z*c)/Math.max(1e-20,a*a+b*b+c*c));
            x-=t*a; y-=t*b; z-=t*c;
            double d=norm(x,y,z),r=body[i+6]-.036*unit;
            if(d>=r || d<1e-9) continue;
            double k=Math.min(.019*unit,r-d)/d;
            offsets[j]+=x*k; offsets[j+1]+=y*k; offsets[j+2]+=z*k;
        }
    }
    private void rememberBody() {
        prior=bodies; System.arraycopy(body,0,lastBody,0,bodies);
    }
    // 高速接触不走普通外力的 0.012 限幅，记录最深的阻挡面。保留沿表面滑动的分量。
    void barrier(int j,double nx,double ny,double nz,double push) {
        barrier(j,nx,ny,nz,push,position[j],position[j+1],position[j+2]);
    }
    private void barrier(int j,double nx,double ny,double nz,double push,double x,double y,double z) {
        int i=j/3*5;
        if(push<=planes[i]) return;
        planes[i]=push; planes[i+1]=nx; planes[i+2]=ny; planes[i+3]=nz;
        planes[i+4]=nx*x+ny*y+nz*z+push;
    }
    // 胶囊轴上离预测点最近的点作球心，在父骨的定长球面上沿最短弧滑出。
    // 根部从身体里长出，前三节渐进加厚。接触处优先避让，骨长永远不变。
    private void avoid(int j,double len,double x,double y,double z,double h) {
        int p=j-3;
        double px=position[p],py=position[p+1],pz=position[p+2];
        double taper=Math.min(1,.38+j*.069);
        if(continuous && prior==bodies) for(int i=0;i<bodies;i+=7) {
            double r=taper*Math.min(sample[i+6],startBody[i+6]);
            if(sweep.capsule(start[j],start[j+1],start[j+2],px+x,py+y,pz+z,startBody,sample,i,r)) {
                barrier(j,sweep.nx,sweep.ny,sweep.nz,sweep.push,px+x,py+y,pz+z); bodyHits++;
            }
        }
        int q=j/3*5;
        if(planes[q]>0 && len>1e-10) {
            double a=planes[q+1],b=planes[q+2],c=planes[q+3];
            double dot=a*x+b*y+c*z,along=planes[q+4]-a*px-b*py-c*pz;
            if(along>dot) {
                // 固定根和障碍位置冲突时仍保留原骨方向，不以拉长或反折换取无穿插。
                double gx=(guide[j]-guide[p])/len,gy=(guide[j+1]-guide[p+1])/len,gz=(guide[j+2]-guide[p+2])/len;
                double dn=Math.clamp(a*gx+b*gy+c*gz,-1,1);
                along=Math.min(along,len*(dn>.6?1:.6*dn+.8*Math.sqrt(1-dn*dn)));
                double tx=x-a*dot,ty=y-b*dot,tz=z-c*dot;
                if(norm(tx,ty,tz)<1e-8*len) { tx=gx-a*dn; ty=gy-b*dn; tz=gz-c*dn; }
                double tangent=norm(tx,ty,tz);
                if(tangent>1e-12 && along>dot) {
                    double k=Math.sqrt(Math.max(0,len*len-along*along))/tangent;
                    double X=a*along+tx*k,Y=b*along+ty*k,Z=c*along+tz*k;
                    if(gx*X+gy*Y+gz*Z>=len*.59) { x=X; y=Y; z=Z; }
                }
            }
        }
        for(int pass=0;len>1e-10 && pass<3;pass++) {
            boolean moved=false;
            for(int i=0;i<bodies;i+=7) {
                double a=sample[i+3],b=sample[i+4],c=sample[i+5];
                double dx=px-sample[i],dy=py-sample[i+1],dz=pz-sample[i+2];
                double u=clamp(((dx+x)*a+(dy+y)*b+(dz+z)*c)/Math.max(1e-20,a*a+b*b+c*c));
                dx-=u*a; dy-=u*b; dz-=u*c;
                // 额外留出半段弦高，防止相邻端点都在外面而段中部擦进身体。
                double r=sample[i+6]*taper;
                r+=Math.min(.12*r,len*len/(8*r));
                if((x+dx)*(x+dx)+(y+dy)*(y+dy)+(z+dz)*(z+dz)>=r*r) continue;
                double d=norm(dx,dy,dz);
                if(d<1e-10) continue;
                dx/=d; dy/=d; dz/=d;
                double along=Math.min(len,(r*r-d*d-len*len)/(2*d));
                double dot=x*dx+y*dy+z*dz;
                if(dot>=along-1e-10) continue;
                double tx=x-dot*dx,ty=y-dot*dy,tz=z-dot*dz;
                if(norm(tx,ty,tz)<1e-8*len) {
                    if(Math.abs(dy)<.9) { tx=dz; ty=0; tz=-dx; }
                    else { tx=0; ty=-dz; tz=dy; }
                }
                double k=Math.sqrt(Math.max(0,len*len-along*along))/norm(tx,ty,tz);
                x=dx*along+tx*k; y=dy*along+ty*k; z=dz*along+tz*k; moved=true;
            }
            if(!moved) break;
        }
        project(j,px+x,h); project(j+1,py+y,h); project(j+2,pz+z,h);
    }

    SpringChain(int count,boolean hair) {
        this.hair=hair;
        target=new double[3*count]; previous=target.clone(); position=target.clone();
        velocity=target.clone(); guide=target.clone(); correction=target.clone(); start=target.clone();
        planes=new double[count*5];
    }
    void reset() { time=Double.NaN; }
    private static double ease(double t) { t=clamp(t); return t*t*(3-2*t); }
    // 在模型空间绕竖轴依次带动每节，而不是给尾尖加位移。原动作的上下起伏、骨长和根位置不变。
    void whip(double strike,double turn) {
        if(!Double.isFinite(strike) && Math.abs(turn)<1e-5) return;
        double px=target[0],pz=target[2];
        for(int j=3;j<target.length;j+=3) {
            double f=(double)j/(target.length-3),angle=-.052*turn*f;
            if(Double.isFinite(strike)) {
                double t=strike-.105*f;
                // 慢蓄力、快速反扫、两次衰减回摆；波峰落在尾梢的时间比尾根晚约一成秒。
                double swing=-.76*ease((t+.54)/.43)+1.84*ease((t+.09)/.17)
                    -1.39*ease((t-.08)/.29)+.42*ease((t-.37)/.24)-.11*ease((t-.61)/.26);
                angle+=(.19+.85*ease(1.45*f))*swing;
            }
            double dx=target[j]-px,dz=target[j+2]-pz,c=Math.cos(angle),s=Math.sin(angle);
            px=target[j]; pz=target[j+2];
            target[j]=target[j-3]+c*dx+s*dz;
            target[j+2]=target[j-1]+c*dz-s*dx;
        }
    }
    int sweepSteps(double unit) {
        if(!advancing) return 1;
        double distance=0;
        for(int j=3;j<target.length;j+=3) {
            double x=target[j]-previous[j],y=target[j+1]-previous[j+1],z=target[j+2]-previous[j+2];
            distance=Math.max(distance,x*x+y*y+z*z);
        }
        return (int)Math.ceil(Math.sqrt(distance)/(.052*unit));
    }
    private static double norm(double x,double y,double z) { return Math.sqrt(x*x+y*y+z*z); }
    private static double length(double[] a,int j) { return norm(a[j]-a[j-3],a[j+1]-a[j-2],a[j+2]-a[j-1]); }
    private double[] snap(double now) {
        continuous=false; Arrays.fill(planes,0);
        time=now;
        System.arraycopy(target,0,previous,0,target.length);
        System.arraycopy(target,0,position,0,target.length);
        System.arraycopy(target,0,guide,0,target.length);
        rememberBody();
        if(bodies>0) {
            System.arraycopy(body,0,sample,0,bodies);
            for(int j=3;j<target.length;j+=3) avoid(j,length(target,j),target[j]-target[j-3],target[j+1]-target[j-2],target[j+2]-target[j-1],1);
        }
        Arrays.fill(velocity,0);
        return position;
    }
    boolean unchanged(double now) { return now==time && Arrays.equals(previous,target); }
    double[] solve(double now) {
        if(unchanged(now)) return position;
        double dt=now-time;
        prepare(now);
        if(!advancing) return position;
        int steps=Math.max(1,(int)Math.ceil(dt*120-1e-9));
        for(int i=1;i<=steps;i++) predict(now,dt/steps,(double)i/steps);
        finish(now);
        return position;
    }
    void prepare(double now) {
        advancing=false; bodyHits=0;
        double dt=now-time;
        if(!(dt>=1e-7 && dt<=.11)) { snap(now); return; }
        reach=0;
        // 快速甩尾时末端单帧能扫过整条链长，不能误判成瞬移。用固定根和总长判跳切。
        double former=0;
        for(int j=3;j<target.length;j+=3) { reach+=length(target,j); former+=length(previous,j); }
        if(!(reach>1e-7 && former>.5*reach && former<2*reach) ||
           norm(target[0]-previous[0],target[1]-previous[1],target[2]-previous[2])>=reach*.65) { snap(now); return; }
        advancing=true;
    }
    void predict(double now,double h,double u) {
        continuous=advancing;
        System.arraycopy(position,0,start,0,start.length);
        Arrays.fill(planes,0);
        if(!advancing) return;
        if(prior==bodies) System.arraycopy(sample,0,startBody,0,bodies);
        if(u==1) System.arraycopy(target,0,guide,0,target.length);
        else {
            for(int k=0;k<3;k++) guide[k]=previous[k]+u*(target[k]-previous[k]);
            // 沿弧线插值关节方向。直接插值端点会让高速转身的中间帧缩短甚至变成零长。
            for(int j=3;j<guide.length;j+=3) {
                double a=length(previous,j),b=length(target,j),len=a+u*(b-a);
                if(Math.min(a,b)<1e-12) { advancing=false; snap(now); return; }
                double x=(previous[j]-previous[j-3])/a,y=(previous[j+1]-previous[j-2])/a,z=(previous[j+2]-previous[j-1])/a;
                double X=(target[j]-target[j-3])/b,Y=(target[j+1]-target[j-2])/b,Z=(target[j+2]-target[j-1])/b;
                double dot=Math.clamp(x*X+y*Y+z*Z,-1,1);
                if(dot<.98) {
                    double angle=Math.acos(dot)*u;
                    X-=dot*x; Y-=dot*y; Z-=dot*z;
                    if(norm(X,Y,Z)<1e-9) {
                        if(Math.abs(y)<.9) { X=z; Y=0; Z=-x; } else { X=0; Y=-z; Z=y; }
                    }
                    double c=Math.cos(angle),s=Math.sin(angle)/norm(X,Y,Z);
                    x=c*x+s*X; y=c*y+s*Y; z=c*z+s*Z;
                } else {
                    x+=u*(X-x); y+=u*(Y-y); z+=u*(Z-z); len/=norm(x,y,z);
                }
                guide[j]=guide[j-3]+len*x; guide[j+1]=guide[j-2]+len*y; guide[j+2]=guide[j-1]+len*z;
            }
        }
        for(int i=0;i<bodies;i++) sample[i]=prior==bodies?lastBody[i]+u*(body[i]-lastBody[i]):body[i];
        System.arraycopy(guide,0,position,0,3);
        for(int j=3;j<guide.length;j+=3) {
            double len=length(guide,j);
            if(!(len>reach*1e-6)) { advancing=false; snap(now); return; }
            double f=(double)j/(guide.length-3);
            // 弹簧靠近根部更硬；隐式阻尼使低帧率时仍能收敛。根固定，逐段投影回原骨长。
            double w=(cloth?35:hair?39:32)-16*f,drag=cloth?.9:hair?.82:.64;
            double inv=1/(1+2*drag*w*h+w*w*h*h);
            int p=j-3;
            for(int k=j;k<j+3;k++) velocity[k]=(velocity[k]+w*w*h*(guide[k]-position[k]))*inv;
            if(hair) {
                double load=w*w*h*inv*reach*f*f;
                velocity[j]+=windX*load; velocity[j+2]+=windZ*load;
            }
            if(tide!=null) tide.accelerate(position,velocity,j,w*w*h*inv*reach*f*f*(cloth?.77:hair?1:.36));
            double x=position[j]+h*velocity[j]-position[p];
            double y=position[j+1]+h*velocity[j+1]-position[p+1];
            double z=position[j+2]+h*velocity[j+2]-position[p+2];
            constrain(j,len,x,y,z,(hair?.055:.09)+(hair?.18:.37)*f,h);
        }
    }
    // 用动画方向的切平面限制摆角；即使预测点或墙面推到了关节背面也不会翻折。
    private void constrain(int j,double len,double x,double y,double z,double limit,double h) {
        int p=j-3;
        if(len<1e-12) { avoid(j,0,0,0,0,h); return; }
        double ax=(guide[j]-guide[p])/len,ay=(guide[j+1]-guide[p+1])/len,az=(guide[j+2]-guide[p+2])/len;
        double dot=x*ax+y*ay+z*az;
        x-=ax*dot; y-=ay*dot; z-=az*dot;
        double factor=Math.min(1/Math.max(.4*len,dot),limit/Math.max(1e-15,norm(x,y,z)));
        x=ax+x*factor; y=ay+y*factor; z=az+z*factor;
        double scale=len/norm(x,y,z);
        avoid(j,len,x*scale,y*scale,z*scale,h);
    }
    void finish(double now) {
        rememberBody();
        System.arraycopy(target,0,previous,0,target.length);
        time=now;
    }
    // 同时收齐所有接触后才改位置。先限制外力，再从固定根向下恢复骨长和身体避让。
    void resolve(double h,double unit) {
        boolean moved=false;
        for(int j=3;j<position.length;j+=3) {
            double dx=correction[j],dy=correction[j+1],dz=correction[j+2];
            double amount=norm(dx,dy,dz);
            moved|=amount>unit*1e-9 || planes[j/3*5]>0;
            if(!moved) continue;
            int p=j-3;
            double len=length(guide,j);
            double k=Math.min(1,unit*.012/Math.max(1e-15,amount));
            double x=position[j]-position[p]+k*dx,y=position[j+1]-position[p+1]+k*dy,z=position[j+2]-position[p+2]+k*dz;
            double vx=velocity[j],vy=velocity[j+1],vz=velocity[j+2];
            constrain(j,len,x,y,z,.85,h);
            // 接触速度只传递一部分，防止挤压时把整条链弹飞。
            velocity[j]=advancing?vx+.34*velocity[j]:0;
            velocity[j+1]=advancing?vy+.34*velocity[j+1]:0;
            velocity[j+2]=advancing?vz+.34*velocity[j+2]:0;
        }
    }
    private void project(int k,double value,double h) {
        velocity[k]=(value-position[k])/h;
        position[k]=value;
    }
}
