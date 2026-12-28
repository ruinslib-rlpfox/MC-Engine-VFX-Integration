package dev.rlpfox.prismweave;

import java.nio.ByteBuffer;

/** 只读已经提交的挂点。时间以动画秒计，位置以世界格计；不依赖渲染设备。 */
final class TrailFlow {
    record V(double x,double y,double z) {
        V sub(V b) { return new V(x-b.x,y-b.y,z-b.z); }
        V add(V b) { return new V(x+b.x,y+b.y,z+b.z); }
        V mul(double k) { return new V(x*k,y*k,z*k); }
        double dot(V b) { return x*b.x+y*b.y+z*b.z; }
        double square() { return dot(this); }
        V lerp(V b,double u) { return new V(x+(b.x-x)*u,y+(b.y-y)*u,z+(b.z-z)*u); }
    }
    record Span(V root,V tip) {
        V guide() { return root.lerp(tip,.84); }
        V axis() { return tip.sub(root); }
        boolean valid() { double a=axis().square(); return a>=1e-8 && a<=16; }
        Span lerp(Span b,double u) { return new Span(root.lerp(b.root,u),tip.lerp(b.tip,u)); }
    }
    interface Anchor { Span span(); }
    record Pulse(V origin,double time,float power) {}
    record Motion(double speed,double turn,float energy,Pulse pulse) {
        String label() {
            if(speed<.08) return "静止";
            if(turn>.28) return "转向";
            return energy>.65?"快扫":"轻摆";
        }
        double lifetime(double cap) { return cap*(.46+.54*energy); }
    }
    static final Motion REST=new Motion(0,0,0,null);
    private static final double WINDOW=.085;
    private static Span at(PoseHistory<? extends Anchor> h,double time) {
        var pair=h.at(time);
        return pair==null?null:pair.older().state().span().lerp(pair.newer().state().span(),pair.mix());
    }
    // 在两个等时窗口上比较方向。不同刷新率下不把一帧的位移直接当作速度。
    static Motion analyze(PoseHistory<? extends Anchor> h,Motion previous) {
        return analyze(h,previous,false);
    }
    static Motion analyze(PoseHistory<? extends Anchor> h,Motion previous,boolean domain) {
        if(h.size()<2) return REST;
        double now=h.back(0).time(),dt=Math.min(WINDOW,now-h.back(h.size()-1).time());
        Span head=h.back(0).state().span(),mid=at(h,now-dt),past=at(h,now-2*WINDOW);
        if(dt<.005 || !head.valid() || mid==null) return REST;
        V v=head.guide().sub(mid.guide()).mul(1/dt);
        double speed=Math.sqrt(v.square()),old=0,turn=0;
        if(past!=null) {
            V u=mid.guide().sub(past.guide()).mul(1/WINDOW);
            old=Math.sqrt(u.square());
            if(old>.08 && speed>.08) turn=Math.clamp(1-u.dot(v)/(old*speed),0,2);
        }
        double pace=Math.max(speed,.72*old);
        float energy=(float)Math.clamp((pace-.04)/(1.16+pace)*1.35,0,1);
        Pulse event=previous.pulse;
        if(event!=null && (now<event.time || now-event.time>=.54)) event=null;
        // 神域用约 35° 的转向捕捉弹簧平滑后的甩尾；旧模式仍用约 44°。
        double threshold=domain?.18:.28;
        boolean accent=old>.48 && (turn>threshold || speed<old*.46);
        if(accent && event==null && (previous.turn<=threshold || previous.speed>=old*.46 && speed<old*.46))
            event=new Pulse(mid.tip,now,Math.max(.42f,energy));
        return new Motion(speed,turn,energy,event);
    }

    // 各坐标独立限制切向量。到达极值时切线为零，避免越过骨骼折返点。
    private static double tangent(double a,double b,double c,double before,double after) {
        double x=(b-a)/before,y=(c-b)/after;
        return x*y<=0?0:2*x*y/(x+y);
    }
    private static double cubic(double a,double b,double c,double d,double left,double dt,double right,double u) {
        double m=tangent(a,b,c,left,dt)*dt,n=tangent(b,c,d,dt,right)*dt;
        return b+u*(m+u*(3*(c-b)-2*m-n+u*(2*(b-c)+m+n)));
    }
    private static V curve(V a,V b,V c,V d,double l,double t,double r,double u) {
        return new V(cubic(a.x,b.x,c.x,d.x,l,t,r,u),cubic(a.y,b.y,c.y,d.y,l,t,r,u),cubic(a.z,b.z,c.z,d.z,l,t,r,u));
    }
    private static Span smooth(PoseHistory<? extends Anchor> h,int i,double u) {
        var b=h.back(i-1); var c=h.back(i);
        var a=i>1?h.back(i-2):b; var d=i+1<h.size()?h.back(i+1):c;
        double l=Math.max(1e-6,a.time()-b.time()),t=b.time()-c.time(),r=Math.max(1e-6,c.time()-d.time());
        Span p=a.state().span(),q=b.state().span(),s=c.state().span(),v=d.state().span();
        return new Span(curve(p.root,q.root,s.root,v.root,l,t,r,u),curve(p.tip,q.tip,s.tip,v.tip,l,t,r,u));
    }

