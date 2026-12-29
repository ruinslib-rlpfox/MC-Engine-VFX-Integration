package dev.rlpfox.prismweave;

import java.util.List;

/** 粒子模拟的时间和资源规则。与渲染设备无关，可离线校验。 */
public final class ParticleSimulation {
    private ParticleSimulation() {}
    public static final int HZ = 60, MAX_STEPS = 8;
    private static final int MAX_DEBT = 24;

    static int slots(float rate,float lifetime) {
        float demand = rate*lifetime;
        if (!(rate >= 0.01f && demand > 0 && demand <= 65536))
            throw new IllegalArgumentException("发射速率至少 0.01，速率 × 寿命不能超过 65536");
        return (int)Math.ceil(demand);
    }
    public record Cost(int slots,int cells,int sprites,long stateBytes) {
        void validate() {
            if (stateBytes>64L*1024*1024 || sprites>2_200_000)
                throw new IllegalArgumentException("单条特效链超过 64 MiB 状态或 220 万平面粒子预算");
        }
    }
    record Grid(int width,int height) {
        static Grid of(int count) {
            int width=Math.min(256,count);
            return new Grid(width,Math.ceilDiv(count,width));
        }
        int cells() { return width*height; }
    }
    record Layout(Grid motion,Grid events,int lanes) {
        boolean staged() { return lanes>1; }
        long bytes() {
            // 位置和速度各两份；事件和初速各两份。多通道额外使用单份发布暂存区。
            return motion.cells()*(staged()?96L:64L)+(events==null?0:events.cells()*64L);
        }
    }
    static Layout layout(EmitterSettings e) {
        int lanes=e.events().triggers().isEmpty() ? 0 : e.events().queueSize();
        return new Layout(Grid.of(e.capacity()),lanes==0?null:Grid.of(e.capacity()*lanes),lanes);
    }
    static ParticleResourceScheduler.Demand demand(EmitterSettings e) {
        var l=layout(e);
        int sprites=e.capacity()*(1+l.lanes*e.events().count());
        // 帧间位置快照、压缩名单和两张分组计数图按最坏情况预留。
        long scratch=sprites<1024?0:Math.ceilDiv(sprites,1024)*4096L+Math.ceilDiv(sprites,4096)*12288L+128;
        return new ParticleResourceScheduler.Demand(1,e.capacity(),sprites,l.bytes()+l.motion.cells()*16L+scratch);
    }
    static Cost cost(EmitterSettings emitter,List<EventRoute> routes) {
        int slots=0, cells=0, sprites=0;
        long bytes=0;
        for (int i=-1;i<routes.size();i++) {
            var e=i<0?emitter:routes.get(i).receiver();
            var layout=layout(e);
            slots+=e.capacity();
            cells+=layout.motion.cells();
            sprites+=e.capacity()*(1+layout.lanes*e.events().count());
            bytes+=layout.bytes();
        }
        return new Cost(slots,cells,sprites,bytes);
    }
    // 首轮出生顺序与原始槽号相同，按整行扩展工作区；留一行余量吸收浮点边界。
    static int warmSlots(EmitterSettings e,int endTick) {
        int n=e.capacity();
        if(n<=256) return n;
        double period=e.rate()==0?e.lifetime():Math.max(e.lifetime(),n/e.rate());
        int due=(int)Math.min(n,2+Math.floor(n*(double)endTick/(HZ*period)));
        return Math.min(n,Math.ceilDiv(due,256)*256);
    }
    record Batch(int steps,boolean reset) {}
    static final class Clock {
        private double previous=Double.NaN, debt;
        private long dropped;
        long dropped() { return dropped; }
        // 实时预览不把丢帧积压到下一帧；只保留不足一个模拟步的余量。
        Batch preview(double now,boolean restart,int limit) {
            var batch=advance(now,restart);
            int keep=Math.min(batch.steps,limit);
            int backlog=(int)Math.floor(debt+1e-7);
            debt=Math.max(0,debt-backlog);
            dropped+=batch.steps-keep+backlog;
            return new Batch(keep,batch.reset);
        }
        Batch advance(double now,boolean restart) {
            if (!Double.isFinite(now)) throw new IllegalArgumentException("模拟时间无效");
            double delta=now-previous;
            previous=now;
            if (restart || !Double.isFinite(delta) || delta < -1e-6 || delta > 1) {
                debt=0;
                dropped=0;
                return new Batch(0,true);
            }
            if (delta<=0) {
                previous=now-delta;
                return new Batch(0,false);
            }
            debt+=delta*HZ;
            int due=(int)Math.floor(debt+1e-7);
            int drop=Math.max(0,due-MAX_DEBT);
            int steps=Math.min(MAX_STEPS,due);
            dropped+=drop;
            debt=Math.max(0,debt-steps-drop);
            return new Batch(steps,false);
        }
    }
}
