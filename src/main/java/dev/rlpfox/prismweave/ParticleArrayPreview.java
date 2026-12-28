package dev.rlpfox.prismweave;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import java.util.function.Consumer;

/** 只改变阵列相对角度，不移动相机或玩家。原点和基向量在放置时锁定。 */
final class ParticleArrayPreview {
    private final NiagaraBridge bridge = new NiagaraBridge(PrismWeave.id("particle_array"), -1);
    private record Request(int distance, String view, UeMaterial.Lighting mode) {}
    private Request next;
    private Object world;
    private String activeView="";
    EffectPanel.Row row(String name,String view,int tint,PrismSettings settings) {
        return new EffectPanel.Row(name,tint,()->{
            if(next!=null && next.view.equals(view)) return EffectPanel.Status.waiting("待放置");
            if(world==null || !activeView.equals(view)) return EffectPanel.Status.OFF;
            return EffectPanel.Status.live(view.equals("front")?"9×5":"运行中");
        },()->{
            if(ParticleResourceScheduler.guard.cooling(System.nanoTime())) return "请等粒子保护结束";
            if(view.equals("front")) request(40,view); else request(6,view,UeMaterial.Lighting.UNLIT);
            return "已请求放置";
        },()->stop(settings));
    }
    void stop(PrismSettings settings) {
        next=null; world=null; activeView=""; bridge.stop(); settings.compareGrid(-1);
    }

    void draw(PrismGraph.Frame frame) { bridge.render(frame); }
    private static final String[] LABELS={"A 原始", "B 仅抗锯齿", "C 仅补光", "D 补光和抗锯齿",
        "E 固定曝光", "F 自动曝光", "G 固定曝光和泛光", "H 自动曝光和泛光"};
    static void labels(net.minecraft.client.gui.GuiGraphicsExtractor g, PrismSettings.Snapshot s) {
        if (!s.lightPanels() && !s.postPanels()) return;
        var font=Minecraft.getInstance().font;
        int w=g.guiWidth()/2, h=g.guiHeight()/2;
        g.fill(w,0,w+1,h*2,0xaa79c7cb);
        g.fill(0,h,w*2,h+1,0xaa79c7cb);
        for (int i=0;i<4;i++) {
            int x=5+(i%2)*w, y=5+(i/2)*h;
            String label=LABELS[i+(s.postPanels()?4:0)];
            g.fill(x,y,x+font.width(label)+8,y+14,0xda102033);
            g.text(font,label,x+4,y+3,0xffa6f1ec,false);
        }
    }
    int request(int distance, String view) {
        return request(distance, view, UeMaterial.Lighting.LEGACY);
    }
    int request(int distance, String view, UeMaterial.Lighting mode) {
        next = new Request(distance, view, mode);
        return 1;
    }
    int compare(int group) {
        return request(-1, Integer.toString(group));
    }
    void tick(Minecraft mc, boolean inWorld, boolean ready, boolean enabled, PrismSettings settings) {
        if (!inWorld || (world != null && world != mc.level)) next = null;
        if (world != null && (!inWorld || !enabled || world != mc.level)) {
            settings.compareGrid(-1);
            world = null;
            bridge.stop();
        }
        if (!ready || next == null) return;
        Request request = next;
        next = null;
        if (request.distance == -1) {
            int group = Integer.parseInt(request.view);
            if (group >= 0 && world == null) {
                PreviewControls.warn("请先用 /prismweave grid 放置测试阵列");
                return;
            }
            if (group >= 0 && settings.get(PrismSettings.Key.QUALITY) == 0) {
                PreviewControls.warn("光影对照需要先开启世界光影，普通阵列可继续预览");
                return;
            }
            settings.compareGrid(group);
            String label=switch (group) {
                case -1 -> "已退出对照，恢复原画面设置";
                case PrismSettings.LIGHT_PANELS -> "同帧 A～D · 横向开抗锯齿，纵向开屏幕补光";
                case PrismSettings.POST_PANELS -> "同帧 E～H · 横向开自动曝光，纵向开泛光";
                default -> LABELS[group];
            };
            String fixed=group < 0 ? "" : (group < 4 || group==PrismSettings.LIGHT_PANELS ?
                " · 固定曝光，无泛光" : " · 补光和粒子抗锯齿开启") + " · /prismweave grid compare off 恢复";
            mc.player.sendSystemMessage(Component.literal("棱光 · " + label + fixed));
            return;
        }
        settings.compareGrid(-1);
        if (request.distance == 0) {
            bridge.stop();
            world = null;
            mc.player.sendOverlayMessage(Component.literal("粒子阵列已关闭"));
            return;
        }
        if (!enabled) {
            PreviewControls.warn("绘制已暂停，请按 J 重选当前画质后再放置阵列");
            return;
        }
        var eye = mc.player.getEyePosition();
        var center = PreviewControls.target(mc, request.distance);
        boolean stress=request.view.equals("lamp_stress");
        if (request.view.equals("lamp") || stress) {
            if (center == null || eye.distanceTo(center) >= request.distance - .05) {
                PreviewControls.warn("请退到墙面或地面前 2～6 格，瞄准方块再放置双灯");
                return;
            }
            var face=mc.player.pick(request.distance,1,false);
            if (!(face instanceof net.minecraft.world.phys.BlockHitResult block)) return;
            var normal=block.getDirection();
            var out=new Vec3(normal.getStepX(),normal.getStepY(),normal.getStepZ());
            var origin=block.getLocation().add(out.scale(.65));
            var axis=normal.getStepX()!=0 ? new Vec3(0,0,1) : new Vec3(1,0,0);
            var up=normal.getStepY()!=0 ? new Vec3(0,0,1) : new Vec3(0,1,0);
            bridge.playSource((seconds,sink)->{
                double phase=seconds*Math.PI*.65;
                // 故意先提交超过灯数上限的弱光，让两颗主灯排在最后。
                if (stress) for (int k=0;k<16;k++) {
                    double a=k*Math.PI/8;
                    var ring=axis.scale(1.8*Math.cos(a)).add(up.scale(1.15*Math.sin(a)));
                    float power=(float)(.05+.035*Math.cos(a-phase));
                    sink.accept(new NiagaraClip.Sprite(k+2,(float)-ring.z*100,(float)ring.x*100,(float)ring.y*100,
                        10,10,0,power,power,power,1));
                }
                var offset=axis.scale(1.1*Math.cos(phase)).add(up.scale(.65*Math.sin(phase)));
                for (int i=0;i<2;i++) {
                    float sign=i==0 ? 100 : -100;
                    sink.accept(new NiagaraClip.Sprite(i,(float)-offset.z*sign,(float)offset.x*sign,(float)offset.y*sign,
                        24,24,0,i==0?4:.10f,i==0?.62f:1.7f,i==0?.10f:4,1));
                }
            },origin,UeMaterial.lantern());
            world=mc.level; activeView=request.view;
            String hint=settings.get(PrismSettings.Key.PARTICLE_LIGHTS)==0?"请在光照采样中开启粒子照亮方块与模型":
                stress?"16 颗弱灯先提交，观察最后两颗主灯的双色光斑":"观察墙面或地面上的双色光斑";
            mc.player.sendSystemMessage(Component.literal("棱光 · "+hint+" · /prismweave grid stop 关闭"));
            return;
        }
        if (center == null || eye.distanceTo(center) < request.distance - .05) {
            PreviewControls.warn("前方有遮挡，请面向开阔天空再放置 " + request.distance + " 格阵列");
            return;
        }
        var forward = mc.player.getLookAngle();
        double h = Math.hypot(forward.x, forward.z);
        double rx = h < 1e-7 ? 1 : -forward.z/h;
        double rz = h < 1e-7 ? 0 : forward.x/h;
        var right = new Vec3(rx,0,rz);
        var up = new Vec3(-rz*forward.y, h, rx*forward.y);
        bridge.playSource(new Grid(request, right, up, forward), center, UeMaterial.grid(request.mode));
        String mode = switch (request.mode) {
            case LEGACY -> "原版对照";
            case UNLIT -> "稳定自发光";
            case LIT -> "环境受光";
        };
        world = mc.level; activeView="front";
        String label = switch (request.view) {
            case "side" -> "侧看 60°";
            case "above" -> "俯看 55°";
            case "below" -> "仰看 35°";
            case "orbit" -> "往返环绕";
            default -> "正面";
        };
        mc.player.sendSystemMessage(Component.literal("棱光 · 9×5 高速阵列 · " + request.distance + " 格 · " + label + " · " + mode + " · /prismweave grid stop 关闭"));
    }