    static final int STRIDE=9*4;
    // 每个间隔最多三段，另留一轮月和最多十二颗星；两槽串行复用同一块暂存区。
    static final int CAPACITY=STRIDE*6*(3*(PoseHistory.ROWS-1)+13);
    static void vertex(ByteBuffer out,V p,float x,float y,float energy,float phase,int kind,float size) {
        out.putFloat((float)p.x).putFloat((float)p.y).putFloat((float)p.z);
        out.putFloat(x).putFloat(y).putFloat(energy).putFloat(phase).putFloat(kind).putFloat(size);
    }
    private static final int[] CORNERS={-1,-1,1,-1,1,1,1,1,-1,1,-1,-1};
    static void sprite(ByteBuffer out,V p,float energy,float phase,int kind,float size) {
        for(int i=0;i<CORNERS.length;i+=2) vertex(out,p,CORNERS[i],CORNERS[i+1],energy,phase,kind,size);
    }
    private static Span taper(Span span,V eye,float age,float energy) {
        double width=(.56+.44*energy)*(1-.88*age*age);
        V tip=span.tip.sub(eye);
        return new Span(tip.lerp(span.root.sub(eye),width),tip);
    }
    static int mesh(ByteBuffer out,PoseHistory<? extends Anchor> h,Motion motion,V eye,double cap,boolean eclipse,boolean low) {
        return mesh(out,h,motion,eye,cap,eclipse,low,1);
    }
    static int mesh(ByteBuffer out,PoseHistory<? extends Anchor> h,Motion motion,V eye,double cap,boolean eclipse,boolean low,float light) {
        out.clear();
        if(h.size()<2 || light<=0) return 0;
        double now=h.back(0).time(),life=motion.lifetime(cap);
        float phase=(float)((now%4)*Math.PI*.5),power=(.18f+.82f*motion.energy)*light;
        int style=eclipse?1:0,segments=0;
        double extent=0;
        for(int i=1;i<h.size();i++) {
            var next=h.back(i-1); var prev=h.back(i);
            double dt=next.time()-prev.time(),age=(now-next.time())/life;
            Span from=next.state().span(),to=prev.state().span();
            if(age>=1 || dt<=0 || dt>.11 || !from.valid() || !to.valid() || from.axis().dot(to.axis())<=0) break;
            double travel=from.tip.sub(to.tip).square()+from.root.sub(to.root).square();
            if(travel>4.5) break;
            double end=Math.min(1,(1-age)*life/dt);
            extent=now-next.time()+dt*end;
            if(travel<1e-10) continue;
            int steps=low?1:dt>.028 || travel>.032?3:2;
            float a=(float)age;
            Span left=taper(from,eye,a,power);
            for(int j=1;j<=steps;j++) {
                double u=end*j/steps;
                float b=(float)Math.min(1,age+dt*u/life);
                Span section=u>=1?to:low?from.lerp(to,u):smooth(h,i,u);
                Span right=taper(section,eye,b,power);
                vertex(out,left.root,0,a,power,phase,style,0); vertex(out,left.tip,1,a,power,phase,style,0);
                vertex(out,right.tip,1,b,power,phase,style,0); vertex(out,right.tip,1,b,power,phase,style,0);
                vertex(out,right.root,0,b,power,phase,style,0); vertex(out,left.root,0,a,power,phase,style,0);
                segments++; left=right; a=b;
            }
        }
        power=motion.energy*light;
        if(eclipse && !low && segments>0 && power>.01f) {
            sprite(out,h.back(0).state().span().tip.sub(eye),power,phase,3,.117f+.061f*power);
            // 以固定动画时间发射，星点留在当时的世界位置，不随本帧的尾尖滑动。
            long tick=(long)Math.floor(now*32);
            for(int i=0;i<12;i++) {
                double birth=(tick-i)/32.0,age=(now-birth)/life;
                if(now-birth>extent || age>=1) break;
                Span s=at(h,birth); if(s==null) continue;
                double seed=(tick-i)*2.39996323;
                V point=s.root.lerp(s.tip,.94+.28*Math.cos(seed)).sub(eye)
                    .add(new V(.14*Math.sin(seed),.19+.12*Math.cos(3*seed),.13*Math.cos(seed)).mul(age));
                float glow=(float)(power*Math.min(1,age*12)*(1-age));
                sprite(out,point,glow,phase+(float)(seed%6.2831853),2,(float)(.045+.033*Math.sin(seed)*Math.sin(seed)));
            }
        }
        return segments;
    }
}
