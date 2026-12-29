package dev.rlpfox.prismweave;

/** 界面只发播放指令；所有轨道在一次渲染调度里取同一份帧快照。 */
final class FxTransport {
    record Stamp(int frame,long cycle){}
    record Binding(FxTransport transport,FxNetwork.Run run){FxTimeline.Track track(){return run.track();}}
    // 联动链从第一帧重演，保留队列游标和接收槽随机代次。每个显示帧仍受步数限额保护。
    static Step linked(int target,int done,boolean reset,int limit){
        reset|=done>target;int begin=reset?0:done;
        return new Step(reset,begin,Math.min(limit,target-begin),target);
    }
    record Step(boolean reset,int begin,int count,int target){boolean pending(){return begin+count<target;}}
    private final int length;
    private final boolean loop;
    private volatile int frame;
    private volatile boolean paused;
    private volatile int remaining;
    private volatile boolean waiting;
    private int speed;
    private long cycle;
    private double last=Double.NaN,sub;
    FxTransport(FxTimeline project,int at,boolean pause,int percent){
        length=project.length();loop=project.loop();speed(percent);seek(at);paused=pause;
    }
    int frame(){return frame;}
    boolean paused(){return paused;}
    int remaining(){return remaining;}
    boolean waiting(){return waiting;}
    synchronized void speed(int percent){if(percent<25||percent>200)throw new IllegalArgumentException("速度须为 25% 到 200%");speed=percent;}
    synchronized void pause(boolean p){
        if(!p&&!loop&&frame==length-1)seek(0);
        paused=p;last=Double.NaN;
    }
    synchronized void seek(int target){
        frame=Math.clamp(target,0,length-1);last=Double.NaN;sub=0;remaining=0;waiting=false;paused=true;
    }
    synchronized Stamp advance(double now,int limit){
        double delta=now-last;last=now;
        if(!paused&&remaining==0&&!waiting&&delta>0&&delta<=1){
            sub+=delta*FxTimeline.HZ*speed*.01;int due=(int)Math.floor(sub+1e-7);sub=Math.max(0,sub-due);
            frame+=Math.min(due,limit);
            if(loop){cycle+=frame/length;frame%=length;}
            else if(frame>=length-1){frame=length-1;paused=true;}
        }
        remaining=0;waiting=false;return new Stamp(frame,cycle);
    }
    void defer(int count){remaining=Math.max(remaining,count);}
    void waitForBudget(){waiting=true;}
    // 只有本工作台的连续主链使用跳转。过早出生的粒子及其死亡火花在目标帧均已消失。
    static Step plan(EmitterSettings e,int local,int done,boolean reset,int limit){
        var b=e.events();int horizon=2+(int)Math.ceil((e.lifetime()+(b.count()>0?b.lifetime():0))*FxTimeline.HZ);
        int first=Math.max(0,local-horizon);
        reset|=done>local||done<first;
        int begin=reset?first:done;
        return new Step(reset,begin,Math.min(limit,local-begin),local);
    }
}