    private static final int[][] PATH = {{0,0,0},{4,0,0},{-4,0,0},{0,3,-3},{0,-3,3},
        {3,2,3},{-3,-2,-3},{0,0,4},{0,0,0}};
    private record Grid(Request request, Vec3 right, Vec3 up, Vec3 forward) implements NiagaraBridge.SpriteSource {
        @Override public void sample(double seconds, Consumer<NiagaraClip.Sprite> output) {
            double phase = (seconds % 2) * 4;
            int segment = (int)phase;
            int[] a = PATH[segment], b = PATH[segment+1];
            double f = phase-segment;
            double dx = a[0]+f*(b[0]-a[0]), dy = a[1]+f*(b[1]-a[1]), dz = a[2]+f*(b[2]-a[2]);
            double yaw = switch (request.view) {
                case "side" -> 60;
                case "below" -> -30;
                case "orbit" -> 55*(1-Math.abs(seconds%4-2));
                default -> 0;
            };
            double pitch = switch (request.view) {
                case "above" -> 55;
                case "below" -> -35;
                case "orbit" -> 20;
                default -> 0;
            };
            double sa=Math.sin(Math.toRadians(yaw)), ca=Math.cos(Math.toRadians(yaw));
            double sb=Math.sin(Math.toRadians(pitch)), cb=Math.cos(Math.toRadians(pitch));
            double step=request.distance/16.0;
            int id=0;
            for (int row=-2;row<=2;row++) for (int col=-4;col<=4;col++) {
                double x=col*step+dx, y=row*step+dy;
                double u=ca*x-sa*dz, back=sa*x+ca*dz;
                double v=cb*y-sb*back, w=sb*y+cb*back;
                // 旋转至放置时的视角，再按 NiagaraClip 的前、右、上顺序换为厘米。
                float north=(float)(-100*(right.z*u+up.z*v-forward.z*w));
                float east=(float)(100*(right.x*u+up.x*v-forward.x*w));
                float height=(float)(100*(up.y*v-forward.y*w));
                output.accept(new NiagaraClip.Sprite(id++,north,east,height,4.8f,4.8f,0,48,56,64,1));
            }
        }
    }
}
