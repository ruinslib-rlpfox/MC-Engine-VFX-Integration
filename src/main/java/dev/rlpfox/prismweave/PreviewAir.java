package dev.rlpfox.prismweave;

/** 每个预览槽独立采样。移动和转身取角色而不是摄像机，风向在世界坐标中缓慢变化。 */
final class PreviewAir {
    double speed,bodyYaw,yaw,exposure;
    private double last=Double.NaN,px,pz,heading,player,turn,pace,flare;
    double hem,windX,windZ,wetness,wetTarget;

    void update(double now,double x,double z,double angle,double unit) {
        double dt=now-last;
        if(dt==0) return;
        if(dt>0 && dt<=.11) {
            wetness+=(wetTarget-wetness)*(1-Math.exp(-(wetTarget>wetness?1.8:0.12)*dt));
            double shift=Math.hypot(x-px,z-pz)/unit;
            double walk=shift<.65?shift/dt:0;
            double spin=Math.IEEEremainder(angle-heading,2*Math.PI);
            double linked=Math.IEEEremainder(bodyYaw-player,2*Math.PI);
            if(Math.abs(linked)>Math.abs(spin)) spin=linked;
            double rate=Math.abs(spin)>1.6?0:spin/dt;
            turn+=(Math.clamp(rate,-8,8)-turn)*(1-Math.exp(-12*dt));
            double target=Math.min(1,Math.max(walk,speed)/5.6+.04*Math.abs(turn));
            pace+=(target-pace)*(1-Math.exp(-(target>pace?10:5)*dt));
            flare+=(pace-flare)*(1-Math.exp(-9*dt));
            hem+=(flare-hem)*(1-Math.exp(-8*dt));
        } else turn=pace=flare=hem=0;
        last=now; px=x; pz=z; heading=angle; player=bodyYaw;
        double gust=exposure*(.055+.022*Math.sin(now*2.03)+.012*Math.sin(now*4.7));
        double bearing=.68+.78*Math.sin(.69*now)+yaw;
        windX=gust*Math.cos(bearing)+turn*.017+.025*pace*Math.sin(now*5);
        windZ=gust*Math.sin(bearing)-pace*.064;
    }
    double turnRate() { return turn; }
    // 三重缓动让下缘比腰侧稍晚张开，也稍晚落下。摆幅为整条链的总量。
    float lift(double depth) {
        return (float)((flare+(hem-flare)*depth)*(.36+.045*Math.sin(last*5.3-1.6*depth)));
    }
    float bend(int segment,int count) {
        double depth=(segment+.5)/count;
        return (float)(lift(depth)*(.55+.9*depth)/count);
    }
}
