package dev.rlpfox.prismweave;

import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/** 只在客户端主线程改值。渲染线程在一帧内持有同一份只读快照。 */
final class PrismSettings {
    static final String[] MODES = {"关闭", "流畅", "均衡", "电影"};
    enum Key {
        QUALITY(0,3,0), LIGHTING(0,1,1), FULL(0,1,0), PREFILTER(0,1,1), AA_MODE(0,2,0), STRENGTH(0,100,75),
        CONTACT(0,1,1), OCCLUSION(0,1,1), DIFF(0,1,0), PARTICLE_LIGHTS(0,1,1),
        HISTORY(0,96,87), REJECTION(0,100,65), SHARPEN(0,100,20),
        ENTITY_MOTION(0,1,1), MOTION_VIEW(0,1,0), PARTICLE_AA(0,1,1), PARTICLE_TAA(0,1,1), PARTICLE_OIT(0,1,1),
        PARTICLE_BUDGET(0,1,1), PARTICLE_FPS(20,240,60), GPU_TIMING(0,1,0), PARTICLE_HALF(0,1,0),
        PARTICLE_AUTO_SCALE(0,1,0), PARTICLE_GPU_SHARE(5,50,20),
        PARTICLE_CLIP_CAP(128,8192,8192), PARTICLE_STEPS(1,4,4),
        PARTICLE_AUTO_LAYERS(0,1,0), PARTICLE_AUTO_DEPTH(0,1,0), PARTICLE_MEMORY(32,1024,256), PARTICLE_MONITOR(0,1,0), PARTICLE_LAYERS(2,4,2),
        PARTICLE_FINE(0,1,0), PARTICLE_DUAL(0,1,0), PARTICLE_SPLIT(1,64,4), PARTICLE_FAR_VIEW(0,1,0),
        AUTO(0,1,1), EXPOSURE(25,200,100), BLOOM(0,200,100), SATURATION(0,180,100),
        VIGNETTE(0,200,100), ACCENT(0,3,0), DIM(0,85,32), ROUND(0,1,1), RADIUS(0,10,6);
        final int min, max, initial;
        Key(int min, int max, int initial) { this.min=min; this.max=max; this.initial=initial; }
        int limit(int value) { return Math.clamp(value,min,max); }
    }
    enum Profile {
        ECO(1024,1,0,0,0,0), BALANCED(4096,2,1,1,1,0), DETAIL(8192,4,1,1,0,1);
        private final int[] values;
        Profile(int cap,int steps,int lights,int oit,int half,int dual) {
            values=new int[]{cap,steps,lights,oit,half,dual,0,1,1};
        }
        private static final Key[] KEYS={Key.PARTICLE_CLIP_CAP,Key.PARTICLE_STEPS,Key.PARTICLE_LIGHTS,
            Key.PARTICLE_OIT,Key.PARTICLE_HALF,Key.PARTICLE_DUAL,Key.PARTICLE_AUTO_SCALE,Key.PARTICLE_BUDGET,Key.PARTICLE_AA};
        boolean matches(Snapshot s) {
            for(int i=0;i<KEYS.length;i++) if(s.get(KEYS[i])!=values[i]) return false;
            return true;
        }
    }
    void profile(Profile profile) {
        int[] next=current.data.clone();
        for(int i=0;i<Profile.KEYS.length;i++) next[Profile.KEYS[i].ordinal()]=profile.values[i];
        current=new Snapshot(next);
        dirty=true;
    }
    static final class Snapshot {
        private final int[] data;
        final int grid;
        private Snapshot(int[] data) { this(data,-1); }
        private Snapshot(int[] data,int grid) { this.data=data; this.grid=grid; }
        boolean lightPanels() { return grid==LIGHT_PANELS; }
        boolean postPanels() { return grid==POST_PANELS; }
        int get(Key key) { return data[key.ordinal()]; }
        boolean on(Key key) { return get(key)!=0; }
        float ratio(Key key) { return get(key)*.01f; }
        boolean autoScale() { return on(Key.PARTICLE_AUTO_SCALE) && on(Key.GPU_TIMING) && on(Key.PARTICLE_OIT); }
        boolean timedLayers() { return on(Key.PARTICLE_AUTO_LAYERS) && on(Key.PARTICLE_DUAL) && on(Key.GPU_TIMING); }
        boolean aa() { return on(Key.QUALITY) && get(Key.AA_MODE)==1 && on(Key.STRENGTH); }
        boolean temporal() { return on(Key.QUALITY) && get(Key.AA_MODE)==2 && on(Key.HISTORY); }
        int lightScale() { return on(Key.FULL) ? 1 : get(Key.QUALITY)==1 ? 3 : 2; }
    }
    private volatile Snapshot current;
    volatile boolean historyReady;
    private boolean dirty;
    private static final String CONFIG = PrismWeave.MOD_ID + ".properties";
    PrismSettings() { this(load(FMLPaths.CONFIGDIR.get())); }
    static Properties load(java.nio.file.Path dir) {
        var props=new Properties();
        var path=dir.resolve(CONFIG);
        // 只在新版配置不存在时读旧设置；之后只写新版，保留旧文件供回退。
        if (Files.notExists(path)) path=dir.resolve("prism-fx.properties");
        if (Files.isRegularFile(path)) {
            try (var in=Files.newInputStream(path)) { props.load(in); }
            catch (IOException | IllegalArgumentException ex) {
                LoggerFactory.getLogger("PrismWeave").warn("读取棱光设置失败",ex);
            }
        }
        return props;
    }
    PrismSettings(Properties props) {
        // 旧版只有快速抗锯齿开关，不擅自切换到时间模式。
        if ("1".equals(props.getProperty("FXAA"))) props.putIfAbsent("AA_MODE","1");
        int[] values=new int[Key.values().length];
        for (var key:Key.values()) {
            int value=key.initial;
            try { value=Integer.parseInt(props.getProperty(key.name(),Integer.toString(value))); }
            catch (NumberFormatException ignored) { }
            values[key.ordinal()]=key.limit(value);
        }
        values[Key.DIFF.ordinal()]=0;
        values[Key.MOTION_VIEW.ordinal()]=0;
        values[Key.PARTICLE_FAR_VIEW.ordinal()]=0;
        current=new Snapshot(values);
    }
    // 只覆盖渲染所读的快照。菜单原值和落盘配置始终取 current，试验组不会写入存档。
    private volatile Snapshot comparison;
    Snapshot snapshot() {
        Snapshot override = comparison;
        return override == null ? current : override;
    }
    boolean comparing() { return comparison != null; }
    static final int LIGHT_PANELS=8, POST_PANELS=9;
    void compareGrid(int group) {
        if (group < 0 || !current.on(Key.QUALITY)) { comparison = null; return; }
        comparison=gridSnapshot(current,group);
    }
    static Snapshot gridSnapshot(Snapshot base,int group) {
        int[] values = base.data.clone();
        // 禁用历史、自动调节和诊断画面，避免只在某组触发另一套绘制路径。
        for (Key key : new Key[]{Key.AA_MODE, Key.PARTICLE_TAA, Key.AUTO, Key.BLOOM,
                Key.PARTICLE_HALF, Key.PARTICLE_AUTO_SCALE, Key.PARTICLE_BUDGET, Key.PARTICLE_DUAL,
                Key.DIFF, Key.MOTION_VIEW, Key.PARTICLE_FAR_VIEW}) values[key.ordinal()] = 0;
        values[Key.EXPOSURE.ordinal()] = 100;
        values[Key.PARTICLE_OIT.ordinal()] = 0;
        values[Key.PARTICLE_MONITOR.ordinal()] = 0;
        values[Key.GPU_TIMING.ordinal()] = 0;
        values[Key.LIGHTING.ordinal()] = group >= 2 ? 1 : 0;
        values[Key.PARTICLE_AA.ordinal()] = group >= 4 ? 1 : group & 1;
        // E/F/G/H：横向自动曝光，纵向泛光。四格共享同一次测光和泛光提取。
        if ((group >= 4 && group <= 7) || group == POST_PANELS) {
            values[Key.AUTO.ordinal()] = group & 1;
            values[Key.BLOOM.ordinal()] = group >= 6 ? 100 : 0;
        }
        return new Snapshot(values,group);
    }
    int get(Key key) { return current.get(key); }
    void set(Key key,int value) {
        value=key.limit(value);
        if (key==Key.QUALITY && value==0) comparison=null;
        if (!current.on(Key.QUALITY) && (key==Key.DIFF || key==Key.MOTION_VIEW)) value=0;
        if (get(key)==value) return;
        int[] next=current.data.clone();
        next[key.ordinal()]=value;
        // 退出世界光影时清除临时诊断状态，保留用户选好的抗锯齿和粒子配置。
        if (key==Key.QUALITY && value==0) {
            next[Key.DIFF.ordinal()]=0;
            next[Key.MOTION_VIEW.ordinal()]=0;
        }
        current=new Snapshot(next);
        dirty=true;
    }
    void save() { if (dirty) save(FMLPaths.CONFIGDIR.get()); }
    void save(java.nio.file.Path dir) {
        if (!dirty) return;
        var props=new Properties();
        for (var key:Key.values()) if (key!=Key.DIFF && key!=Key.MOTION_VIEW && key!=Key.PARTICLE_FAR_VIEW) props.setProperty(key.name(),Integer.toString(get(key)));
        var temp=dir.resolve(CONFIG+".tmp");
        try {
            Files.createDirectories(dir);
            try (var out=Files.newOutputStream(temp)) { props.store(out,"PrismWeave"); }
            Files.move(temp,dir.resolve(CONFIG),StandardCopyOption.REPLACE_EXISTING);
            dirty=false;
        } catch (IOException ex) {
            PreviewControls.warn("设置只在本次游戏生效，无法写入配置文件");
            LoggerFactory.getLogger("PrismWeave").warn("保存棱光设置失败",ex);
        }
    }
}
