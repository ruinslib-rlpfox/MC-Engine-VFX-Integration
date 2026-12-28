package dev.rlpfox.prismweave;

import java.util.*;

/** 两槽共用一个游戏时间原点。切主时记录的是循环进度，而不是旧动作的秒数。 */
record ModelMotion(int leader,boolean borrow,double start,Track unreal,Track unity) {
    /** 暂停只冻结模型时间；继续时扣除暂停期间流逝的游戏时间。 */
    record Clock(double offset,boolean paused) {
        static final Clock LIVE=new Clock(0,false);
        double at(double now) { return paused?offset:now-offset; }
        Clock toggle(double now) { return new Clock(paused?now-offset:at(now),!paused); }
    }
    ModelMotion resumeAt(double saved,double now) {
        return new ModelMotion(leader,borrow,now,unreal==null?null:atPhase(unreal,phase(0,saved)),
            unity==null?null:atPhase(unity,phase(1,saved)));
    }
    ModelMotion seek(double fraction,double now) {
        return new ModelMotion(leader,borrow,now,atPhase(unreal,fraction),atPhase(unity,fraction));
    }
    private static Track atPhase(Track track,double fraction) {
        return track==null?null:new Track(track.index,track.name,track.duration,track.period,fraction);
    }
    record Library(List<String> local,Map<String,String> borrowed,Map<String,SkinAsset.Clip> clips) {
        int corresponding(String source,int fallback) {
            int exact=local.indexOf(source);
            if(exact>=0) return exact;
            int match=-1;
            for(int i=0;i<local.size();i++) if(source.equalsIgnoreCase(local.get(i))) {
                if(match>=0) return fallback%local.size();
                match=i;
            }
            return match<0?fallback%local.size():match;
        }
    }
    ModelMotion once(int side,double from,double now) {
        double period=track(side).period;
        return new ModelMotion(leader,borrow,now,once(unreal,period,from),once(unity,period,from));
    }
    private static Track once(Track track,double period,double from) {
        return track==null?null:new Track(track.index,track.name,track.duration,period,from,true);
    }
    record Track(int index,String name,double duration,double period,double initial,boolean once) {
        Track(int index,String name,double duration,double period,double initial) { this(index,name,duration,period,initial,false); }
        double phase(double elapsed) {
            // 显式定位到末帧时先保留终点，时间继续走才开始新一轮。
            if(initial==1 && elapsed<=0) return 1;
            double cycles=initial+Math.max(0,elapsed)/period;
            return once?Math.min(1,cycles):cycles-Math.floor(cycles);
        }
    }
    record Cursor(String name,double duration,double phase,int intervals) {
        int frame() { return (int)Math.round(phase*intervals); }
        double advance(int delta) { return (double)Math.clamp(frame()+delta,0,intervals)/intervals; }
    }
    Track track(int side) { return side==0?unreal:unity; }
    double phase(int side,double now) { return track(side).phase(now-start); }
    // 独播时允许只有一侧可用。借用动作必须存在，不把回退到本地的动作误报为借用成功。
    static ModelMotion select(Library[] slots,ModelMotion old,int leader,boolean borrow,boolean next,double now) {
        int[] index=new int[2];
        double[] phase=new double[2];
        for(int i=0;i<2;i++) {
            if(slots[i]==null) {
                if(leader>=0) return null;
                continue;
            }
            if(old!=null && old.track(i)!=null) {
                index[i]=(old.track(i).index+(next?1:0))%slots[i].local.size();
                if(!next) phase[i]=old.phase(i,now);
            }
        }
        double period=0;
        if(leader>=0) {
            int other=1-leader;
            String source=slots[leader].local.get(index[leader]);
            index[other]=slots[other].corresponding(source,index[leader]);
            phase[other]=phase[leader];
            period=slots[leader].clips.get(source).duration();
        }
        Track[] tracks=new Track[2];
        for(int i=0;i<2;i++) if(slots[i]!=null) {
            String name=borrow && leader!=i?slots[i].borrowed.get(slots[leader].local.get(index[leader])):slots[i].local.get(index[i]);
            if(name==null) return null;
            double duration=slots[i].clips.get(name).duration();
            tracks[i]=new Track(index[i],name,duration,leader<0?duration:period,phase[i]);
        }
        return new ModelMotion(leader,borrow,now,tracks[0],tracks[1]);
    }
}
