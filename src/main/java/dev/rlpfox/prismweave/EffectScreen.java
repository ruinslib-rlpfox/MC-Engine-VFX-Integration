package dev.rlpfox.prismweave;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import static com.mojang.blaze3d.platform.InputConstants.*;
import dev.rlpfox.prismweave.EffectPanel.Mode;
import dev.rlpfox.prismweave.EffectPanel.Status;

/** 靠左的快速预览面板。状态跟随鼠标或键盘焦点，总开关作用于整个列表。 */
final class EffectScreen extends Screen {
    private static final int TEXT=0xfff4f6ff, MUTED=0xffc5d0e2, MINT=0xff76e5ca, WARM=0xffffc283, PINK=0xffffa2aa;
    private final EffectPanel panel;
    private final Status[] states;
    private final float[] slides;
    private EffectPanel.Layout box;
    private int focus, held=-1, first;
    private double grip=-1;
    private boolean keyboard;
    private long lastFrame, noticeUntil;
    private String notice="";

    EffectScreen(EffectPanel panel) {
        super(Component.literal("棱光 · 特效开关"));
        this.panel=panel;
        states=new Status[panel.rows.size()];
        slides=new float[states.length];
    }
    @Override protected void init() {
        box=EffectPanel.Layout.fit(width,height,Math.min(states.length,Math.clamp((height-96)/19,1,10)));
        first=Math.min(first,limit());
        reveal(); grip=-1; lastFrame=0;
    }
    @Override public boolean isPauseScreen() { return false; }
    @Override public void extractBackground(GuiGraphicsExtractor g,int x,int y,float partial) {}
    private int limit() { return states.length-box.count(); }
    private void reveal() {
        if(focus<states.length) first=Math.clamp(first,Math.max(0,focus-box.count()+1),Math.min(limit(),focus));
    }
    private void scroll(int start) {
        first=Math.clamp(start,0,limit());
        focus=first; keyboard=false; noticeUntil=0;
    }
    private int hit(double mx,double my) {
        int local=box.hit(mx,my);
        if(local<0) return -1;
        return local>=box.count()?states.length+local-box.count():first+local;
    }
    private static void pill(GuiGraphicsExtractor g,int x,int y,int w,int h,int radius,int color) {
        int r=Math.min(radius,Math.min(w,h)/2);
        if(h>2*r) g.fill(x,y+r,x+w,y+h-r,color);
        for(int i=0;i<r;i++) {
            double dy=r-i-.5;
            int inset=r-(int)Math.round(Math.sqrt(r*r-dy*dy));
            g.fill(x+inset,y+i,x+w-inset,y+i+1,color);
            g.fill(x+inset,y+h-1-i,x+w-inset,y+h-i,color);
        }
    }
    private void text(GuiGraphicsExtractor g,String s,int x,int cy,int color) { g.text(font,s,x,cy-4,color,true); }
    private void right(GuiGraphicsExtractor g,String s,int x,int cy,int color) { text(g,s,x-font.width(s),cy,color); }
    private void center(GuiGraphicsExtractor g,String s,int x,int cy,int color) { text(g,s,x-font.width(s)/2,cy,color); }
    private String fit(String s,int width) {
        return font.width(s)<=width?s:font.plainSubstrByWidth(s,Math.max(0,width-font.width("...")))+"...";
    }
    private void row(GuiGraphicsExtractor g,int i,boolean hot) {
        var entry=panel.rows.get(i); var state=states[i];
        int x=box.left(),y=box.top()+(i-first)*box.step(),w=box.rowWidth(),h=box.step()-2;
        int cy=y+h/2;
        boolean on=state.enabled();
        pill(g,x,y,w,h,4,hot?0x80426a82:on?0x47318581:0x16c8d2ee);
        pill(g,x+5,cy-5,3,10,1,entry.color());
        text(g,fit(entry.name(),w-50),x+13,cy,hot || on?TEXT:MUTED);
        int sx=x+w-32;
        int rail=on?(state.mode()==Mode.WAIT?WARM:MINT):hot?0xff71819c:0xff50607a;
        pill(g,sx,cy-6,26,12,6,rail);
        pill(g,sx+2+Math.round(14*slides[i]),cy-4,8,8,4,on?0xff15293a:TEXT);
    }
    private String detail(int i) {
        var state=states[i];
        return switch(state.mode()) {
            case LIVE -> "已开 · "+state.detail();
            case WAIT -> "等待 · "+state.detail();
            case FAULT -> "异常 · "+state.detail();
            case OFF -> switch(panel.rows.get(i).name()) {
                case "骨骼动作残影" -> "未开 · 回放过去的姿势";
                case "动态拖尾" -> "未开 · 跟随两根骨骼";
                case "空间扭曲" -> "未开 · 需开启世界光影";
                case "动态骨骼物理" -> "未开 · 右键切换多层衣摆";
                case "月蚀星河神域" -> "未开 · 月光引力 10 秒循环";
                case "临时摆尾演示" -> "未开 · 右键高速甩尾";
                case "分层玻璃" -> "未开 · 清透与磨砂对照";
                case "拉丝金属","蓄力流光","动作骨骼灯" -> "未开 · 切换模型外观";
                case "本地外观配方" -> "未开 · 读取 look.json";
                case "模型挂点" -> "未开 · 需已配挂点";
                case "双色双灯","多灯压力测试" -> "未开 · 瞄准 2～6 格内方块";
                case "高速粒子阵列" -> "未开 · 面向开阔天空";
                default -> "未开启";
            };
        };
    }
    @Override public void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float partial) {
        long now=System.nanoTime();
        float ease=lastFrame==0?1:1-(float)Math.exp(-Math.max(0,now-lastFrame)*2.2e-8);
        lastFrame=now;
        int live=0;
        for(int i=0;i<states.length;i++) {
            states[i]=panel.rows.get(i).status();
            boolean on=states[i].enabled();
            slides[i]+=((on?1:0)-slides[i])*ease;
            if(on) live++;
        }
        int hover=grip>=0?-1:keyboard?focus:hit(mx,my);
        int x=box.x(),y=box.y(),w=box.width(),r=box.right();
        // 只画一层 70% 不透明度的底板，面板外保留原始游戏画面。
        pill(g,x,y,w,box.height(),9,0xb310192b);
        pill(g,x+9,y+8,3,10,1,MINT);
        text(g,"棱光",x+17,y+13,MINT); text(g,"特效开关",x+42,y+13,TEXT);
        right(g,"已开 "+live+"/"+states.length,r-31,y+13,MINT);
        int cx=r-15;
        pill(g,cx-10,y+3,20,20,5,hover==states.length+1?0xcc863848:0x324d607d);
        for(int i=-4;i<=4;i++) {
            g.fill(cx+i,y+13+i,cx+i+1,y+14+i,TEXT);
            g.fill(cx+i,y+13-i,cx+i+1,y+14-i,TEXT);
        }
        text(g,"特效名称",box.left()+12,box.top()-9,MUTED);
        center(g,"开关",box.left()+box.rowWidth()-19,box.top()-9,MUTED);
        for(int i=first;i<first+box.count();i++) row(g,i,hover==i);
        if(limit()>0) {
            pill(g,r-10,box.top(),4,box.track(),2,0x77020b1b);
            pill(g,r-10,box.thumbY(first,states.length),4,box.thumb(states.length),2,
                grip>=0 || box.onBar(mx,my)?MINT:0xffa4b7cb);
        }
        int foot=box.bottom()-14;
        boolean stopHot=hover==states.length;
        pill(g,r-67,foot-9,59,18,5,stopHot?0xdd803747:0x99542c3b);
        center(g,"全部关闭",r-38,foot,stopHot?TEXT:PINK);
        int ink=MUTED;
        String status="移到特效上查看状态";
        if(hover>=0 && hover<states.length) {
            ink=switch(states[hover].mode()) { case WAIT -> WARM; case FAULT -> PINK; case LIVE -> MINT; default -> MUTED; };
            status=detail(hover);
        } else if(stopHot) status="关闭所有特效和模型预览";
        else if(grip>=0) status=(first+1)+" – "+(first+box.count())+" / "+states.length;
        pill(g,box.left(),foot-28,w-16,16,4,0x58000919);
        text(g,"状态",x+14,foot-20,MINT);
        text(g,fit(status,w-48),x+35,foot-20,ink);
        boolean cooling=ParticleResourceScheduler.guard.cooling(now);
        String message=now<noticeUntil?notice:cooling?"粒子保护中，请稍候":
            "滚轮浏览 · "+PreviewControls.Action.EFFECTS.shortcut()+" / Esc 收起";
        if(!cooling && now>=noticeUntil && hover>=0 && hover<states.length && panel.rows.get(hover).cycle()!=null)
            message="左键开关 · 右键换档";
        text(g,fit(message,w-80),x+10,foot,cooling?WARM:now<noticeUntil?TEXT:MUTED);
    }
    private void activate(int index) {
        if(index<0) return;
        if(index==states.length+1) { onClose(); return; }
        focus=index;
        if(index==states.length) {
            panel.stopAll.run(); notice="已全部关闭";
        } else notice=panel.rows.get(index).toggle();
        noticeUntil=System.nanoTime()+2_500_000_000L;
    }
    @Override public void mouseMoved(double x,double y) { keyboard=false; }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        if(dy==0 || grip>=0) return false;
        scroll(first+(dy<0?1:-1)*Math.max(1,(int)Math.round(Math.abs(dy)))); return true;
    }
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean twice) {
        if(PreviewControls.Action.EFFECTS.key.matchesMouse(event)) { onClose(); return true; }
        if(event.button()==MOUSE_BUTTON_RIGHT) {
            int i=hit(event.x(),event.y());
            if(i<0 || i>=states.length || panel.rows.get(i).cycle()==null) return false;
            focus=i; keyboard=false; notice=panel.rows.get(i).cycle().get();
            noticeUntil=System.nanoTime()+1_600_000_000L;
            return true;
        }
        if(event.button()!=MOUSE_BUTTON_LEFT) return false;
        keyboard=false;
        if(limit()>0 && box.onBar(event.x(),event.y())) {
            double offset=event.y()-box.thumbY(first,states.length);
            int size=box.thumb(states.length);
            grip=offset>=0 && offset<size?offset:size*.5;
            return mouseDragged(event,0,0);
        }
        activate(hit(event.x(),event.y())); return true;
    }
    @Override public boolean mouseDragged(MouseButtonEvent event,double dx,double dy) {
        if(grip<0) return false;
        scroll(box.scrollTo(event.y()-grip,states.length)); return true;
    }
    @Override public boolean mouseReleased(MouseButtonEvent event) {
        if(event.button()!=MOUSE_BUTTON_LEFT || grip<0) return false;
        grip=-1; return true;
    }
    @Override public boolean keyPressed(KeyEvent event) {
        int k=event.key();
        if(k==KEY_ESCAPE || PreviewControls.Action.EFFECTS.key.matches(event)) { onClose(); return true; }
        if(k==KEY_LEFT || k==KEY_RIGHT || k==KEY_PAGEUP || k==KEY_PAGEDOWN) {
            scroll(first+(k==KEY_LEFT || k==KEY_PAGEUP?-1:1)*box.count()); keyboard=true; return true;
        }
        if(k==KEY_UP || k==KEY_DOWN || k==KEY_TAB) {
            int dir=k==KEY_UP || k==KEY_TAB && (event.modifiers()&MOD_SHIFT)!=0?-1:1;
            focus=keyboard?Math.floorMod(focus+dir,states.length+1):dir>0?first:first+box.count()-1;
            reveal(); keyboard=true; return true;
        }
        if(k==KEY_SPACE || k==KEY_RETURN || k==KEY_NUMPADENTER) {
            if(held==-1) { held=k; keyboard=true; activate(focus); }
            return true;
        }
        return super.keyPressed(event);
    }
    @Override public boolean keyReleased(KeyEvent event) {
        if(event.key()==held) { held=-1; return true; }
        return super.keyReleased(event);
    }
}
