package dev.rlpfox.prismweave;

import com.mojang.blaze3d.Blaze3D;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

import static com.mojang.blaze3d.platform.InputConstants.*;

/** 两个标签各自保留选择，只有应用时才把两个路径一次性交给预览器。 */
final class ModelPickerScreen extends Screen {
    private static final int ROW=20, TOP=76, WHITE=0xffffffff, DIM=0xffc4c7cd, MINT=0xffa0f3cb;
    private static final String[] SIDE={"UE","Unity"};
    private static int lastMask=1, lastSide;
    private record Item(Path path,String label) {}
    private static final class Tab {
        final List<Item> items=new ArrayList<>();
        Path applied,selected;
        int scroll;
        Tab(int side) { applied=selected=GlbPreview.selectedPath(side); }
        int index(Path path) {
            for(int i=0;i<items.size();i++) if(Objects.equals(items.get(i).path,path)) return i;
            return -1;
        }
        void include(Path path,String prefix) {
            if(path!=null && index(path)<0) items.addFirst(new Item(path,prefix+name(path)));
        }
        boolean changed() { return !Objects.equals(selected,applied); }
    }
    private final PrismScreen parent;
    private final Tab[] tabs={new Tab(0),new Tab(1)};
    private int side,appliedMask;
    private boolean enabled,both,applying,scanning,focused;
    private String notice="";
    private int left,right,bottom,grip=-1;

