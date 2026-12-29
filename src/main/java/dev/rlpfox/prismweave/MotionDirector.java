package dev.rlpfox.prismweave;

import java.util.*;

/** 保存两侧动作组合；状态循环播放，蒙太奇临时接管后回到原状态。只在客户端刻和菜单操作。 */
final class MotionDirector {
    enum State {
        IDLE("待机"), MOVE("移动"), AIR("腾空");
        final String label;
        State(String label) { this.label=label; }
    }
    record Section(ModelMotion motion,int side,double from) {
        double length() { return (1-from)*motion.track(side).period(); }
    }
    private final EnumMap<State,ModelMotion> states=new EnumMap<>(State.class);
    private final List<Section> sections=new ArrayList<>();
    private State state;
    private boolean automatic;
    private int index=-1;
    private double end;
    private ModelMotion restore;
    private double savedAt;
    private int mask;
    void reset(int nextMask) {
        stop();
        if(mask!=nextMask) { states.clear(); sections.clear(); mask=nextMask; }
    }
    void stop() { automatic=false; state=null; index=-1; restore=null; }
    boolean running() { return automatic || index>=0; }
    boolean automatic() { return automatic; }
    int count() { return sections.size(); }
    String label() {
        if(index>=0) return "蒙太奇 "+(index+1)+"/"+count();
        return automatic?"自动 · "+(state==null?"等待":state.label):"手动";
    }
    String binding(int i) {
        State s=State.values()[i];
        return s.label+(states.containsKey(s)?" ✓":"");
    }
    String edit(int button,ModelMotion motion,int side,double now) {
        if(button==3) {
            if(automatic) { automatic=false; state=null; return "已关闭自动切换"; }
            if(!states.containsKey(State.IDLE)) return "先绑定待机动作";
            automatic=true; state=null; return "按玩家移动和腾空切换";
        }
        if(index>=0) return "请先中断串播";
        if(button<3) {
            var s=State.values()[button]; states.put(s,motion);
            state=null; return "已绑定"+s.label+"："+motion.track(side).name();
        }
        if(button==4 || button==5) {
            if(count()>=32) return "最多 32 段";
            var part=new Section(motion,side,button==4?0:motion.phase(side,now));
            if(part.length()<0.05) return "余下不足一刻，请往前拖";
            sections.add(part); return "第 "+count()+" 段："+motion.track(side).name()+" · 从 "+Math.round(part.from*100)+"%";
        }
        if(button==6 && !sections.isEmpty()) sections.removeLast();
        if(button==7) sections.clear();
        return "剩余 "+count()+" 段";
    }
    ModelMotion play(ModelMotion current,double now) {
        if(sections.isEmpty()) return null;
        if(index<0) { restore=current; savedAt=now; }
        return enter(0,now);
    }
    private ModelMotion enter(int i,double time) {
        index=i; var part=sections.get(i); end=time+part.length();
        return part.motion.once(part.side,part.from,time);
    }
    ModelMotion interrupt(double now) {
        if(index<0) return null;
        index=-1; state=null;
        var original=restore; restore=null;
        return original.resumeAt(savedAt,now);
    }
    ModelMotion update(double now,boolean grounded,double speedSquared) {
        if(index>=0) {
            ModelMotion next=null;
            while(now>=end) {
                if(index+1==count()) return interrupt(now);
                next=enter(index+1,end);
            }
            return next;
        }
        if(!automatic) return null;
        // 移动的进入、退出阈值不同，防止低速滑行时来回切换。
        State target=!grounded && states.containsKey(State.AIR)?State.AIR:
            speedSquared>(state==State.MOVE?0.0001:0.0009) && states.containsKey(State.MOVE)?State.MOVE:State.IDLE;
        if(state==target) return null;
        state=target; return states.get(state).seek(0,now);
    }
}
