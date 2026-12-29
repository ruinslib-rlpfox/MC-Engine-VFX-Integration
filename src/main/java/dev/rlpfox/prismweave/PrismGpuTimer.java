package dev.rlpfox.prismweave;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import java.util.Locale;
import java.util.OptionalLong;

/** 只统计本模组的命令区间。每四帧采样一次，忙时跳过，绝不等待读回。 */
final class PrismGpuTimer {
    private static final int POINTS=8;
    private static final class Slot {
        GpuQueryPool pool;
        GpuFence fence;
        long frame;
        boolean scalable;
    }
    private final Slot[] slots={new Slot(),new Slot(),new Slot()};
    private final double[] mean=new double[POINTS-1];
    private volatile String report="显卡分阶段计时未开启（J → 画面）";
    private Slot active;
    private int point;
    private long frame,latest;
    private float period;
    private boolean failed;
    private PrismSettings.Snapshot options;
    private ParticleResourceScheduler.Cost sample;
    private long lastBegin;
    String report() { return report; }
    ParticleResourceScheduler.Cost cost() { return sample; }
    void drawn(boolean scalable) { if(active!=null) active.scalable=scalable; }
    void restartAverage() {
        // 当前帧的起点已提交，但模拟和绘制尚未开始。仅保留本帧的查询。
        if(options==null) return;
        latest=0; sample=null;
        for(var slot:slots) if(slot!=active) slot.frame=0;
        report="显卡计时正在采样";
    }

    void begin(CommandEncoder encoder,PrismSettings.Snapshot snapshot) {
        if (failed) return;
        if (!snapshot.on(PrismSettings.Key.GPU_TIMING) || snapshot.on(PrismSettings.Key.DIFF)) {
            if (options!=null) release();
            report=snapshot.on(PrismSettings.Key.DIFF)?"差值视图暂停显卡计时":"显卡分阶段计时未开启（J → 画面）";
            return;
        }
        try {
            long now=System.nanoTime();
            boolean gap=now-lastBegin>500_000_000L;
            lastBegin=now;
            if (options!=snapshot || gap) {
                options=snapshot;
                restartAverage();
                period=RenderSystem.getDevice().getDeviceInfo().timestampPeriod();
                if (!(period>0 && Float.isFinite(period))) throw new IllegalStateException("无可用时间戳周期");
            }
            frame++;
            if (sample!=null && frame-latest>24) {
                restartAverage();
                report="显卡读数过期，等待新样本";
            }
            if ((frame-1)%4!=0) return;
            Slot spare=null;
            for (var slot:slots) {
                if (slot.fence!=null && slot.fence.awaitCompletion(0)) {
                    var values=slot.pool.getValues(0,POINTS);
                    if (!ready(values)) continue;
                    if (slot.frame>latest && frame-slot.frame<=24) {
                        record(slot.frame,values);
                        if (latest==slot.frame) sample=new ParticleResourceScheduler.Cost(latest,mean[0],mean[4],mean[5],slot.scalable);
                    }
                    slot.fence.close();
                    slot.fence=null;
                }
                if (slot.fence==null && spare==null) spare=slot;
            }
            if (spare==null) {
                if (frame-latest>120) report="显卡计时暂未返回结果";
                return;
            }
            if (spare.pool==null) spare.pool=RenderSystem.getDevice().createTimestampQueryPool(POINTS);
            spare.frame=frame;
            active=spare;
            point=0;
            mark(encoder);
        } catch (RuntimeException ex) { disable(ex); }
    }
    private static boolean ready(OptionalLong[] values) {
        for (var value:values) if (value.isEmpty()) return false;
        return true;
    }
    void mark(CommandEncoder encoder) {
        if (active==null) return;
        try {
            encoder.writeTimestamp(active.pool,point++);
            if (point==POINTS) {
                active.fence=encoder.createFence();
                active=null;
            }
        } catch (RuntimeException ex) { disable(ex); }
    }
    private void record(long id, OptionalLong[] values) {
        for (int i=0;i<mean.length;i++) {
            long ticks=values[i+1].getAsLong()-values[i].getAsLong();
            if (ticks<0 || ticks*(double)period>5e9) return;
        }
        if(values[0].getAsLong()==values[POINTS-1].getAsLong()) return; // 全零或没有分辨力的查询不能用于恢复预算
        double total=0;
        for (int i=0;i<mean.length;i++) {
            double ms=(values[i+1].getAsLong()-values[i].getAsLong())*(double)period/1e6;
            mean[i]=latest==0?ms:mean[i]+(ms-mean[i])*.2;
            total+=mean[i];
        }
        latest=id;
        report=String.format(Locale.ROOT,"棱光显卡耗时（毫秒）· 模拟 %.2f · 光照 %.2f · 模型与世界抗锯齿 %.2f · 动作特效 %.2f · 粒子与特效绘制 %.2f · 粒子合成 %.2f · 后处理 %.2f · 合计 %.2f",
            mean[0],mean[1],mean[2],mean[3],mean[4],mean[5],mean[6],total);
    }
    private void disable(RuntimeException ex) {
        failed=true;
        release();
        report="当前显卡计时不可用，画面渲染不受影响";
        org.slf4j.LoggerFactory.getLogger("PrismGraph").warn(report,ex);
    }
    void release() {
        active=null;
        options=null;
        sample=null;
        frame=latest=lastBegin=0;
        if (!failed) report="显卡计时未在运行";
        for (var slot:slots) {
            try { if (slot.fence!=null) slot.fence.close(); } catch (RuntimeException ignored) { }
            try { if (slot.pool!=null) slot.pool.close(); } catch (RuntimeException ignored) { }
            slot.fence=null;
            slot.pool=null;
        }
    }
}
