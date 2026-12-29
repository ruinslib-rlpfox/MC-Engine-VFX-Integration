package dev.rlpfox.prismweave;

import java.nio.ByteBuffer;
import static dev.rlpfox.prismweave.TrailFlow.*;

/** 每个槽以入镜为零点，演出时钟与骨骼共用动画秒，不依赖历史帧数。 */
final class EclipseDomain {
    private static final int STEPS=64,STARS=60;
    static final int CAPACITY=(5+2*STEPS+STARS)*6*STRIDE;
    private static final int[] QUAD={-1,-1,1,-1,1,1,1,1,-1,1,-1,-1};
    record Cue(String stage,float age,float open,float charge,float cover,float flash,float spread,float fade,float light) {}
    private static float ease(double t) {
        t=Math.clamp(t,0,1); return (float)(t*t*(3-2*t));
    }
    static Cue cue(double elapsed) {
        double t=Math.max(0,elapsed)%10;
        String stage=t<1.6?"展开":t<4.4?"蓄力":t<6?"月食":t<7.25?"爆发":"消散";
        float open=ease(t/1.6),charge=ease((t-1.6)/2.8);
        float cover=ease((t-4.4)/1.25)*(1-ease((t-6)/.55));
        float flash=ease((t-6)/.16)*(1-ease((t-6.16)/1.09));
        float spread=ease((t-6)/1.25),fade=ease((t-7.25)/2.35);
        return new Cue(stage,(float)t,open,charge,cover,flash,spread,fade,ease(t/.92)*(1-fade));
    }
    // 光池是以模型中心为球心的三维场；月波先快速向外走，尾段逐渐减速。
    static float radius(Cue q) {
        return .85f+2.85f*q.open+2.55f*q.charge+1.75f*ease((q.age-6)/.5);
    }
    // 引力不受光池边界限制，先覆盖近场，月食时达到 12 格，爆发后向外释放再收缩。
    static float field(Cue q) {
        return (2.2f+3.8f*q.open+4*q.charge+2*ease((q.age-4.4)/1.25))*(1-q.fade);
    }
    static float wave(Cue q) {
        float t=Math.clamp((q.age-6)/1.25f,0,1);
        return 7.65f*t*(1.6f-.6f*t);
    }
    // 投影点离光轴越远，前后表面的投影中心差得越多。保守包围所有允许着色的深度。
    static float projected(float radius,float depth,float focal,float offAxis) {
        float front=Math.min(1.25f,radius);
        float near=(radius*focal+front*offAxis)/Math.max(.05f,depth-front);
        float far=radius*(focal+offAxis)/(depth+radius);
        return Math.max(near,far)+2;
    }
    // 每行求一次圆与分块的相交区间，代替逐格求最近点；两端向外保留浮点余量。
    static void mark(int[] tiles,int width,int height,int tile,double x,double y,double radius,int bit) {
        radius+=.01;
        int from=Math.max(0,(int)Math.floor((y-radius)/tile)),to=Math.min(height-1,(int)Math.floor((y+radius)/tile));
        for(int row=from;row<=to;row++) {
            double dy=Math.max(0,Math.max(row*tile-y,y-(row+1)*tile));
            double span=Math.sqrt(Math.max(0,radius*radius-dy*dy));
            int left=Math.max(0,(int)Math.floor((x-span)/tile)),right=Math.min(width-1,(int)Math.floor((x+span)/tile));
            for(int col=left;col<=right;col++) tiles[row*width+col]|=bit;
        }
    }
    static final class Clock {
        private double start=Double.NaN,last;
        private int generation;
        Cue at(double now,int replay) {
            if(!Double.isFinite(start) || now<last-1e-6 || generation!=replay) { start=now; generation=replay; }
            last=now; return cue(now-start);
        }
        void reset() { start=Double.NaN; }
    }
    static float gravity(Cue q) {
        return (.42f*q.charge+.58f*q.cover)*(1-ease((q.age-6)/.22));
    }
    // 衣物与发尾的引力井锚在躯干上方，不追随镜头。爆发的冲量随三维波峰向外传播。
    static final class Tide {
        private double x,y,z,unit,pull,burst,front;
        void set(double x,double y,double z,double unit,Cue q) {
            this.x=x; this.y=y+.43*unit; this.z=z; this.unit=unit;
            pull=gravity(q); burst=q.flash; front=wave(q);
        }
        void accelerate(double[] p,double[] v,int j,double load) {
            if(pull+burst<1e-5) return;
            double dx=(p[j]-x)/unit,dy=(p[j+1]-y)/unit,dz=(p[j+2]-z)/unit;
            double r2=dx*dx+dy*dy+dz*dz,soft=.18+r2;
            double inward=pull/(soft*Math.sqrt(soft));
            double outward=burst*(1-ease(Math.abs(Math.sqrt(r2)-front)/.65))/Math.sqrt(soft);
            double swirl=.135*pull/soft,radial=.38*outward-.12*inward;
            v[j]+=load*(radial*dx+swirl*dz);
            v[j+1]+=load*(Math.max(0,-dy)*.10*inward+.10*outward);
            v[j+2]+=load*(radial*dz-swirl*dx);
        }
    }
    private static float phase(Cue q) { return .47f*q.age+1.6f*q.charge+2.5f*q.spread; }
    // 月盘、引力中心、体积光发射点均由相同的相机相对位置导出。
    static V moon(V c,Cue q) {
        double horizontal=Math.max(.001,Math.hypot(c.x(),c.z()));
        V rear=new V(c.x()/horizontal,0,c.z()/horizontal),right=new V(-rear.z(),0,rear.x());
        return c.add(rear.mul(.58)).add(right.mul(.72)).add(new V(0,.68+.35*q.open+.045*Math.sin(3*phase(q))+.22*q.fade,0));
    }
    // 在每颗星的倾斜轨道平面内积分径向速度和角动量。只生成一次，暂停、倒带和双槽无需重放历史。
    private static final class Paths {
        static final int HZ=120;
        static final float[] samples=bake();
        static final float[] outer=farOrbits();
        // 外圈星尘用相同的引力时钟，但引力前沿到达前只做缓慢漂移。爆发由内向外延迟传递。
        private static float[] farOrbits() {
            var table=new float[3*12*(10*HZ+1)];
            for(int i=0;i<12;i++) {
                double seed=i*2.39996323,r=5.4+5.55*(i/11.),a=seed,vr=0,spin=.46*r;
                for(int k=0;k<=10*HZ;k++) {
                    double t=(double)k/HZ;
                    var q=cue(t);
                    int j=3*(k*12+i);
                    table[j]=(float)(r*Math.cos(a)); table[j+1]=(float)(.89*Math.sin(2*a+seed)-.42);
                    table[j+2]=(float)(r*Math.sin(a));
                    double gain=gravity(q)*ease((field(q)-r)/1.7);
                    double release=ease((t-6)/.23);
                    double b=(t-6-.038*r)/.41;
                    double push=b>0 && b<1?Math.sin(Math.PI*b)*24:0;
                    vr+=((spin*spin/(r*r*r)-gain*105/(r*r+4))*(1-release)+push-1.34*vr)/HZ;
                    r=Math.clamp(r+vr/HZ,1.15,11.7);
                    a+=Math.min(3.2,spin/(r*r)+.28*gain)/HZ;
                }
            }
            return table;
        }
        private static float[] bake() {
            var table=new float[3*STARS*(10*HZ+1)];
            float[] pulls=new float[10*HZ+1];
            for(int i=0;i<pulls.length;i++) pulls[i]=gravity(cue((double)i/HZ));
            for(int i=0;i<STARS;i++) {
                double seed=i*2.39996323,tilt=.18+.74*Math.sin(2.3*seed);
                double r=1.32+.40*Math.cos(7*seed),a=seed,vr=0,momentum=1.08+.15*Math.cos(seed*4);
                for(int k=0;k<=10*HZ;k++) {
                    double age=(double)k/HZ,dt=1./HZ;
                    int j=3*(k*STARS+i);
                    double x=r*Math.cos(a),y=r*Math.sin(a);
                    table[j]=(float)x; table[j+1]=(float)(y*Math.cos(tilt)); table[j+2]=(float)(y*Math.sin(tilt));
                    double pull=pulls[k],soft=r*r+.075;
                    double force=momentum*momentum/(r*r*r)-(1.05+2.75*pull)*r/(soft*Math.sqrt(soft));
                    double release=ease((age-6)/.19);
                    double burst=age>6 && age<6.32?Math.sin(Math.PI*(age-6)/.32):0;
                    vr+=dt*((1-release)*force+burst*(12+4*Math.sin(seed*3))-(1.4-.55*release)*vr);
                    r=Math.max(.23,r+dt*vr);
                    a+=dt*Math.min(8.5,momentum/(r*r));
                }
            }
            return table;
        }
    }
    static V outer(int i,float age) {
        float f=Math.clamp(age,0,10)*Paths.HZ; int tick=Math.min(10*Paths.HZ-1,(int)f);
        float[] p=Paths.outer; int j=3*(tick*12+i),k=j+36;
        return new V(p[j],p[j+1],p[j+2]).lerp(new V(p[k],p[k+1],p[k+2]),f-tick);
    }
    static V offset(int i,float age) {
        float f=Math.clamp(age,0,10)*Paths.HZ; int tick=Math.min(10*Paths.HZ-1,(int)f);
        float[] p=Paths.samples; int j=3*(tick*STARS+i),k=j+3*STARS;
        return new V(p[j],p[j+1],p[j+2]).lerp(new V(p[k],p[k+1],p[k+2]),f-tick);
    }
    private static void disk(ByteBuffer out,V c,double radius,float power,float phase,int kind) {
        for(int i=0;i<QUAD.length;i+=2) {
            int x=QUAD[i],z=QUAD[i+1];
            vertex(out,c.add(new V(x*radius,0,z*radius)),x,z,power,phase,kind,0);
        }
    }
    private static V orbit(V c,double a,double r,double height) {
        return c.add(new V(Math.cos(a)*r,height,Math.sin(a)*r));
    }
    private static void stream(ByteBuffer out,V c,int arm,float phase,float power,Cue q,int steps) {
        V prevIn=null,prevOut=null;
        for(int i=0;i<=steps;i++) {
            double u=(double)i/steps,a=u*(4.1+1.9*q.charge)+arm*Math.PI+phase;
            double radius=(1.46-.48*u+.13*Math.sin(2*a))*(.4+.6*q.open-.26*q.cover+.35*q.flash+.23*q.spread);
            double y=-.91+q.open*((1.2+.67*q.charge)*u+.14*Math.cos(2*a+arm))+.54*q.fade;
            double width=.053+.065*power;
            V in=orbit(c,a,radius-width,y+.062),edge=orbit(c,a,radius+width,y-.062);
            if(i>0) {
                float s=(float)(i-1)/steps,t=(float)u;
                vertex(out,prevIn,0,s,power,phase,5,0); vertex(out,prevOut,1,s,power,phase,5,0);
                vertex(out,edge,1,t,power,phase,5,0); vertex(out,edge,1,t,power,phase,5,0);
                vertex(out,in,0,t,power,phase,5,0); vertex(out,prevIn,0,s,power,phase,5,0);
            }
            prevIn=in; prevOut=edge;
        }
    }
    // 镜头靠近时让光束与几何同步渐隐，不在 1.6 格处整组切断。
    static float proximity(double distance) { return ease((distance-.62)/.86); }
    static void append(ByteBuffer out,V center,V eye,double now,Motion motion,boolean low,Cue q) {
        V c=center.sub(eye);
        double horizontal=Math.hypot(c.x(),c.z());
        float visible=q.light*proximity(Math.sqrt(c.square()));
        if(horizontal<.001 || visible<=0) return;
        float phase=phase(q),energy=motion.energy();
        float power=visible*(.35f+.24f*energy+.32f*q.charge+.52f*q.flash)*(1-.58f*q.cover);
        V rear=new V(c.x()/horizontal,0,c.z()/horizontal),right=new V(-rear.z(),0,rear.x());
        V moon=moon(c,q);
        // 月轮的第四分量单独存遮蔽比例，光环自转由着色器按月相推进。
        sprite(out,moon,visible*(.55f+.22f*energy+.24f*q.charge+.42f*q.flash),q.cover,6,
            .26f+.28f*q.open+.1f*q.charge+.12f*q.cover+.19f*q.flash-.19f*q.fade);
        // 保护档仍提交阵纹、双臂和波前；只降低曲线细分和星尘密度，沿用同一相位。
        V base=c.add(new V(0,-.962,0));
        disk(out,base,.23+1.34*q.open-.27*q.cover+.36*q.flash+.16*q.spread,power,phase,4);
        Pulse pulse=motion.pulse();
        if(pulse!=null) {
            double age=(now-pulse.time())/.54;
            if(age>=0 && age<1) disk(out,base,.39+1.5*age*(2-age),(float)(power*pulse.power()*(1-age)),phase,7);
        }
        for(int arm=0;arm<2;arm++) stream(out,c,arm,phase,power*q.open,q,low?24:STEPS);
        for(int i=0;i<STARS;i+=low?3:1) {
            double seed=i*2.39996323,angle=seed+phase*(1+i%2);
            double lift=.5+.5*Math.sin(seed*3+phase),twinkle=.5+.5*Math.sin(seed+phase*7);
            double radius=(1.22+.32*Math.cos(seed*7))*(.45+.55*q.open-.25*q.charge+.75*q.spread+.36*q.flash);
            V star=orbit(c,angle,radius,-.9+q.open*1.98*lift+q.fade*(.55+lift));
            if(i%5==0) {
                var d=outer(i/5,q.age);
                star=moon.add(d);
                twinkle*=ease((field(q)-Math.sqrt(d.square()))/1.25);
            } else if(q.charge>0) {
                V d=offset(i,q.age);
                V path=moon.add(right.mul(d.x())).add(rear.mul(d.z())).add(new V(0,d.y()+q.fade*lift,0));
                star=star.lerp(path,ease((q.age-2.1)/2.65));
            } else star=star.lerp(moon,.36*q.cover);
            float size=(float)((i%7==0?.105:.048)*(.67+.45*twinkle+.72*q.flash));
            sprite(out,star,(float)((.32+.62*twinkle)*visible*(.38+.31*energy+.31*q.charge+.62*q.flash)),(float)(phase+seed),2,size);
        }
        // 独立于转向事件的双波，即使模型完全静止也能看到爆发。
        for(int i=0;i<2;i++) {
            double age=(q.age-6-.21*i)/1.04;
            if(age>0 && age<1) disk(out,base,.25+2.37*age*(2-age),visible*ease(age*9)*(1-ease(age)),phase,7);
        }
    }
}
