package dev.rlpfox.prismweave;

/** 在动作时间和骨骼行程组成的刻度上等距取样。不重算骨架，也不依赖拖尾挂点。 */
final class EchoCadence {
    static final int MAX=3;
    record Layer(double age,float opacity,float energy) {}
    private final double[] travel=new double[PoseHistory.ROWS];
    private final Layer[] layers=new Layer[MAX];

    // 对每个有网格权重的关节，估计其包围盒内均匀分布的点的均方根位移。
    // 中心位移包含平移，半轴项保留绕中心旋转的动作。取最大值，避免手或尾尖被静止躯干稀释。
    void record(PoseHistory<?> h,float[] low,float[] high,float scale) {
        if(h.size()<2) return;
        var head=h.back(0);
        var a=h.back(1).pose(); var b=head.pose();
        double peak=0;
        if(a!=null && b!=null && !a.equals(b)) {
            for(int k=0;k<low.length;k+=3) {
                if(!Float.isFinite(low[k])) continue;
                double sum=0;
                for(int row=k*16;row<(k+3)*16;row+=16) {
                    double center=b.getFloat(row+12)-a.getFloat(row+12);
                    for(int c=0;c<3;c++) {
                        double l=low[k+c],r=high[k+c];
                        double delta=b.getFloat(row+4*c)-a.getFloat(row+4*c);
                        center+=delta*(r+l)*.5;
                        double axis=delta*(r-l)*.5;
                        sum+=axis*axis/3;
                    }
                    sum+=center*center;
                }
                peak=Math.max(peak,sum);
            }
        }
        // 同一个 60 Hz 时间格被覆盖时，必须从上一格重算，不能重复累加。
        travel[head.row()]=Double.isFinite(peak)?scale*Math.sqrt(peak):0;
    }
    private static double ease(double value) {
        double t=Math.clamp(value,0,1);
        return t*t*(3-2*t);
    }
    Layer layer(int index) { return layers[index]; }
    void plan(PoseHistory<?> h,int limit) {
        java.util.Arrays.fill(layers,null);
        if(h.size()<2 || limit<=0) return;
        double now=h.back(0).time(),extent=now-h.back(h.size()-1).time();
        double phase=0,path=0,priorPath=0,priorAge=0,idle=0;
        int next=1;
        for(int i=1;i<h.size() && next<=limit;i++) {
            var newer=h.back(i-1);
            double dt=newer.time()-h.back(i).time();
            if(dt<=0) continue;
            double step=travel[newer.row()];
            if(path==0 && step<.001*dt) { idle+=dt; step=0; }
            // 每层间隔在约 50～118 毫秒内变化，逐段积分避免转向时整串残影跳位。
            double tick=dt/.118+Math.min(11.5*dt,step/.24);
            while(next<=limit && phase+tick>=next) {
                double u=(next-phase)/tick;
                double age=now-newer.time()+u*dt,arc=path+u*step;
                double gap=arc-priorPath,speed=gap/Math.max(1e-6,age-priorAge);
                float energy=(float)(speed/(speed+1.1));
                double gain=ease(gap/.032)*ease((extent-age)/.035)*(1-ease((idle-.035)/.29));
                double opacity=gain*(.72+.28*energy)*Math.exp(-.27*(next-1)-2.3*age);
                if(opacity>.004) layers[next-1]=new Layer(age,(float)opacity,energy);
                priorPath=arc; priorAge=age; next++;
            }
            phase+=tick; path+=step;
        }
    }
}
