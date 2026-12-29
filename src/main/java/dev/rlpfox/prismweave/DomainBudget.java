package dev.rlpfox.prismweave;

import java.util.Locale;

/** 只调整光雾积分成本，不改游戏分辨率、演出时间或物理步长。 */
final class DomainBudget {
    enum Profile { AUTO, DESKTOP, MOBILE }
    private long previous;
    private int slow,stable;
    private boolean reduced;
    private volatile boolean mobile;
    private volatile String state="等待神域入镜";
    private Profile selected;
    private String device;

    static boolean handheld(String name) {
        String id=name.toLowerCase(Locale.ROOT);
        return id.contains("adreno") || id.contains("turnip") || id.contains("mali-") || id.contains("immortalis") || id.contains("powervr");
    }
    void select(Profile profile,String gpu) {
        if(selected==profile && gpu.equals(device)) return;
        selected=profile; device=gpu;
        mobile=profile==Profile.MOBILE || profile==Profile.AUTO && handheld(gpu);
        reset();
    }
    void reset() { previous=0; slow=stable=0; reduced=false; state="等待神域入镜"; }
    String status() { return (mobile?"手机":"电脑")+" · "+state; }
    boolean mobile() { return mobile; }
    // 不把切出窗口、暂停或着色器首次加载耗时累积到慢帧计数中。
    boolean sample(long now) {
        long dt=now-previous;
        if(previous==0 || dt<=0 || dt>250_000_000L) reset();
        else if(!reduced) {
            slow=dt>=(mobile?21_000_000L:28_000_000L)?slow+1:Math.max(0,slow-1);
            if(slow>=5) { reduced=true; stable=0; }
        } else {
            stable=dt<(mobile?17_500_000L:20_000_000L)?stable+1:0;
            if(stable>=90) { reduced=false; slow=0; }
        }
        previous=now;
        return reduced;
    }
    // 电脑沿用原来的分辨率和步数上限。手机先控面积，再按实际耗时降一档。
    double scale(int w,int h,int quality,boolean limited) {
        int cap=limited?98304:mobile?(reduced?147456:307200):reduced?230400:quality>=3?1048576:quality==2?589824:307200;
        double factor=limited?.25:mobile || reduced || quality==1?1./3:.5;
        return Math.min(factor,Math.sqrt(cap/((double)w*h)));
    }
    int steps(int quality,boolean limited) {
        state=limited?"保护中":reduced?"减负中":"正常";
        if(limited) return 8;
        if(mobile) return reduced?9:12;
        return reduced?10:quality>=3?20:quality==2?16:12;
    }
}