    ModelPickerScreen(PrismScreen parent,int preferred) {
        super(Component.literal("模型"));
        this.parent=parent;
        appliedMask=GlbPreview.previewMask();
        enabled=appliedMask!=0;
        int mask=enabled?appliedMask:lastMask;
        both=mask==3;
        side=both?(enabled?preferred:lastSide):mask==2?1:0;
    }
    private Tab tab() { return tabs[side]; }
    private int mask() { return both?3:1<<side; }
    @Override public boolean isPauseScreen() { return false; }
    @Override public void extractBackground(GuiGraphicsExtractor g,int x,int y,float partial) {}
    @Override protected void init() {
        left=Math.max(14,(width-308)/2); right=width-left;
        bottom=height-88; grip=-1;
        focused=minecraft.isWindowActive();
        if(tab().items.isEmpty()) refresh(); else for(var t:tabs) reveal(t);
    }
    private static Path folder() throws IOException {
        var dir=FMLPaths.CONFIGDIR.get().resolve("prismweave/models");
        if(Files.isSymbolicLink(dir.getParent()) || Files.isSymbolicLink(dir)) throw new IOException();
        return Files.createDirectories(dir);
    }
    private static boolean glb(Path p) {
        return p.getFileName()!=null && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".glb");
    }
    private static String name(Path p) { return p.getFileName().toString().replaceAll("[\\p{Cntrl}§]"," "); }
    private void openFolder() {
        try { Blaze3D.openPath(folder()); notice="根目录共用，专用模型放入 UE 或 Unity 子文件夹"; }
        catch(IOException | RuntimeException ex) { notice="请手动打开 config/prismweave/models"; }
    }
    @Override public void tick() {
        boolean active=minecraft.isWindowActive();
        if(active && !focused && !applying) refresh();
        focused=active;
    }
    // 仅读一层文件名，不跟随链接，不解析 GLB。两个标签共享根目录条目。
    private static boolean scan(Path dir,String prefix,List<Item> list) throws IOException {
        if(Files.isSymbolicLink(dir)) throw new IOException();
        try(var files=Files.newDirectoryStream(dir)) {
            for(var path:files) {
                if(!glb(path) || !Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)) continue;
                if(list.size()>=4096) return false;
                list.add(new Item(path,prefix+name(path)));
            }
        }
        return true;
    }
    private void refresh() {
        if(scanning || applying) return;
        scanning=true; notice=""; grip=-1;
        Thread.startVirtualThread(()->{
            var shared=new ArrayList<Item>();
            var lists=List.of(new ArrayList<Item>(),new ArrayList<Item>());
            String message="";
            try {
                var dir=folder();
                if(!scan(dir,"",shared)) message="共用目录仅显示前 4096 个模型";
            } catch(IOException | RuntimeException ex) { message="无法读取模型文件夹，请检查权限后按 F5"; }
            shared.sort(Comparator.comparing(Item::label,String.CASE_INSENSITIVE_ORDER));
            for(int i=0;i<2;i++) {
                var list=lists.get(i);
                try {
                    var dir=folder().resolve(SIDE[i]);
                    if(!Files.exists(dir,LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(dir);
                    if(!scan(dir,SIDE[i]+" / ",list)) message=SIDE[i]+" 目录仅显示前 4096 个模型";
                } catch(IOException | RuntimeException ex) { message=SIDE[i]+" 专用文件夹不可用"; }
                list.sort(Comparator.comparing(Item::label,String.CASE_INSENSITIVE_ORDER));
                list.addAll(shared);
                list.add(new Item(null,"默认模型"));
                try {
                    for(var e:GlbPreview.library().read(i).entries()) list.add(new Item(e.path(),"素材库 · "+e.name()));
                } catch(IOException | RuntimeException ex) { if(message.isEmpty()) message=SIDE[i]+" 素材库读取失败"; }
            }
            String result=message;
            minecraft.execute(()->{
                scanning=false;
                if(minecraft.gui.screen()!=this) return;
                for(int i=0;i<2;i++) {
                    var t=tabs[i]; t.items.clear(); t.items.addAll(lists.get(i));
                    t.include(t.applied,"当前 · "); t.include(t.selected,"临时 · "); reveal(t);
                }
                notice=result;
            });
        });
    }
    @Override public void onFilesDrop(List<Path> files) {
        if(locked()) return;
        if(files.size()!=1 || !glb(files.getFirst()) || !Files.isRegularFile(files.getFirst(),LinkOption.NOFOLLOW_LINKS)) {
            notice="一次拖入一个 .glb，组合包请用「模型设置」"; return;
        }
        var t=tab(); var path=files.getFirst();
        t.include(path,"临时 · "); select(t.index(path)); reveal(t);
        notice=SIDE[side]+" 临时选择 · 保留原文件，点应用加载";
    }
    private boolean locked() { return applying || scanning || GlbPreview.busy(); }
    private boolean changed() {
        return (enabled?mask():0)!=appliedMask || tabs[0].changed() || tabs[1].changed();
    }
    private void select(int i) { tab().selected=tab().items.get(i).path; enabled=true; notice=""; }
    private void switchTab(int target) { side=target; grip=-1; notice=""; }
    private void toggle() { enabled=!enabled; notice=""; }
    private void apply(boolean close) {
        if(locked()) return;
        if(!changed()) { if(close) onClose(); return; }
        applying=true;
        GlbPreview.applyPicker(minecraft,mask(),new Path[]{tabs[0].selected,tabs[1].selected},enabled,
            error->{ applying=false; notice=error; },()->{
                applying=false;
                for(var t:tabs) t.applied=t.selected;
                lastMask=mask(); lastSide=side; appliedMask=enabled?lastMask:0;
                notice=enabled?(both?"UE 和 Unity":SIDE[side])+" 已应用 · 返回游戏查看模型":"已关闭模型预览";
                if(close && minecraft.gui.screen()==this) onClose();
            });
    }
    @Override public void onClose() { if(!applying) minecraft.gui.setScreen(parent); }

    private int span() { return Math.max(1,bottom-TOP); }
    private int limit(Tab t) { return Math.max(0,t.items.size()*ROW-span()); }
    private int thumb() { return Math.max(12,span()*span()/Math.max(1,tab().items.size()*ROW)); }
    private int thumbY() { return TOP+(int)((long)tab().scroll*(span()-thumb())/Math.max(1,limit(tab()))); }
    private void reveal(Tab t) {
        int y=t.index(t.selected)*ROW;
        if(y<t.scroll) t.scroll=y;
        else if(y+ROW>t.scroll+span()) t.scroll=y+ROW-span();
        t.scroll=Math.clamp(t.scroll,0,limit(t));
    }
    private record Rect(int x,int y,int w,int h) {
        boolean has(double mx,double my) { return mx>=x && mx<x+w && my>=y && my<y+h; }
        void paint(GuiGraphicsExtractor g,int edge,int fill) {
            g.fill(x,y,x+w,y+h,fill);
            g.fill(x,y,x+w,y+1,edge); g.fill(x,y+h-1,x+w,y+h,edge);
            g.fill(x,y+1,x+1,y+h-1,edge); g.fill(x+w-1,y+1,x+w,y+h-1,edge);
        }
    }
    private enum Button { POWER,UE,UNITY,BOTH,FOLDER,SETTINGS,CANCEL,APPLY,DONE }
    private Rect bounds(Button b) {
        if(b==Button.POWER) return new Rect(left,31,right-left,19);
        if(b==Button.BOTH) return new Rect(left,bottom+2,right-left,18);
        boolean tab=b==Button.UE || b==Button.UNITY;
        boolean upper=b==Button.FOLDER || b==Button.SETTINGS;
        int n=tab || upper?2:3,i=b.ordinal()-(tab?Button.UE:upper?Button.FOLDER:Button.CANCEL).ordinal();
        int step=right-left+4,x=left+i*step/n;
        return new Rect(x,tab?53:height-(upper?46:22),left+(i+1)*step/n-4-x,tab?19:20);
    }
    private boolean active(Button b) {
        return switch(b) {
            case CANCEL,FOLDER -> !applying;
            case APPLY -> !locked() && changed();
            case SETTINGS -> !locked() && !changed();
            default -> !locked();
        };
    }
    private void press(Button b) {
        if(!active(b)) { if(b==Button.SETTINGS && changed()) notice="请先应用选择，再打开模型设置"; return; }
        switch(b) {
            case POWER -> toggle();
            case UE -> switchTab(0);
            case UNITY -> switchTab(1);
            case BOTH -> { both=!both; if(both) enabled=true; notice=""; }
            case FOLDER -> openFolder();
            case SETTINGS -> parent.modelSettings(side);
            case CANCEL -> onClose();
            case APPLY -> apply(false);
            case DONE -> apply(true);
        }
    }
    private void center(GuiGraphicsExtractor g,String text,int x,int y,int w,int color) {
        if(font.width(text)>w) text=font.plainSubstrByWidth(text,Math.max(0,w-font.width("...")))+"...";
        g.text(font,text,x-font.width(text)/2,y-4,color,true);
    }
    @Override public void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float delta) {
        int mid=width/2,w=right-left;
        g.fill(0,0,width,height,0x5105070c);
        g.fill(0,28,width,bottom+37,0x6403070f);
        g.fill(0,27,width,28,0xaaf0f4ff); g.fill(0,bottom+37,width,bottom+38,0xaff0f4ff);
        center(g,"模型",mid,7,w,WHITE);
        center(g,changed()?"选择 · 待应用":"选择",mid,20,w,changed()?0xffffdc9c:DIM);
        for(var b:Button.values()) {
            var r=bounds(b); boolean live=active(b),hover=live && r.has(mx,my);
            String label=switch(b) {
                case POWER -> enabled?"模型：已启用":"模型：已禁用";
                case UE -> tabs[0].changed()?"UE *":"UE";
                case UNITY -> tabs[1].changed()?"Unity *":"Unity";
                case BOTH -> "同时显示两个模型";
                case FOLDER -> "打开模型文件夹...";
                case SETTINGS -> "模型设置...";
                case CANCEL -> "取消";
                case APPLY -> applying?"加载中...":"应用";
                case DONE -> "完成";
            };
            boolean current=b==Button.UE && side==0 || b==Button.UNITY && side==1;
            boolean accent=live && (current || b==Button.BOTH && both || b==Button.POWER && enabled || b==Button.APPLY);
            r.paint(g,hover?WHITE:!live?0x66ffffff:accent?MINT:0xb0ffffff,hover?0xc5253442:accent?0xa0123e38:0x87050b14);
            if(current) g.fill(r.x+1,r.y+r.h-3,r.x+r.w-1,r.y+r.h-1,MINT);
            if(b==Button.BOTH) {
                int x=mid-font.width(label)/2-16;
                new Rect(x,r.y+4,10,10).paint(g,live?WHITE:DIM,0xaa03080e);
                if(both) g.fill(x+2,r.y+6,x+8,r.y+12,MINT);
            }
            center(g,label,r.x+r.w/2,r.y+r.h/2,r.w-8,!live?0xff909398:accent?MINT:WHITE);
        }
        var t=tab();
        g.enableScissor(left,TOP,right,bottom);
        for(int i=t.scroll/ROW;i<t.items.size();i++) {
            int y=TOP+i*ROW-t.scroll; if(y>=bottom) break;
            var item=t.items.get(i); var r=new Rect(left,y,w,ROW);
            boolean chosen=Objects.equals(item.path,t.selected),over=my>=TOP && my<bottom && r.has(mx,my);
            if(chosen) r.paint(g,WHITE,0xe5000000);
            else if(over) r.paint(g,0x87ffffff,0x78000000);
            if((appliedMask&(1<<side))!=0 && Objects.equals(item.path,t.applied)) g.fill(left+5,y+5,left+7,y+15,MINT);
            center(g,item.label,mid,y+10,w-22,chosen || over?WHITE:DIM);
        }
        g.disableScissor();
        if(limit(t)>0) {
            g.fill(right+4,TOP,right+8,bottom,0x88000000);
            g.fill(right+4,thumbY(),right+8,thumbY()+thumb(),grip>=0?WHITE:0xffc6c9cd);
        }
        var progress=GlbPreview.progress();
        String hint=progress!=null?progress.percent()+"% · "+progress.stage():scanning?"正在读取模型列表...":
            !notice.isEmpty()?notice:changed()?(!enabled?"关闭模型预览":both?"并排显示 UE 和 Unity":"只显示 "+SIDE[side])+" · 点应用确认":"拖入 .glb 临时预览  ·  F5 刷新";
        center(g,hint,mid,bottom+29,width-14,notice.isEmpty()?DIM:WHITE);
        if(progress!=null) g.fill(left,bottom+36,left+w*progress.percent()/100,bottom+38,MINT);
    }
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean twice) {
        if(event.button()!=MOUSE_BUTTON_LEFT) return false;
        double x=event.x(),y=event.y();
        for(var b:Button.values()) if(bounds(b).has(x,y)) { press(b); return true; }
        var t=tab();
        if(y>=TOP && y<bottom) {
            if(x>=right && x<right+12 && limit(t)>0) {
                grip=y>=thumbY() && y<thumbY()+thumb()?(int)y-thumbY():thumb()/2;
                return mouseDragged(event,0,0);
            }
            int i=((int)y-TOP+t.scroll)/ROW;
            if(!locked() && x>=left && x<right && i<t.items.size()) select(i);
        }
        return true;
    }
    @Override public boolean mouseDragged(MouseButtonEvent event,double dx,double dy) {
        if(grip<0) return false;
        tab().scroll=(int)Math.round(limit(tab())*Math.clamp((event.y()-TOP-grip)/Math.max(1,span()-thumb()),0,1));
        return true;
    }
    @Override public boolean mouseReleased(MouseButtonEvent event) { grip=-1; return true; }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        var t=tab(); t.scroll=Math.clamp(t.scroll-(int)Math.round(dy*ROW),0,limit(t)); return true;
    }
    @Override public boolean keyPressed(KeyEvent event) {
        int k=event.key();
        if(k==KEY_ESCAPE || PreviewControls.Action.MENU.key.matches(event)) { onClose(); return true; }
        if(locked()) return true;
        var t=tab();
        if(k==KEY_F5) refresh();
        else if(k==KEY_SPACE) toggle();
        else if(k==KEY_LEFT || k==KEY_RIGHT) switchTab(k==KEY_LEFT?0:1);
        else if(k==KEY_RETURN || k==KEY_NUMPADENTER) apply(false);
        else if((k==KEY_UP || k==KEY_DOWN) && !t.items.isEmpty()) {
            select(Math.clamp(t.index(t.selected)+(k==KEY_UP?-1:1),0,t.items.size()-1)); reveal(t);
        } else return super.keyPressed(event);
        return true;
    }
}
