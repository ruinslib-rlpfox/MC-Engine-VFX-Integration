package dev.rlpfox.prismweave;

import java.util.*;

/** 每帧先按整条依赖树分配，绝不截断上游队列或把接收器映射到另一粒子。 */
public final class ParticleResourceScheduler {
    private ParticleResourceScheduler() {}
    static final int MAX_SLOTS=196608, MAX_SPRITES=5_500_000, MAX_EMITTERS=96;
    static final long MAX_STATE_BYTES=96L<<20;
    static final int MAX_MODEL_VERTICES=12_000_000;
    record Demand(int emitters,int slots,int sprites,long bytes) {
        static final Demand ZERO=new Demand(0,0,0,0);
        Demand plus(Demand b) {
            return new Demand(Math.addExact(emitters,b.emitters),Math.addExact(slots,b.slots),
                Math.addExact(sprites,b.sprites),Math.addExact(bytes,b.bytes));
        }
        boolean fits() { return fits(100); }
        boolean fits(int percent) {
            // 状态内存是硬上限；帧时间只控制每帧要处理的工作量。
            return emitters<=MAX_EMITTERS*percent/100 && slots<=MAX_SLOTS*percent/100
                && sprites<=MAX_SPRITES*percent/100 && bytes<=MAX_STATE_BYTES;
        }
    }
    record Ticket<T>(T key,String name,double distanceSquared,boolean resident,Demand demand) {
        // 已播放的效果保留约一成距离优势，避免在分界处来回重启。
        double rank() { return distanceSquared*(resident?.81:1); }
    }
    record Plan<T>(Set<T> admitted,Demand used) {}
    static <T> Plan<T> plan(List<Ticket<T>> tickets) {
        return plan(tickets,100);
    }
    static <T> Plan<T> plan(List<Ticket<T>> tickets,int percent) {
        return plan(tickets,percent,MAX_STATE_BYTES);
    }
    static <T> Plan<T> plan(List<Ticket<T>> tickets,int percent,long memory) {
        var order=new ArrayList<>(tickets);
        order.sort(Comparator.<Ticket<T>>comparingDouble(Ticket::rank).thenComparing(Ticket::name));
        Demand used=Demand.ZERO;
        var admitted=new HashSet<T>();
        for (var t:order) {
            var next=used.plus(t.demand);
            // 最近的完整链只受硬上限约束，防止单条重特效因降档整组消失。
            if (next.bytes<=memory && next.fits(admitted.isEmpty()?100:percent) && admitted.add(t.key)) used=next;
        }
        return new Plan<>(admitted,used);
    }
    public record Stats(int activeTrees,int waitingTrees,int emitters,int slots,int maxSprites,long reservedBytes) {}
    private static volatile Stats stats=new Stats(0,0,0,0,0,0);
    public static Stats stats() { return stats; }
    // 每组时间戳只投一票；没有可缩放的实际绘制时不尝试降分辨率。
    record Cost(long id,double simulation,double draw,double resolve,boolean scalable) {
        double total() { return simulation+draw+resolve; }
    }
    static final class Governor {
        private int target,share,percent=100,slow,fast,hold,drawSlow,scaleFast;
        private boolean dynamic,auto,half,blocked;
        private long last;
        private double ms,limit,before;
        private Cost gpu;
        private void clearVotes() { slow=fast=drawSlow=scaleFast=0; }
        private void settle(int frames) { clearVotes(); hold=frames; }
        int sample(long now,int fps) { return sample(now,fps,true,false,20,null); }
        int sample(long now,int fps,boolean adjust,boolean adaptive,int portion,Cost cost) {
            double dt=(now-last)*1e-6;
            boolean reset=last==0 || fps!=target || fps==0 || dt<=0 || dt>500
                || dynamic!=adjust || auto!=adaptive || share!=portion;
            last=now; target=fps; dynamic=adjust; auto=adaptive; share=portion;
            limit=fps==0?0:10.0*portion/fps;
            if(reset) {
                ms=before=0; half=blocked=false; gpu=null; settle(0);
                return percent=100;
            }
            double goal=1000.0/fps;
            ms=ms==0?Math.min(dt,goal*2):ms+.1*(Math.min(dt,goal*3)-ms);
            if ((gpu==null)!=(cost==null)) {
                clearVotes();
                // 重新采样通常只需 4～8 帧，避免改一个无关选项就重建整套高清缓冲。
                if(cost==null && half) hold=Math.max(hold,10);
            }
            boolean fresh=cost!=null && (gpu==null || cost.id!=gpu.id);
            gpu=cost;
            if(hold>0) { hold--; return percent; }
            if(cost==null) {
                // 无计时支持、暂停采样或过期：保留原来的整帧预算，不盲猜绘制瓶颈。
                if(half) { half=false; before=0; settle(30); return percent; }
                if(adjust) vote(ms>goal*1.15,ms<goal*1.04,12,90);
                return percent;
            }
            if(!fresh) return percent;
            double total=cost.total();
            boolean over=total>limit*1.12;
            if(!over && total<limit*.8) blocked=false;
            if(adaptive && !half && !blocked && cost.scalable && cost.draw>total*.5 && over) {
                if(++drawSlow>=4) {
                    half=true; before=total; settle(32);
                }
                return percent;
            }
            drawSlow=0;
            if(half) {
                // 合成仍是全屏工作。若实测没有节省，退回高清，等负载降低再允许重试。
                boolean ineffective=before>0 && total>=before*.95;
                boolean spare=total+2*cost.draw<limit*.85;
                scaleFast=ineffective || spare || !cost.scalable?scaleFast+1:0;
                if(scaleFast>=(ineffective?6:24)) {
                    blocked=ineffective; half=false; before=0; settle(60);
                    return percent;
                }
                if(ineffective) return percent;
                before=0;
            }
            if(adjust) vote(over,total<limit*.72,4,24);
            return percent;
        }
        private void vote(boolean high,boolean low,int down,int up) {
            slow=high?slow+1:0; fast=low?fast+1:0;
            if(slow>=down && percent>40) { percent-=15; settle(30); }
            else if(fast>=up && percent<100) { percent+=15; settle(60); }
        }
        boolean half() { return half; }
    }
    // 只观察正在播放的快捷键预览；不等待显卡，也不把暂停菜单的时间算进去。
    static final class PreviewGuard {
        private long last, until;
        private int slow, severe, good;
        private volatile boolean limited;
        private volatile long cooldown;
        private volatile int trips;
        boolean cooling(long now) { return cooldown!=0 && cooldown-now>0; }
        boolean limited() { return limited; }
        String report(long now) {
            String mode=cooling(now)?"已停止，请稍后手动重开":limited?"降载中":"正常";
            return "粒子保护 · "+mode+" · 本次游戏已保护停止 "+trips+" 次";
        }
        void idle() { last=until=0; slow=severe=good=0; limited=false; }
        boolean frame(long now,boolean playing) {
            if (!playing || cooling(now)) { idle(); return false; }
            long dt=now-last;
            boolean first=last==0;
            last=now;
            if (first || dt<=0) return false;
            slow=dt>=80_000_000L?slow+1:0;
            severe=dt>=200_000_000L?severe+1:0;
            if (severe>=4 || slow>=24) {
                idle(); trips++; cooldown=now+5_000_000_000L;
                return true;
            }
            if (slow>=2) { limited=true; until=now+2_000_000_000L; }
            good=dt<60_000_000L?good+1:0;
            if (limited && good>=45 && now-until>=0) limited=false;
            return false;
        }
    }
    static final PreviewGuard guard=new PreviewGuard();
    private static final Governor governor=new Governor();
    private static volatile int clipCap=8192, stepCap=4;
    static void limits(int sprites,int steps) {
        clipCap=Math.clamp(sprites,128,8192);
        stepCap=Math.clamp(steps,1,4);
    }
    static int stepLimit() {
        return Math.min(stepCap,guard.limited()?1:governor.percent<=55?2:4);
    }
    static int clipLimit() {
        int budget=clipCap*governor.percent/100;
        return guard.limited()?Math.min(1024,budget):budget;
    }
    public record Performance(int targetFps,int percent,double frameMs,int batches,int compactBatches,int candidates,int skippedChildren,
                              boolean dynamic,boolean adaptive,boolean half,double gpuMs,double limitMs) {}
    private static volatile Performance performance=new Performance(0,100,0,0,0,0,0,false,false,false,-1,0);
    private static boolean actualHalf;
    static boolean autoHalf() { return governor.half(); }
    static int currentPercent() { return governor.percent; }
    static void resolution(boolean half) { actualHalf=half; }
    static int sample(int fps,boolean dynamic,boolean auto,int share,Cost cost) {
        return governor.sample(System.nanoTime(),fps,dynamic,auto,share,cost);
    }
    public static Performance performance(){ return performance; }
    private static int models,csv,batches,compactBatches,candidates,skipped;
    static int sample(int fps){ return governor.sample(System.nanoTime(),fps); }
    static void simulated(int count,boolean compact) {
        batches++; if(compact) compactBatches++;
        candidates+=count;
    }
    static int children(int count,int slots,int lanes) {
        if(count==0) return 0;
        int keep=Math.max(1,(count*governor.percent+50)/100);
        skipped+=(count-keep)*slots*lanes;
        return keep;
    }
    static void finish() {
        performance=new Performance(governor.target,governor.percent,governor.ms,batches,compactBatches,candidates,skipped,
            governor.dynamic && governor.target>0,governor.auto,actualHalf,governor.gpu==null?-1:governor.gpu.total(),governor.limit);
    }
    static void begin(int total,Plan<?> plan) {
        batches=compactBatches=candidates=skipped=0;
        models=MAX_MODEL_VERTICES*governor.percent/100;
        csv=32768*governor.percent/100;
        Demand u=plan.used;
        stats=new Stats(plan.admitted.size(),total-plan.admitted.size(),u.emitters,u.slots,u.sprites,u.bytes);
    }
    static boolean model(long vertices) {
        if (vertices>models || vertices>6_000_000 || vertices<=0) return false;
        models-=(int)vertices;
        return true;
    }
    static boolean sprite() { if (csv<=0) return false; csv--; return true; }
}
