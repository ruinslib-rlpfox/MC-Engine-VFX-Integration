package dev.rlpfox.prismweave;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import dev.rlpfox.prismweave.PreviewControls.Action;
import dev.rlpfox.prismweave.PrismSettings.Key;
import static dev.rlpfox.prismweave.PrismSettings.MODES;
import static com.mojang.blaze3d.platform.InputConstants.*;

/** 绘制与命中共享同一组行坐标。控件只改设置，不能直接操作渲染线程的纹理。 */
final class PrismScreen extends PanelInputScreen {
    private final boolean particles;
    private final String[] tabs;
    private static final String[] AA={"关闭","快速 FXAA","时间 TAA"};
    private final int[] positions;
    private final float[] switches=new float[Key.values().length];
    private long lastDraw;
    private float ease;
    private float indicator;
    private boolean scrollDrag;
    private int thumbOffset;
    private static final String[] COLORS={"樱粉","雾蓝","薄荷","杏黄"};
    private static final int[] INKS={0xffffd2ce,0xffbcdcff,0xffb7ebd0,0xffffdfad};
    private static final int TEXT=0xfff6efed, MUTED=0xffc0b7b7, DARK=0xff251f21;
    private static final int ROW=21, HEAD=22, GAP=6;
    private enum Kind { TOGGLE, SLIDER, CHOICE, ACTION, INFO, VIDEO, RESET, PRESETS, LIVE, MODEL, STUDIO }
    private record Row(Kind kind,String label,Key key,Action action,String hint,String command) {
        Row(Kind kind,String label,Key key,Action action,String hint) { this(kind,label,key,action,hint,null); }
    }
    private static final int MODEL_TAB=5;
    private int dropSide, timelineSide;
    private boolean timeline, scrubbing, poseEditing;
    private final int[] selectedBone=new int[2];
    private int editAxis;
    private boolean graph, handles;
    private int handle;
    private Object gesture;
    private boolean multi;
    private int layerIndex;
    private void clipboard(boolean paste,boolean whole) {
        var asset=GlbPreview.editor(timelineSide); var c=GlbPreview.cursor(minecraft,timelineSide);
        if(!poseEditing || asset==null || c==null) return;
        var nodes=multi?marked.get(timelineSide):java.util.Set.of(asset.bones().get(selectedBone[timelineSide]%asset.bones().size()));
        handles=false; dragFrame=-1; GlbPreview.transport(minecraft,true,c.advance(0));
        editNotice=paste?asset.edits.paste(c,nodes):asset.edits.copy(c,nodes,whole);
    }
    private void layerButton(int col) {
        var asset=GlbPreview.editor(timelineSide); var c=GlbPreview.cursor(minecraft,timelineSide);
        if(asset==null || c==null) return;
        if(col==0) { layerIndex=(layerIndex+1)%PoseKeys.SLOTS; editNotice="从第 1 层依次混合"; return; }
        var selection=marked.get(timelineSide); var layer=asset.edits.layer(c.name(),layerIndex);
        if(col==5) { editNotice=asset.edits.setLayer(c.name(),layerIndex,null); return; }
        var names=asset.localNames().stream().filter(s->!s.equals(c.name())).toList();
        if(names.isEmpty()) { editNotice="分层需要至少两段动作"; return; }
        if((layer==null || col==2) && selection.isEmpty()) { editNotice="请先勾选骨骼"; return; }
        var mask=layer==null || col==2?selection:layer.mask();
        var source=layer==null?names.getFirst():col==1?names.get((names.indexOf(layer.source())+1)%names.size()):layer.source();
        int percent=Math.clamp((layer==null?50:layer.percent())+(col==3?-10:col==4?10:0),0,100);
        editNotice=asset.edits.setLayer(c.name(),layerIndex,new PoseKeys.Layer(source,mask,percent));
    }
    private final int[] firstTrack=new int[2];
    private final List<java.util.Set<Integer>> marked=List.of(new java.util.LinkedHashSet<>(),new java.util.LinkedHashSet<>());
    private final GlbAsset[] trackSource=new GlbAsset[2];
    private int visibleTracks() { return Math.max(1,Math.min(10,(height-208)/15)); }
    private int trackStart() { return axisLeft()+Math.min(130,(width-2*axisLeft())/3); }
    private void trackPage(GlbAsset asset,int delta) {
        firstTrack[timelineSide]=Math.clamp(firstTrack[timelineSide]+delta,0,Math.max(0,asset.bones().size()-visibleTracks()));
    }
    private void drawTracks(GuiGraphicsExtractor g,GlbAsset asset,ModelMotion.Cursor c,int mx,int my) {
        int l=axisLeft(),r=width-l,start=trackStart();
        trackPage(asset,0);
        var selection=marked.get(timelineSide);
        editorRow(g,89,mx,my,"单轨","撤销","重做","上页","下页","清选 "+selection.size());
        for(int i=0;i<visibleTracks();i++) {
            int index=firstTrack[timelineSide]+i; if(index>=asset.bones().size()) break;
            int node=asset.bones().get(index),y=110+i*15;
            boolean chosen=selection.contains(node);
            g.fill(l,y,r,y+14,chosen?0xee364f50:0xdf211f25);
            label(g,fit((chosen?"[+] ":"[ ] ")+asset.boneName(node),start-l-6),l+2,y+3,chosen?0xff73e8d3:TEXT);
            g.fill(start,y+7,r,y+8,0xff726773);
            for(int f:asset.edits.keys(c.name(),node).keySet()) {
                int x=start+Math.round((r-start)*(float)f/c.intervals());
                g.fill(x-2,y+4,x+3,y+11,f==c.frame()?ink():0xff73e8d3);
            }
            int play=start+(int)Math.round((r-start)*c.phase());
            g.fill(play,y,play+1,y+14,ink());
        }
        editorRow(g,height-95,mx,my,"前移键","后移键","组插键","全选","组删键","单轨");
    }
    private void trackClick(double x,double y) {
        var asset=GlbPreview.editor(timelineSide); var c=GlbPreview.cursor(minecraft,timelineSide);
        if(asset==null || c==null) return;
        int index=firstTrack[timelineSide]+(int)((y-110)/15); if(index>=asset.bones().size()) return;
        selectedBone[timelineSide]=index;
        int node=asset.bones().get(index); var selection=marked.get(timelineSide);
        if(x<trackStart()) {
            if(!selection.add(node)) selection.remove(node);
            editNotice="已选 "+selection.size()+" 轨";
        } else {
            double f=(x-trackStart())*c.intervals()/(width-axisLeft()-trackStart());
            int point=Math.clamp(Math.round(f),0,c.intervals()); double dist=4.0;
            for(int k:asset.edits.keys(c.name(),node).keySet()) {
                double d=Math.abs(k-f)*(width-axisLeft()-trackStart())/c.intervals();
                if(d<dist) { point=k; dist=d; }
            }
            GlbPreview.transport(minecraft,true,(double)point/c.intervals());
        }
    }
    private void history(boolean redo) {
        var asset=GlbPreview.editor(timelineSide); if(asset==null) return;
        handles=false; dragFrame=-1;
        String verb=redo?"重做":"撤销";
        editNotice=asset.edits.history(redo)?"已"+verb+" · 记得保存":"没有可"+verb+"的编辑";
    }
    private void drawHandles(GuiGraphicsExtractor g,PoseKeys.Handles h) {
        int l=axisLeft(),w=width-2*l,b=graphBottom(),height=b-graphTop();
        int last=b;
        for(int i=0;i<=w;i++) {
            int y=b-Math.round(height*h.map((float)i/w));
            g.fill(l+i,Math.min(y,last),l+i+1,Math.max(y,last)+1,0xff73e8d3); last=y;
        }
        for(int j=0;j<2;j++) {
            int sx=l+j*w,sy=b-j*height,ex=l+w*(j==0?h.x1():h.x2())/100,ey=b-height*(j==0?h.y1():h.y2())/100;
            int color=j==0?0xffffc07c:0xff91c9ff;
            for(int i=0;i<32;i++) {
                int x=sx+(ex-sx)*i/32,y=sy+(ey-sy)*i/32;
                g.fill(x,y,x+2,y+2,color);
            }
            box(g,ex-4,ey-4,9,9,3,color);
        }
    }
    private void moveHandle(double x,double y,boolean start,ModelMotion.Cursor cursor,GlbAsset asset,int node,PoseKeys.Offset key) {
        if(key==null || key.ease()!=PoseKeys.Ease.BEZIER) { handles=false; return; }
        int l=axisLeft(),w=width-2*l,b=graphBottom(),h=b-graphTop();
        var p=key.handles();
        if(start) {
            double a=Math.hypot(x-l-w*p.x1()/100,y-b+h*p.y1()/100),c=Math.hypot(x-l-w*p.x2()/100,y-b+h*p.y2()/100);
            if(Math.min(a,c)>10) return;
            handle=a<=c?1:2; dragFrame=cursor.frame(); return;
        }
        int u=Math.clamp(Math.round(100*(x-l)/w),0,100),v=Math.clamp(Math.round(100*(b-y)/h),0,100);
        var next=handle==1?new PoseKeys.Handles(Math.min(u,p.x2()),v,p.x2(),p.y2()):new PoseKeys.Handles(p.x1(),p.y1(),Math.max(u,p.x1()),v);
        asset.edits.put(cursor.name(),node,cursor.frame(),key.bend(next),gesture);
        editNotice="起 "+next.x1()+","+next.y1()+"  终 "+next.x2()+","+next.y2()+" · 记得保存";
    }
    private int dragFrame=-1;
    private int graphTop() { return Math.max(94,height-208); }
    private int graphBottom() { return height-103; }
    private int graphMax() { return editAxis<3?180:200; }
    private int graphY(float v) { return graphTop()+Math.round((graphBottom()-graphTop())*(1-v/graphMax())*.5f); }
    private void drawGraph(GuiGraphicsExtractor g,ModelMotion.Cursor c,java.util.NavigableMap<Integer,PoseKeys.Offset> keys) {
        int l=axisLeft(),r=width-l,top=graphTop(),bottom=graphBottom();
        box(g,l-8,top-4,r-l+16,bottom-top+8,4,0xde17161d);
        for(int i=0;i<=4;i++) {
            int x=l+(r-l)*i/4,y=top+(bottom-top)*i/4;
            g.fill(x,top,x+1,bottom,0xff3f3942);
            g.fill(l,y,r,y+1,i==2?0xff887684:0xff3f3942);
        }
        if(handles && keys.containsKey(c.frame())) { drawHandles(g,keys.get(c.frame()).handles()); return; }
        int play=l+(int)Math.round(c.phase()*(r-l));
        g.fill(play,top,play+1,bottom,ink());
        int last=0;
        for(int x=l;x<=r;x++) {
            int y=graphY(PoseKeys.plot(keys,(double)(x-l)*c.intervals()/(r-l),c.intervals(),editAxis));
            if(x==l) last=y;
            g.fill(x,Math.min(last,y),x+1,Math.max(y,last)+1,0xff73e8d3); last=y;
        }
        for(var e:keys.entrySet()) {
            int x=l+Math.round((r-l)*(float)e.getKey()/c.intervals());
            int y=graphY(e.getValue().value(editAxis));
            g.fill(x-2,y-2,x+3,y+3,e.getKey()==c.frame()?ink():TEXT);
        }
    }
    private void graphPoint(double x,double y,boolean start) {
        var cursor=GlbPreview.cursor(minecraft,timelineSide); var asset=GlbPreview.editor(timelineSide);
        if(cursor==null || asset==null || !graph || !poseEditing) return;
        int node=asset.bones().get(selectedBone[timelineSide]%asset.bones().size());
        var keys=asset.edits.keys(cursor.name(),node);
        if(start) gesture=new Object();
        if(handles) { moveHandle(x,y,start,cursor,asset,node,keys.get(cursor.frame())); return; }
        if(start) {
            int span=width-2*axisLeft();
            dragFrame=Math.clamp(Math.round((x-axisLeft())*cursor.intervals()/span),0,cursor.intervals());
            double best=36;
            for(var e:keys.entrySet()) {
                double dx=x-axisLeft()-(double)e.getKey()*span/cursor.intervals(),dy=y-graphY(e.getValue().value(editAxis));
                if(dx*dx+dy*dy<best) { best=dx*dx+dy*dy; dragFrame=e.getKey(); }
            }
            GlbPreview.transport(minecraft,true,(double)dragFrame/cursor.intervals());
            if(best<36) { editNotice="上下拖动调数值"; return; }
        }
        if(dragFrame<0) return;
        int v=(int)Math.round(graphMax()*(1-2*(y-graphTop())/(graphBottom()-graphTop())));
        var current=GlbPreview.cursor(minecraft,timelineSide);
        var old=asset.edits.at(current,node);
        editNotice=asset.edits.put(current.name(),node,dragFrame,old.change(editAxis,v-old.value(editAxis)),gesture)?"已修改 · 记得保存":"已达 4096 键上限";
    }
    private String editNotice="";
    private static final String[] AXES={"转 X","转 Y","转 Z","移 X","移 Y","移 Z"};
    private static final BatchShelf[] shelves={new BatchShelf(),new BatchShelf()};
    private static boolean scanning;
    private static final BatchShelf[] archive={new BatchShelf(),new BatchShelf()};
    private static final BatchShelf.Batch[] catalog=new BatchShelf.Batch[2];
    private static String query="";
    private boolean browsing,searching,gallery,favorites;
    private int category=-1;
    private static final ModelLibrary.Tags[] tags={new ModelLibrary.Tags(java.util.Map.of()),new ModelLibrary.Tags(java.util.Map.of())};
    private static final ModelLibrary.Folders[] folders={ModelLibrary.Folders.EMPTY,ModelLibrary.Folders.EMPTY};
    private final String[] folderFilter={null,null}; // null 表示全部，空串表示根目录
    private final int[] folderPage={0,0};
    private int naming;
    private BatchShelf.Entry grabbed;
    private double grabX,grabY;
    private boolean carrying;
    private static final int CARDS_Y=89;
    private int pageSize() { return 3*Math.clamp((height-CARDS_Y-50)/72,1,3); }
    private String folderAt(int col) {
        if(col==1) return "";
        int i=folderPage[dropSide]*4+col-2;
        var list=folders[dropSide].names();
        return col>=2 && col<6 && i<list.size()?list.get(i):null;
    }
    private String folderTitle(String name) { return name==null?"全部":name.isEmpty()?"根目录":name; }
    private void turnFolders(int delta) {
        folderPage[dropSide]=Math.clamp(folderPage[dropSide]+delta,0,Math.max(0,(folders[dropSide].names().size()-1)/4));
    }
    private void folderButton(int col) {
        var selected=folderFilter[dropSide];
        if(col==3 || col==4) { turnFolders(col==3?-1:1); return; }
        if(col==5) { libraryAction("gallery"); return; }
        if(col!=0 && (selected==null || selected.isEmpty())) { dropInfo="请先点击一个自建文件夹"; return; }
        if(col==2) { changeFolder(selected,"",null); return; }
        startText(col+1,col==0?"":selected);
    }
    private void startText(int op,String initial) {
        naming=op; searching=true;
        String label=switch(op) { case NAME_PACK -> "包名"; case 1,2 -> "文件夹名"; default -> "查找模型"; };
        beginInput(label,initial,Format.TEXT,48);
        if(!gallery) revealTextRow();
    }
    private boolean textRow(Row row) {
        return searching && (naming==NAME_PACK?"savePack":"search").equals(row.command);
    }
    private void revealTextRow() {
        for(int i=0;i<lines.size();i++) {
            var line=lines.get(i);
            if(i!=editing && !textRow(line.row)) continue;
            scroll=Math.clamp(scroll,line.y+ROW-(bottom-top),line.y);
            break;
        }
    }
    private void cancelText() {
        searching=false; naming=0; endInput();
    }
    private void finishText() {
        String searchText=inputValue();
        int op=naming; cancelText();
        if(op==0) { filterLibrary(searchText); return; }
        if(op==NAME_PACK) {
            readPacks(searchText.isBlank()?"双模型 "+java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")):searchText.strip());
            return;
        }
        if(searchText.isBlank()) { dropInfo="名称不能为空"; return; }
        changeFolder(op==1?"":folderFilter[dropSide],searchText.strip(),null);
    }
    private void changeFolder(String old,String name,BatchShelf.Entry entry) {
        if(scanning) return;
        int side=dropSide; scanning=true; dropInfo="正在整理…";
        Thread.startVirtualThread(()->{
            try {
                var lib=GlbPreview.library();
                var next=entry==null?lib.saveFolders(side,lib.folders(side).change(old,name)):lib.move(side,entry,name);
                minecraft.execute(()->{
                    scanning=false; folders[side]=next;
                    if(entry==null) {
                        folderFilter[side]=old.isEmpty() || name.isEmpty()?null:name;
                        folderPage[side]=Math.max(0,next.names().indexOf(name)/4);
                    }
                    filterLibrary(query);
                    dropInfo=entry!=null?"已移至 "+folderTitle(name)+" · "+entry.name():name.isEmpty()?"已删除空文件夹":"拖动缩略图到「"+name+"」";
                });
            } catch(java.io.IOException | RuntimeException ex) {
                minecraft.execute(()->{ scanning=false; dropInfo=ex instanceof java.io.IOException && !(ex instanceof java.nio.file.FileSystemException)?ex.getMessage():"保存文件夹失败"; });
            }
        });
    }
    private void dropModels(List<java.nio.file.Path> inputs) {
        if(scanning || searching || inputs.isEmpty()) return;
        if(inputs.size()>128) { dropInfo="一次最多拖入 128 个 GLB"; return; }
        int side=dropSide; String target=folderFilter[side]==null?"":folderFilter[side];
        scanning=true; dropInfo="正在入库…";
        Thread.startVirtualThread(()->{
            try {
                var lib=GlbPreview.library(); var report=lib.drop(side,inputs,target);
                var fresh=lib.read(side); var next=lib.folders(side);
                minecraft.execute(()->{
                    scanning=false; catalog[side]=fresh; folders[side]=next;
                    category=-1; favorites=false; filterLibrary(""); dropInfo=folderTitle(target)+" · "+report.label();
                });
            } catch(java.io.IOException | RuntimeException ex) {
                minecraft.execute(()->{ scanning=false; dropInfo="未能全部入库，请刷新后检查根目录"; });
            }
        });
    }
    private void page(int delta) {
        var shelf=archive[dropSide]; int n=pageSize();
        int first=(shelf.position()/n+delta)*n;
        if(first>=0 && first<shelf.entries().size()) shelf.select(first);
    }
    private void galleryAction(int button) {
        if(scanning) return;
        var shelf=archive[dropSide]; var e=shelf.selected();
        switch(button) {
            case 0 -> dropSide=1-dropSide;
            case 1 -> { category=(category+2)%(ModelLibrary.CATEGORIES.size()+1)-1; filterLibrary(query); }
            case 2 -> { favorites=!favorites; filterLibrary(query); }
            case 3 -> startText(0,query);
            case 4 -> { category=-1; favorites=false; folderFilter[0]=folderFilter[1]=null; filterLibrary(""); }
            case 5 -> gallery=false;
            case 6,7 -> page(button==6?-1:1);
            case 8,9 -> {
                if(e==null) return;
                int side=dropSide; var old=tags[side].get(e);
                var next=button==8?new ModelLibrary.Tag(old.category(),!old.favorite()):new ModelLibrary.Tag((old.category()+1)%ModelLibrary.CATEGORIES.size(),old.favorite());
                scanning=true; dropInfo="正在保存…";
                Thread.startVirtualThread(()->{
                    try {
                        var updated=GlbPreview.library().tag(side,e,next);
                        minecraft.execute(()->{ tags[side]=updated; scanning=false; filterLibrary(query); dropInfo="已保存："+e.name()+" · "+next.label(); });
                    } catch(java.io.IOException | RuntimeException error) {
                        minecraft.execute(()->{ scanning=false; dropInfo="保存分类失败，请检查素材库"; });
                    }
                });
            }
            case 10 -> dropInfo=GlbPreview.loadSelection(minecraft,archive,dropSide,false,text->dropInfo=text);
            case 11 -> dropInfo=shelf.match(archive[1-dropSide]);
        }
    }
    private void drawGallery(GuiGraphicsExtractor g,int mx,int my,float partial) {
        int l=axisLeft(),span=width-2*l,n=pageSize(); var shelf=archive[dropSide]; var e=shelf.selected();
        int first=shelf.position()/n*n,total=shelf.entries().size();
        box(g,l-10,4,span+20,height-8,7,0xf419161b);
        String heading=(dropSide==0?"UE":"Unity")+"  /  "+total+" 份 · "+(total==0?0:first/n+1)+" / "+Math.ceilDiv(total,n)+" 页";
        String prompt=naming==1?"新建：":naming==2?"改名：":"查找：";
        String current=folderFilter[dropSide];
        if(searching) {
            label(g,prompt,l,15,ink());
            int offset=font.width(prompt)+3;
            drawInput(g,l+offset,7,span-offset,mx,my,partial);
        } else label(g,fit(heading+" · "+folderTitle(current)+(query.isEmpty()?"":"  ·  "+query),span),l,15,ink());
        var tabs=new String[6];
        for(int i=0;i<6;i++) {
            String name=folderAt(i);
            tabs[i]=i>=2 && name==null?"—":(java.util.Objects.equals(current,name)?"•":"")+folderTitle(name);
        }
        editorRow(g,46,mx,my,tabs);
        editorRow(g,67,mx,my,"新建","改名","删空夹","上组","下组","刷新");
        editorRow(g,25,mx,my,dropSide==0?"看Unity":"看UE",category<0?"全部类":ModelLibrary.CATEGORIES.get(category),favorites?"仅收藏":"全部项","查找","重置","返回");
        for(int i=0;i<n && first+i<total;i++) {
            var item=shelf.entries().get(first+i); int x=l+span*(i%3)/3,y=CARDS_Y+72*(i/3),w=span/3-3;
            boolean active=item.equals(e); var tag=tags[dropSide].get(item);
            box(g,x,y,w,69,5,active?0xff355455:inside(mx,my,x,y,x+w,y+69)?0xff494147:0xff302a32);
            if(active) g.fill(x+3,y+4,x+5,y+65,0xff73e8d3);
            var pixels=ModelThumbnail.request(item); int s=ModelThumbnail.SIZE;
            if(pixels==null || pixels.length==0) center(g,pixels==null?"绘制中…":"无预览",x+w/2,y+22,MUTED);
            else for(int row=0;row<s;row++) for(int a=0,b;a<s;a=b) {
                int color=pixels[row*s+a]; b=a+1;
                while(b<s && pixels[row*s+b]==color) b++;
                if(color!=0) g.fill(x+(w-s)/2+a,y+2+row,x+(w-s)/2+b,y+3+row,color);
            }
            center(g,fit(item.name(),w-12),x+w/2,y+48,TEXT);
            center(g,fit(tag.label()+" · "+folderTitle(folders[dropSide].of(item)),w-8),x+w/2,y+60,tag.favorite()?0xffffc07c:MUTED);
        }
        if(total==0) center(g,"拖入 GLB 入库，或重置筛选",width/2,(CARDS_Y+height-50)/2,MUTED);
        if(carrying && grabbed!=null) {
            int col=(mx-l)*6/span;
            String target=mx>=l && mx<l+span && my>=46 && my<65?folderAt(col):null;
            String text=fit(target==null?"拖到文件夹或根目录":"移至 "+folderTitle(target),span/2);
            int x=Math.clamp(mx+6,l,l+span-font.width(text)-12);
            box(g,x,my+9,font.width(text)+12,18,4,0xff225951); label(g,text,x+6,my+18,TEXT);
        }
        label(g,fit(searching?"回车确认 · Esc 取消":dropInfo,span),l,height-44,TEXT);
        editorRow(g,height-32,mx,my,"上页","下页",e!=null && tags[dropSide].get(e).favorite()?"取消星":"收藏","改分类","加载","配对");
    }
    private void galleryClick(double x,double y) {
        grabbed=null; carrying=false;
        if(scanning) return;
        if(searching) { finishText(); return; }
        int l=axisLeft(),span=width-2*l;
        if(x<l || x>=l+span) return;
        int col=(int)((x-l)*6/span);
        if(y>=25 && y<44) galleryAction(col);
        else if(y>=height-32 && y<height-13) galleryAction(col+6);
        else if(y>=46 && y<65 && (col==0 || folderAt(col)!=null)) {
            folderFilter[dropSide]=folderAt(col); filterLibrary(query);
        } else if(y>=67 && y<86) folderButton(col);
        else if(y>=CARDS_Y && y<CARDS_Y+72*(pageSize()/3)) {
            var shelf=archive[dropSide]; int pos=shelf.position()/pageSize()*pageSize()+(int)((y-CARDS_Y)/72)*3+col/2;
            if(pos<shelf.entries().size()) {
                shelf.select(pos); grabbed=shelf.selected(); grabX=x; grabY=y;
                dropInfo=grabbed.name()+" · "+grabbed.note();
            }
        }
    }
    private BatchShelf[] activeShelves() { return browsing?archive:shelves; }
    private void filterLibrary(String text) {
        query=text.strip(); browsing=true;
        for(var batch:catalog) if(batch!=null) {
            var shelf=archive[batch.side()]; var prior=shelf.selected(); int pos=shelf.position();
            var items=batch.entries().stream().filter(e->{
                String selected=folderFilter[batch.side()];
                if(selected!=null && !selected.equals(folders[batch.side()].of(e))) return false;
                var tag=tags[batch.side()].get(e);
                return (!favorites || tag.favorite()) && (category<0 || category==tag.category()) && e.name().toLowerCase(java.util.Locale.ROOT).contains(query.toLowerCase(java.util.Locale.ROOT));
            }).toList();
            shelf.install(new BatchShelf.Batch(batch.side(),items,items.size(),0));
            int keep=prior==null?-1:items.indexOf(prior);
            shelf.select(keep>=0?keep:Math.min(pos,items.size()-1));
        }
        dropInfo="库内匹配 · UE "+archive[0].entries().size()+" Unity "+archive[1].entries().size();
    }
    private void libraryAction(String mode) {
        if(scanning) { dropInfo="正在读取素材，请稍等"; return; }
        if(mode.equals("browse") && browsing) { browsing=false; dropInfo="已切回临时批次"; return; }
        int side=dropSide;
        var current=mode.equals("store")?GlbPreview.librarySource(side):null;
        var batch=mode.equals("storeBatch")?shelves[side].entries():List.<BatchShelf.Entry>of();
        if(mode.equals("store") && current==null) { dropInfo="请先加载模型并等待重载结束"; return; }
        if(mode.equals("storeBatch") && (browsing || batch.isEmpty())) { dropInfo="请切回临时批次并导入清单"; return; }
        scanning=true; dropInfo="正在整理本地素材…";
        Thread.startVirtualThread(()->{
            try {
                var lib=GlbPreview.library();
                var result=current!=null || !batch.isEmpty()?lib.store(side,current,batch):null;
                var ue=lib.read(0); var unity=lib.read(1);
                var ueTags=lib.tags(0); var unityTags=lib.tags(1);
                var leftFolders=lib.folders(0); var rightFolders=lib.folders(1);
                minecraft.execute(()->{
                    folders[0]=leftFolders; folders[1]=rightFolders;
                    for(int i=0;i<2;i++) {
                        String selected=folderFilter[i];
                        if(!mode.equals("gallery") || selected!=null && !selected.isEmpty() && !folders[i].names().contains(selected)) folderFilter[i]=null;
                    }
                    tags[0]=ueTags; tags[1]=unityTags;
                    scanning=false; catalog[0]=ue; catalog[1]=unity;
                    boolean active=minecraft.gui.screen()==this && tab==MODEL_TAB && !timeline && !searching;
                    gallery=active && mode.equals("gallery");
                    if(!gallery) { favorites=false; category=-1; }
                    filterLibrary(gallery && browsing?query:"");
                    if(result!=null) dropInfo=result.label();
                    if(active && mode.equals("search")) startText(0,"");
                });
            } catch(java.io.IOException | RuntimeException error) {
                org.slf4j.LoggerFactory.getLogger("PrismMesh").warn("读写素材库失败",error);
                minecraft.execute(()->{ scanning=false; dropInfo="素材库读写失败，请检查目录和剩余空间"; });
            }
        });
    }
    private String dropInfo="拖入 GLB、批次目录或清单";
    private static final int NAME_PACK=4;
    private static List<PrismResourceManager.Entry> packs=List.of();
    private static int packIndex;
    private java.nio.file.Path selectedArchive;
    private static boolean limitedPacks;
    private String packLabel() {
        if(packs.isEmpty()) return "点击刷新  >";
        var entry=packs.get(packIndex);
        return (packIndex+1)+"/"+packs.size()+(limitedPacks?"+ ":" ")+(entry.problem().isEmpty()?"":"异常 ")+entry.name();
    }
    private void readPacks(String name) { readPacks(name,false); }
    private void readPacks(String name,boolean export) {
        if(scanning || GlbPreview.busy()) { dropInfo="正在处理模型，请稍候"; return; }
        var ue=GlbPreview.librarySource(0); var unity=GlbPreview.librarySource(1);
        if(name!=null && (ue==null || unity==null)) { dropInfo="请先加载两侧模型"; return; }
        var cues=GlbPreview.cues();
        var particles=GlbPreview.particleSnapshot();
        if(name!=null) for(int side=0;side<2;side++) if(cues.enabled(side) && !particles.containsKey(side)) {
            dropInfo=(side==0?"UE":"Unity")+" 粒子缺失，请修复或关闭联动再保存"; return;
        }
        var snapshots=GlbPreview.snapshots();
        var resources=minecraft.getResourceManager();
        scanning=true; dropInfo=name==null?"正在检查组合包库…":"正在保存模型、关键帧、挂点与粒子依赖…";
        Thread.startVirtualThread(()->{
            PrismResourceManager.Entry stored=null;
            try {
                var root=PrismResourceManager.packs();
                if(name!=null) try(var a=ue.asset().original(); var b=unity.asset().original()) {
                    if(export) {
                        var file=PrismArchive.export(PrismArchive.exports(),name,a,b,cues,particles,snapshots,
                            path->resources.open(net.minecraft.resources.Identifier.parse(path)));
                        minecraft.execute(()->{
                            scanning=false;
                            selectedArchive=file;
                            dropInfo="已导出至 exports/"+file.getFileName();
                            try { com.mojang.blaze3d.Blaze3D.openPath(file.getParent()); }
                            catch(RuntimeException ignored) { dropInfo="已导出至 config/prismweave/exports/"+file.getFileName(); }
                        });
                        return;
                    }
                    stored=PrismResourceManager.save(root,name,a,b,cues,particles,snapshots,
                        path->resources.open(net.minecraft.resources.Identifier.parse(path)));
                }
                var catalog=PrismResourceManager.scan(root);
                var saved=stored;
                minecraft.execute(()->{
                    scanning=false; packs=catalog.entries(); limitedPacks=catalog.limited();
                    packIndex=saved==null?0:Math.max(0,packs.indexOf(saved));
                    dropInfo=saved!=null?"已保存，请迁移整个组合包目录："+saved.name():packs.isEmpty()?"暂无组合包，点「保存当前配对」创建":
                        limitedPacks?"按目录名倒序显示前 256 包":"已读取 "+packs.size()+" 包 · 选好后点加载";
                });
            } catch(java.io.IOException | RuntimeException error) {
                org.slf4j.LoggerFactory.getLogger("PrismMesh").warn("组合包库读写失败",error);
                String text=stored!=null?"已保存，请稍后刷新组合包库":name==null?"读取组合包库失败":"保存失败："+PrismResourceManager.reason(error);
                minecraft.execute(()->{ scanning=false; dropInfo=text; });
            }
        });
    }
    private void packAction(String command) {
        if(scanning || GlbPreview.busy()) { dropInfo="正在处理模型，请稍候"; return; }
        switch(command) {
            case "savePack" -> startText(NAME_PACK,"");
            case "exportPack" -> readPacks(GlbPreview.activePack().isBlank()?"双模型 "+java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")):GlbPreview.activePack(),true);
            case "importPack","selectPack" -> {
                boolean load=command.equals("importPack");
                if(load && selectedArchive!=null) {
                    PrismResourceManager.submitComposite(minecraft,selectedArchive,text->dropInfo=text);
                    return;
                }
                scanning=true; dropInfo="正在检查 exports 目录…";
                Thread.startVirtualThread(()->{
                    try {
                        var dir=java.nio.file.Files.createDirectories(PrismArchive.exports());
                        List<java.nio.file.Path> files;
                        try(var entries=java.nio.file.Files.list(dir)) {
                            files=entries.filter(PrismArchive::accepts).filter(p->java.nio.file.Files.isRegularFile(p,java.nio.file.LinkOption.NOFOLLOW_LINKS))
                                .sorted(java.util.Comparator.reverseOrder()).limit(256).toList();
                        }
                        minecraft.execute(()->{
                            scanning=false;
                            if(files.isEmpty()) {
                                selectedArchive=null; dropInfo="请放入 exports 目录，或直接拖入 .prismpack";
                                com.mojang.blaze3d.Blaze3D.openPath(dir);
                                return;
                            }
                            int index=selectedArchive==null?0:(files.indexOf(selectedArchive)+1)%files.size();
                            selectedArchive=files.get(index);
                            if(load && files.size()==1) PrismResourceManager.submitComposite(minecraft,selectedArchive,text->dropInfo=text);
                            else dropInfo="已选 "+(index+1)+"/"+files.size()+" · "+selectedArchive.getFileName()+" · 点一键导入";
                        });
                    } catch(java.io.IOException | RuntimeException bad) {
                        minecraft.execute(()->{ scanning=false; dropInfo="请直接把 .prismpack 拖进模型页"; });
                    }
                });
            }
            case "composite" -> readPacks(null);
            default -> {
                if(packs.isEmpty()) { dropInfo="请先刷新组合包库或保存当前配对"; return; }
                if(command.equals("loadPack")) {
                    PrismResourceManager.submitComposite(minecraft,packs.get(packIndex).manifest(),text->dropInfo=text);
                } else {
                    packIndex=Math.floorMod(packIndex+(command.equals("prevPack")?-1:1),packs.size());
                    var entry=packs.get(packIndex);
                    dropInfo=entry.problem().isEmpty()?"已选："+entry.name()+" · 尚未加载":entry.problem();
                }
            }
        }
    }
    private record Card(String name,int top,List<Row> rows) {
        int size() { return HEAD+rows.size()*ROW+4; }
    }
    private record Line(Row row,int y) {}
    private final PrismSettings settings;
    private final BooleanSupplier failed;
    private final IntConsumer quality;
    private final Consumer<Action> run;
    private final List<Card> cards=new ArrayList<>();
    private final List<Line> lines=new ArrayList<>();
    private int tab, left, right, top, bottom, rail, navY, navStep, scroll, extent;
    private int focus=-1, drag=-1, editing=-1;
    private boolean peek;

    PrismScreen(PrismSettings settings,BooleanSupplier failed,IntConsumer quality,Consumer<Action> run,boolean particles) {
        super(Component.literal(particles?"棱光 · 粒子性能":"棱光 · 渲染设置"));
        this.particles=particles;
        tabs=particles?new String[]{"性能","画质","预览"}:new String[]{"画面","光照","抗锯齿","预览","外观","模型"};
        positions=new int[tabs.length];
        this.settings=settings;
        this.failed=failed;
        this.quality=quality;
        this.run=run;
    }
    @Override public boolean isPauseScreen() { return false; }
    @Override public void extractBackground(GuiGraphicsExtractor g,int x,int y,float partial) {
        // 保留世界细节，不能用菜单自带的模糊来预览抗锯齿。
    }
    private void clearViews() { settings.set(Key.DIFF,0); settings.set(Key.MOTION_VIEW,0); settings.set(Key.PARTICLE_FAR_VIEW,0); }
    @Override public void removed() { commit(); if(searching) cancelText(); clearViews(); settings.save(); super.removed(); }
    @Override protected void init() {
        super.init();
        drag=-1;
        peek=false;
        int w=Math.min(354,Math.min(width-68,Math.max(250,width*63/100)));
        rail=6;
        left=Math.max(58,(width-w)/2+Math.max(0,(100-width/5)/2));
        right=left+w;
        top=Math.max(34,(height-304)/2+28);
        bottom=height-(top-28)-23;
        navStep=Math.min(42,(height-52)/tabs.length);
        navY=(height-navStep*tabs.length)/2+2;
        scrollDrag=false;
        for (Key k:Key.values()) switches[k.ordinal()]=settings.get(k);
        indicator=tab;
        populate();
        if(!gallery && (searching || editing>=0)) revealTextRow();
    }
    private static Row toggle(String name,Key key,String hint) { return new Row(Kind.TOGGLE,name,key,null,hint); }
    private static Row slider(String name,Key key) { return new Row(Kind.SLIDER,name,key,null,"拖动调节 · 点数字输入 · 右键还原"); }
    private static Row choices(Key key) { return new Row(Kind.CHOICE,"",key,null,key==Key.QUALITY?"关闭世界光影后，模型和粒子仍能在原版画面中显示":"选择界面强调色"); }
    private static Row action(Action action) { return new Row(Kind.ACTION,Component.translatable(action.key.getName()).getString(),null,action,"面向空地选择 · 再选可切换或停止"); }
    private static Row info(String label,String hint) { return new Row(Kind.INFO,label,null,null,hint); }
    private static Row reset() { return new Row(Kind.RESET,"恢复本页默认值",null,null,"只还原当前页，不改原版设置"); }
    private void card(String name, Row... rows) {
        Card card=new Card(name,extent,List.of(rows));
        cards.add(card);
        for (int i=0;i<rows.length;i++) lines.add(new Line(rows[i],extent+HEAD+i*ROW));
        extent+=card.size()+GAP;
    }
    private static Row live(String name,String hint) { return new Row(Kind.LIVE,name,null,null,hint); }
    private static final String[] PRESETS={"省电","均衡","精细"};
    private void particlePage() {
        switch (tab) {
            case 0 -> {
                card("快速设置  /  不改世界光影",
                    new Row(Kind.PRESETS,"",null,null,"调整数量、步数、分层和投光，保留目标帧率与显存预算"),
                    live("当前上限","每组回放上传数量 / 每帧模拟步数，自动降载时会更低"),
                    live("动态预算","当前数量预算和粒子显卡耗时，非整张显卡占用"),
                    new Row(Kind.ACTION,"停止粒子预览",null,Action.STOP,"停止回放、喷泉、星雨和鳐群，不关闭模型"));
                card("数量与模拟  /  卡顿保护常开",
                    new Row(Kind.SLIDER,"每组回放上限",Key.PARTICLE_CLIP_CAP,null,"限制每组可见粒子上传，双引擎各算一组"),
                    new Row(Kind.SLIDER,"每帧模拟步数",Key.PARTICLE_STEPS,null,"仅限模拟预览，调低能减少追帧，运动可能变慢"),
                    toggle("动态粒子预算",Key.PARTICLE_BUDGET,"按耗时降低粒子数，关闭也保留保护"),
                    new Row(Kind.SLIDER,"目标帧率",Key.PARTICLE_FPS,null,"用于调节负载，不会锁定游戏帧率"),
                    toggle("显卡分阶段计时",Key.GPU_TIMING,"不可用时改用整帧耗时"),
                    new Row(Kind.SLIDER,"粒子显卡时间占比",Key.PARTICLE_GPU_SHARE,null,"目标 60 帧时，20% 约为每帧 3.33 毫秒"));
                card("显存  /  只统计棱光粒子",
                    new Row(Kind.SLIDER,"粒子显存预算",Key.PARTICLE_MEMORY,null,"显存紧张时优先保留模拟"),
                    toggle("显存实时监控",Key.PARTICLE_MONITOR,"在游戏左上角显示粒子显存估算"),reset());
            }
            case 1 -> {
                card("绘制开销",toggle("粒子照亮方块与模型",Key.PARTICLE_LIGHTS,"关闭可减少投光开销，不影响自身发光"),
                    toggle("粒子抗锯齿",Key.PARTICLE_AA,"平滑光点和边缘"),
                    toggle("粒子时间抗锯齿",Key.PARTICLE_TAA,"需世界时间抗锯齿，关闭可节省显存"),
                    toggle("半透明分层合成",Key.PARTICLE_OIT,"减少重叠时的颜色跳变"),
                    toggle("自适应粒子分辨率",Key.PARTICLE_AUTO_SCALE,"需显卡计时和半透明分层"),
                    toggle("透明粒子半分辨率",Key.PARTICLE_HALF,"关闭自动调节后，可手动固定为半尺寸"),
                    toggle("细粒子高清通道",Key.PARTICLE_FINE,"半尺寸时为小光点保留细节"));
                card("透明分层",toggle("多深度透明缓冲",Key.PARTICLE_DUAL,"多层合成会增加显存开销"),
                    new Row(Kind.SLIDER,"透明缓冲层数",Key.PARTICLE_LAYERS,null,"自动调节时为上限"),
                    toggle("自适应层数调度",Key.PARTICLE_AUTO_LAYERS,"按画面覆盖和耗时调整层数"),
                    toggle("自适应深度分层",Key.PARTICLE_AUTO_DEPTH,"按远近分布调整分界"),
                    new Row(Kind.SLIDER,"首层分界距离",Key.PARTICLE_SPLIT,null,"自动时用作初始距离"),reset());
            }
            case 2 -> {
                card("特效回放",action(Action.PAIR),action(Action.CLIP));
                card("实时模拟",action(Action.GPU),action(Action.STAR_RAIN),action(Action.SCHOOL));
                card("诊断与停止",action(Action.STATS),action(Action.STOP));
            }
        }
    }
    private static Row model(String label,String command,String hint) {
        return new Row(Kind.MODEL,label,null,null,hint,command);
    }
    @Override public void onFilesDrop(List<java.nio.file.Path> files) {
        if(particles || tab!=MODEL_TAB) { super.onFilesDrop(files); return; }
        if(gallery) { dropModels(List.copyOf(files)); return; }
        if(timeline) { editNotice="请先保存并返回模型页"; return; }
        if(scanning || searching || GlbPreview.busy()) { dropInfo="请先完成当前操作"; return; }
        PrismResourceManager.cancelPending();
        if(files.size()==1 && (PrismResourceManager.isComposite(files.getFirst()) || PrismArchive.accepts(files.getFirst()))) {
            PrismResourceManager.submitComposite(minecraft,files.getFirst(),text->dropInfo=text);
            return;
        }
        if(files.size()==1 && files.getFirst().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".glb")) {
            dropInfo=GlbPreview.replace(minecraft,dropSide,files.getFirst(),text->dropInfo=text); return;
        }
        if(files.isEmpty() || files.size()>2) { dropInfo="请拖入一至两份批次清单，或一个双引擎组合包"; return; }
        var inputs=List.copyOf(files);
        scanning=true; dropInfo="正在检查批次…";
        Thread.startVirtualThread(()->{
            var batches=new BatchShelf.Batch[2];
            try {
                for(var path:inputs) {
                    var batch=BatchShelf.read(path);
                    if(batches[batch.side()]!=null) throw new java.io.IOException("同一引擎每次只接收一份清单");
                    batches[batch.side()]=batch;
                }
                minecraft.execute(()->{
                    scanning=false;
                    for(var batch:batches) if(batch!=null) shelves[batch.side()].install(batch);
                    browsing=false; dropSide=batches[0]!=null?0:1;
                    dropInfo="已导入 · 在批量管理中选择模型";
                });
            } catch(java.io.IOException | RuntimeException ex) {
                String reason=ex instanceof BatchShelf.InvalidManifest?ex.getMessage():"请检查批次目录和读取权限";
                minecraft.execute(()->{ scanning=false; dropInfo="清单无效："+reason; });
            }
        });
    }
    private void modelPage() {
        card("GLB 导入  /  拖入游戏窗口",
            model("左侧 UE","left","点击选中左槽，再拖入单个 GLB"),
            model("右侧 Unity","right","点击选中右槽，再拖入单个 GLB"),
            model("恢复所选槽","restore","清除临时选择，重载本地文件或示例"));
        card("组合素材包  /  可拖入 .prismpack",
            model("一键导出","exportPack","导出当前两侧和联动到 config/prismweave/exports，自动打开目录"),
            model("选择单文件","selectPack","点击刷新并轮换 exports 里的包，或直接拖入 .prismpack"),
            model("一键导入","importPack","导入所选单文件包并加载；切换前请保存编辑"),
            model("保存当前配对","savePack","含两侧模型设置、关键帧、分层、动作挂点和已启用的粒子表、材质与贴图"),
            model("刷新组合包库","composite","读取 config/prismweave/packs 下的组合包"),
            model("上一包","prevPack","只切换选择，不更换当前模型"),model("下一包","nextPack","也可直接拖入 prismweave-pack.json"),
            model("加载所选包","loadPack","右侧显示当前使用的组合包；切换前请保存关键帧"));
        card("双模型对照  /  面向空地",
            model("并排预览","both","左侧 UE，右侧 Unity，独立播放"),
            model("骨骼时间轴","timeline","先开启预览，再拖动定位或逐帧查看"),
            model("材质通道","channel","点击切换，按住看景对照两侧"),
            model("只看左侧","unreal","单独查看 UE 模型"),model("只看右侧","unity","单独查看 Unity 模型"),
            model("停止预览","stop","停止模型并恢复物理材质视图"));
        card("动作联动  /  先开启预览，再按动作设置",
            model("编辑侧与动作","cueSide","点击切换 UE 或 Unity，右侧是当前动作名"),
            model("切换动作","cueNext","直接切换到下一段，双侧沿用当前同步方式"),
            model("动作材质","cueFinish","轮换原材质、冰蓝、熔金、金属；不改原始模型"),
            model("联动粒子","cueParticles","按动作进度播放本侧粒子，暂停和拖动时同步"),
            model("补齐各段挂点","cueFill","给预览中未配置的动作开启粒子，不覆盖已有设置"),
            model("生效时段","cueWindow","同时控制动作材质和粒子，时段外恢复原样"),
            model("重置本段","cueClear","只清除本侧当前动作的联动，不删除关键帧"));
        card("挂点特效  /  先打开联动粒子",
            model("追加挂点","cueAdd","新增并选中一个挂点，每侧每段最多四个"),
            model("选择挂点","pointSelect","点击轮换要编辑的挂点，不改变骨骼"),
            model("粒子挂点","cueBone","只切换所选点的骨骼，保留它的特效"),
            model("单点开关","pointOn","单独开关此点，关闭后仍保留设置"),
            model("单点特效","pointEffect","原轨迹、冰环、焰雨、紫星螺旋，沿用本侧粒子素材"),
            model("单点大小","pointSize","标准、放大至 150%、缩小至 60%"),
            model("单点时段","pointWindow","在本段生效时段内选取时段，独立播放完整轨迹"),
            model("移除末挂点","cueRemove","只移除最后添加的点和它的特效，保留首个挂点"),
            model("同步检查","cueCheck","已提交点数 / 生效点数、粒子数及最大采样时间差；点击查看特效"));
        card("永久素材库  /  保存在本机",
            model("缩略图画册","gallery","看首帧、分类、收藏或按名称查找，点卡片选择"),
            model("浏览库或批次","browse","打开本地素材库，再点回到临时批次"),
            model("当前模型入库","store","复制所选侧已加载的 GLB，编辑请在时间轴另存"),
            model("整侧批次入库","storeBatch","复制所选侧批次内的有效文件，单次最多读取 512 MiB"),
            model("按名称查找","search","两侧一起筛选，回车确认，留空显示全部"));
        card("候选管理  /  素材库与临时批次共用",
            model("UE 候选","ueBatch","点选左侧，查看批次统计"),model("Unity 候选","unityBatch","点选右侧，查看批次统计"),
            model("上一项","backItem","浏览当前侧清单，不会加载模型"),model("下一项","nextItem","浏览当前侧清单，不会加载模型"),
            model("切换异常项","errors","查看失败原因，再点切回可用项"),model("同名配对","pair","在另一侧查找唯一同名模型"),
            model("加载所选侧","loadOne","重载前请先保存编辑"),model("加载两侧","loadPair","一次重载两个候选，请先保存编辑"),
            model("移除所选清单","clearBatch","仅移出列表，不删除文件或卸载模型"));
        card("骨骼动画",
            model("播放控制","toggle","暂停或继续，不影响世界时间"),model("下一段动作","next","按文件顺序切换动作"),
            model("定格在一半","seek_50","两侧各停在当前动作的 50%"),
            model("跟随 UE 节拍","sync_unreal","保留各自动作，按左侧进度播放"),
            model("跟随 Unity 节拍","sync_unity","保留各自动作，按右侧进度播放"),
            model("借用 UE 动作","fromUE","把左侧动作传给右侧骨架"),
            model("借用 Unity 动作","fromUnity","把右侧动作传给左侧骨架"));
    }
    private void populate() {
        cards.clear(); lines.clear(); extent=0;
        if (particles) particlePage();
        else switch (tab) {
            case 0 -> {
                card("世界光影  /  不影响素材播放",choices(Key.QUALITY));
                card("独立特效",new Row(Kind.STUDIO,"特效工作台",null,null,"创作粒子、拖入 UE 或 Unity 参数，在当前世界预览"),
                    new Row(Kind.ACTION,"粒子性能设置",null,Action.PERFORMANCE,"调节粒子数量、画质和保护负载，不改世界光影"));
                card("色彩与镜头",toggle("自动曝光",Key.AUTO,"关闭后可用曝光倍率固定亮度"),
                    slider("曝光倍率",Key.EXPOSURE),slider("泛光强度",Key.BLOOM),
                    slider("色彩饱和度",Key.SATURATION),slider("暗角强度",Key.VIGNETTE),reset());
            }
            case 1 -> {
                card("光照采样",toggle("屏幕光照",Key.LIGHTING,"关闭补光和阴影，保留雾与调色"),
                    toggle("粒子照亮方块与模型",Key.PARTICLE_LIGHTS,"照亮可见表面和棱光实体模型，用 /prismweave grid lamp stress 测试双灯"),
                    toggle("光照预滤波",Key.PREFILTER,"降采样前平均同一表面，减少地面条纹"),
                    toggle("全分辨率光照",Key.FULL,"不缩小光照图，适合对照，显卡负担较大"));
                card("条纹排查",toggle("接触阴影",Key.CONTACT,"靠近物体的细阴影，仅均衡和电影启用"),
                    toggle("环境遮蔽",Key.OCCLUSION,"观察草丛和墙角附近的小范围变暗"),
                    toggle("光照差值视图",Key.DIFF,"暖色补光，蓝色变暗；退出本页自动关闭"),reset());
            }
            case 2 -> {
                Row mode=new Row(Kind.CHOICE,"",Key.AA_MODE,null,"快速省性能，时间模式更适合远景细纹");
                switch (settings.get(Key.AA_MODE)) {
                    case 1 -> card("抗锯齿模式",mode,slider("混合强度",Key.STRENGTH),reset());
                    case 2 -> card("抗锯齿模式",mode,
                        new Row(Kind.SLIDER,"历史权重",Key.HISTORY,null,"越高越稳定，拖影明显时调低，零为关闭"),
                        new Row(Kind.SLIDER,"防拖影",Key.REJECTION,null,"移动物体拖尾时调高，细节闪烁时调低"),
                        new Row(Kind.SLIDER,"细节锐化",Key.SHARPEN,null,"补回细节，地面条纹加重时调低"),
                        toggle("实体运动矢量",Key.ENTITY_MOTION,"跟踪头和四肢，减少移动时的拖尾"),
                        toggle("运动矢量视图",Key.MOTION_VIEW,"灰色静止，彩色移动，黄色无历史"),reset());
                    default -> card("抗锯齿模式",mode,reset());
                }
                card("棱光粒子  /  独立开关",
                    toggle("粒子抗锯齿",Key.PARTICLE_AA,"平滑小光点和遮罩边缘，关闭也会停用粒子历史"),
                    toggle("粒子时间抗锯齿",Key.PARTICLE_TAA,"时间模式下跟踪粒子运动，关闭可节省显存"),
                    toggle("半透明分层合成",Key.PARTICLE_OIT,"减少重叠时的颜色跳变，会额外占用显存"),
                    toggle("多深度透明缓冲",Key.PARTICLE_DUAL,"由远及近合成，时间模式下分别跟踪运动。会增加显存开销"),
                    new Row(Kind.SLIDER,"透明缓冲层数",Key.PARTICLE_LAYERS,null,"可选 2 到 4 层，自动调度时作为上限，按 F7 查看实际层数"),
                    toggle("自适应层数调度",Key.PARTICLE_AUTO_LAYERS,"按覆盖范围、远近分布和可用的显卡耗时调节，最少 1 层"),
                    toggle("自适应深度分层",Key.PARTICLE_AUTO_DEPTH,"根据可见粒子自动移动各道分界，下面的距离用于起步和取样失败时"),
                    new Row(Kind.SLIDER,"首层分界距离",Key.PARTICLE_SPLIT,null,"后续分界逐级翻倍，最多 64 格，过近的分界会自动错开"),
                    toggle("查看远层矢量",Key.PARTICLE_FAR_VIEW,"先开运动矢量视图，关闭此项看近层，开启看远层"));
                card("地面纹理  /  原版只读",info("渐远纹理级别","在原版视频设置中调整，建议先试 4"),
                    info("纹理过滤","斜看草地有条纹时可试各向异性过滤"),
                    new Row(Kind.VIDEO,"打开原版视频设置",null,null,"在原版设置里改动后，等资源重载完成"));
            }
            case 3 -> {
                card("模型与动画",action(Action.SWORD),action(Action.MANTA),action(Action.SCHOOL));
                card("粒子与诊断",action(Action.PERFORMANCE),action(Action.PAIR),action(Action.CLIP),action(Action.GPU),action(Action.STAR_RAIN),action(Action.STATS));
            }
            case MODEL_TAB -> modelPage();
            case 4 -> {
                card("界面风格",toggle("圆角卡片",Key.ROUND,"切换圆角与直角外观"),slider("圆角半径",Key.RADIUS),slider("背景遮罩",Key.DIM));
                card("强调色",choices(Key.ACCENT),reset());
            }
        }
        extent-=GAP;
        scroll=Math.clamp(scroll,0,maxScroll());
    }
    private int maxScroll() { return Math.max(0,extent-(bottom-top)); }
    private int footer() { return Math.min(bottom,top+extent); }
    private int ink() { return INKS[settings.get(Key.ACCENT)]; }
    private int radius() { return settings.get(Key.ROUND)==0?0:settings.get(Key.RADIUS); }
    private int start() { return left+(right-left)*51/100; }
    private int end() { return right-58; }
    private int choiceX(Key key,int i) { return left+10+(right-left-18)*i/(key==null?PRESETS.length:key.max+1); }
    private int activePreset() {
        for(var p:PrismSettings.Profile.values()) if(p.matches(settings.snapshot())) return p.ordinal();
        return -1;
    }
    private int thumbHeight() { return Math.max(12,(bottom-top)*(bottom-top)/extent); }
    private int thumbY() { return top+scroll*(bottom-top-thumbHeight())/maxScroll(); }
    private boolean disabled(Key key) {
        if (key==null) return false;
        var s=settings.snapshot();
        return switch(key) {
            case LIGHTING,DIFF,AUTO,EXPOSURE,BLOOM,SATURATION,VIGNETTE,
                 AA_MODE,STRENGTH,HISTORY,REJECTION,SHARPEN -> !s.on(Key.QUALITY);
            case CONTACT -> !s.on(Key.LIGHTING) || s.get(Key.QUALITY)<2;
            case PREFILTER -> !s.on(Key.QUALITY) || !s.on(Key.LIGHTING) || s.on(Key.FULL);
            case FULL,OCCLUSION -> !s.on(Key.QUALITY) || !s.on(Key.LIGHTING);
            case ENTITY_MOTION -> !s.temporal();
            case PARTICLE_TAA -> !s.temporal() || !s.on(Key.PARTICLE_AA);
            case MOTION_VIEW -> !s.on(Key.QUALITY) || !s.temporal() || !s.on(Key.ENTITY_MOTION);
            case PARTICLE_FPS -> !s.on(Key.PARTICLE_BUDGET) && !s.autoScale() && !s.timedLayers();
            case PARTICLE_GPU_SHARE -> !s.on(Key.GPU_TIMING) || disabled(Key.PARTICLE_FPS);
            case PARTICLE_AUTO_SCALE -> !s.on(Key.PARTICLE_OIT) || !s.on(Key.GPU_TIMING);
            case PARTICLE_HALF -> !s.on(Key.PARTICLE_OIT) || s.autoScale();
            case PARTICLE_FINE -> !s.on(Key.PARTICLE_OIT) || !(s.autoScale() || s.on(Key.PARTICLE_HALF));
            case PARTICLE_DUAL -> !s.on(Key.PARTICLE_OIT) && (disabled(Key.PARTICLE_TAA) || !s.on(Key.PARTICLE_TAA));
            case PARTICLE_AUTO_LAYERS,PARTICLE_AUTO_DEPTH,PARTICLE_SPLIT,PARTICLE_LAYERS -> disabled(Key.PARTICLE_DUAL) || !s.on(Key.PARTICLE_DUAL);
            case PARTICLE_FAR_VIEW -> disabled(Key.PARTICLE_TAA) || !s.on(Key.PARTICLE_TAA) || disabled(Key.PARTICLE_SPLIT) || disabled(Key.MOTION_VIEW) || !s.on(Key.MOTION_VIEW);
            case RADIUS -> !s.on(Key.ROUND);
            default -> false;
        };
    }
    private int lineAt(double x,double y) {
        if (x<left+5 || x>=right-5 || y<top || y>=bottom) return -1;
        for (int i=0;i<lines.size();i++) {
            int dy=top+lines.get(i).y-scroll;
            if (y>=dy && y<dy+ROW) return i;
        }
        return -1;
    }
    private static boolean inside(double x,double y,int l,int t,int r,int b) {
        return x>=l && x<r && y>=t && y<b;
    }
    private static void box(GuiGraphicsExtractor g,int x,int y,int w,int h,int r,int color) {
        if (w<=0 || h<=0) return;
        r=Math.min(r,Math.min(w,h)/2);
        if (h>r*2) g.fill(x,y+r,x+w,y+h-r,color);
        for (int i=0;i<r;i++) {
            double d=r-i-.5;
            int cut=(int)Math.round(r-Math.sqrt(r*r-d*d));
            g.fill(x+cut,y+i,x+w-cut,y+i+1,color);
            g.fill(x+cut,y+h-i-1,x+w-cut,y+h-i,color);
        }
    }
    private void label(GuiGraphicsExtractor g,String s,int x,int y,int color) { g.text(font,s,x,y-4,color,false); }
    private void center(GuiGraphicsExtractor g,String s,int x,int y,int color) { label(g,s,x-font.width(s)/2,y,color); }
    private void aligned(GuiGraphicsExtractor g,String s,int r,int y,int color) { label(g,s,r-font.width(s),y,color); }
    private String fit(String text,int width) {
        return font.width(text)<=width?text:font.plainSubstrByWidth(text,Math.max(0,width-font.width("...")))+"...";
    }
    private void icon(GuiGraphicsExtractor g,int id,int x,int y,int color) {
        switch (id) {
            case 0 -> {
                for (int i=-1;i<=1;i++) {
                    int yy=y+4*i, xx=x+(i==0?3:-2);
                    g.fill(x-6,yy,x+6,yy+1,color);
                    g.fill(xx-1,yy-1,xx+2,yy+2,color);
                }
            }
            case 1 -> {
                box(g,x-3,y-3,7,7,3,color);
                for (int i=-1;i<=1;i+=2) {
                    g.fill(x+5*i,y,x+5*i+2,y+1,color);
                    g.fill(x,y+5*i,x+1,y+5*i+2,color);
                    for (int j=-1;j<=1;j+=2) g.fill(x+4*i,y+4*j,x+4*i+1,y+4*j+1,color);
                }
            }
            case 2 -> {
                for (int i=0;i<4;i++) g.fill(x-6+i*3,y+3-i*3,x-2+i*3,y+6-i*3,color);
            }
            case 3 -> {
                for (int i=0;i<5;i++) g.fill(x-3+i*2,y-5+i,x-1+i*2,y+6-i,color);
            }
            case MODEL_TAB -> {
                for(int i=-5;i<=5;i++) {
                    int dy=Math.abs(i)/2;
                    g.fill(x+i,y-6+dy,x+i+1,y-5+dy,color);
                    g.fill(x+i,y-dy,x+i+1,y-dy+1,color);
                    g.fill(x+i,y+6-dy,x+i+1,y+7-dy,color);
                }
                for(int i=-1;i<=1;i++) g.fill(x+i*5,y-Math.abs(i)*3,x+i*5+1,y+6-Math.abs(i)*2,color);
            }
            default -> {
                for (int i=0;i<4;i++) box(g,x-5+i%2*6,y-5+i/2*6,5,5,2,INKS[i]);
            }
        }
    }
    private void navigation(GuiGraphicsExtractor g,int mx,int my) {
        box(g,rail,6,44,height-12,radius(),0xf5211e20);
        center(g,"棱光",rail+22,18,ink());
        indicator+=(tab-indicator)*ease;
        int marker=navY+Math.round(indicator*navStep);
        box(g,rail+3,marker+1,38,navStep-2,Math.min(radius(),8),0x30ffffff&ink());
        box(g,rail,marker+navStep/2-6,2,12,1,ink());
        for (int i=0;i<tabs.length;i++) {
            int y=navY+i*navStep;
            boolean active=i==tab, hover=inside(mx,my,rail,y,rail+44,y+navStep);
            if (!active && hover) box(g,rail+3,y+1,38,navStep-2,Math.min(radius(),7),0x14ffffff);
            int color=active?ink():hover?TEXT:MUTED;
            icon(g,i,rail+22,y+navStep/2-6,color);
            center(g,tabs[i],rail+22,y+navStep/2+8,color);
        }
        center(g,"ESC",rail+22,height-17,MUTED);
    }
    private String status() {
        if (failed.getAsBoolean()) return "绘制失败 · 重选画质";
        var s=settings.snapshot();
        if (particles) {
            var guard=ParticleResourceScheduler.guard;
            return guard.cooling(System.nanoTime())?"保护冷却中":guard.limited()?"保护降载中":"卡顿保护已开启";
        }
        if(tab==MODEL_TAB) return searching?(naming==NAME_PACK?"包名 · 回车保存 · Esc 取消":"输入模型名 · 回车确认 · Esc 取消"):dropInfo;
        if (!s.on(Key.QUALITY)) return "原版画面 · 可显示素材";
        if (s.on(Key.DIFF)) return "暖色补光  /  蓝色变暗";
        if (s.on(Key.MOTION_VIEW) && !disabled(Key.MOTION_VIEW)) return "左蓝右橙  /  黄为新部件";
        String aa=s.temporal()?(settings.historyReady?"TAA 稳定中":"TAA 采样中"):s.aa()?"FXAA":"无抗锯齿";
        return MODES[s.get(Key.QUALITY)]+"  /  "+aa+(s.on(Key.LIGHTING)?"  /  1:"+s.lightScale():"  /  无补光");
    }
    private int axisLeft() { return Math.max(18,(width-450)/2); }
    private void editorRow(GuiGraphicsExtractor g,int y,int mx,int my,String... captions) {
        int x=axisLeft(), span=width-2*x;
        for(int i=0;i<captions.length;i++) {
            int a=x+span*i/6,b=x+span*(i+1)/6;
            boolean hover=inside(mx,my,a,y,b,y+19);
            box(g,a,y+1,b-a-2,17,4,hover?ink():0xff40383c);
            center(g,fit(captions[i],b-a-4),(a+b)/2-1,y+10,hover?DARK:TEXT);
        }
    }
    private void drawEditor(GuiGraphicsExtractor g,int mx,int my,ModelMotion.Cursor cursor) {
        int x=axisLeft(),r=width-x;
        box(g,x-10,4,r-x+20,poseEditing?85:93,7,0xed191618);
        var source=GlbPreview.editor(timelineSide);
        var layer=source==null?null:source.edits.layer(cursor.name(),layerIndex);
        if(multi && source!=null) editorRow(g,8,mx,my,"层 "+(layerIndex+1),layer==null?"加动作":layer.source(),"套选区","−10%","+10%","移除层");
        else editorRow(g,8,mx,my,poseEditing?"收起":"编关键帧","下一段",graph?(handles?"看曲线":"调手柄"):"混合 −",graph?"导出全部":"混合 +",GlbPreview.environmentName(),"反射图");
        String title=(poseEditing?"":GlbPreview.director.label()+" · ")+cursor.name()+GlbPreview.mixName(timelineSide);
        if(multi) title=layer==null?"勾选轨道后点加动作":layer.percent()+"% · "+layer.mask().size()+" 骨 · "+layer.source();
        String notice=editNotice.isEmpty()?(multi?"Ctrl+C 复制 / V 粘贴":GlbPreview.viewName()):editNotice;
        notice=fit(notice,(r-x)/2);
        aligned(g,notice,r,33,ink()); label(g,fit(title,r-x-font.width(notice)-7),x,33,TEXT);
        if(!poseEditing) {
            var d=GlbPreview.director;
            editorRow(g,44,mx,my,d.binding(0),d.binding(1),d.binding(2),d.automatic()?"关自动":"开自动","加整段","从此加");
            editorRow(g,66,mx,my,"撤末段","清空","串播"+d.count(),"中断","反射"+GlbPreview.bounces,GlbPreview.contact?"接触开":"接触关");
            return;
        }
        var asset=GlbPreview.editor(timelineSide);
        if(asset==null) { label(g,"当前正借用动作，按 Tab 切到动作来源侧编辑",x,56,MUTED); return; }
        if(trackSource[timelineSide]!=asset) {
            trackSource[timelineSide]=asset; marked.get(timelineSide).clear(); firstTrack[timelineSide]=0;
        }
        int index=selectedBone[timelineSide]%asset.bones().size(); int node=asset.bones().get(index);
        var curve=asset.edits.keys(cursor.name(),node);
        int value=asset.edits.at(cursor,node).values()[editAxis];
        String detail=AXES[editAxis]+" "+value+(editAxis<3?"°":" cm")+"  ·  "+(curve.containsKey(cursor.frame())?"有键":"无键");
        aligned(g,detail,r,49,TEXT);
        label(g,fit((index+1)+"/"+asset.bones().size()+"  "+asset.boneName(node),r-x-font.width(detail)-8),x,49,ink());
        editorRow(g,64,mx,my,"上骨","下骨",AXES[editAxis],editAxis<3?"−5°":"−1 cm",editAxis<3?"+5°":"+1 cm","保存");
        if(multi) { drawTracks(g,asset,cursor,mx,my); return; }
        if(graph) {
            drawGraph(g,cursor,curve);
            editorRow(g,height-95,mx,my,"上个键","下个键",asset.edits.at(cursor,node).ease().label,"导出GLB","删键","返回键");
        } else {
            editorRow(g,89,mx,my,"多轨","撤销","重做","复制键","复制轨","粘贴");
            editorRow(g,height-95,mx,my,"上个键","下个键","插入键","归零键","删键","曲线");
        }
        for(int frame:curve.keySet()) {
            int point=x+Math.round((r-x)*(float)frame/cursor.intervals());
            g.fill(point-1,height-51,point+2,height-38,0xff73e8d3);
        }
    }
    private void editorButton(int action) {
        var cursor=GlbPreview.cursor(minecraft,timelineSide); if(cursor==null) return;
        editNotice="";
        dragFrame=-1;
        if(action!=2) handles=false;
        if(multi && action<6 && GlbPreview.editor(timelineSide)!=null) { layerButton(action); return; }
        if(!multi && action>=21) { clipboard(action==23,action==22); return; }
        if(action==0) { poseEditing=!poseEditing; graph=false; multi=false; return; }
        if(action==19 || action==20) { history(action==20); return; }
        if(action==18 || multi && action==17) {
            var asset=GlbPreview.editor(timelineSide); if(asset==null) return;
            multi=!multi; graph=false;
            if(multi) {
                int index=selectedBone[timelineSide]%asset.bones().size();
                firstTrack[timelineSide]=index; trackPage(asset,0);
                var selection=marked.get(timelineSide); if(selection.isEmpty()) selection.add(asset.bones().get(index));
                editNotice="点骨名多选 · 点轨道定位";
            }
            return;
        }
        if(multi && (action>=12 || action==9 || action==10)) {
            var asset=GlbPreview.editor(timelineSide); if(asset==null) return;
            var selection=marked.get(timelineSide);
            if(action==21 || action==22) { trackPage(asset,action==21?-visibleTracks():visibleTracks()); return; }
            if(action==23) { selection.clear(); return; }
            if(action==15) { selection.addAll(asset.bones()); return; }
            var op=switch(action) {
                case 9,10 -> PoseKeys.Group.CHANGE; case 12,13 -> PoseKeys.Group.MOVE;
                case 14 -> PoseKeys.Group.INSERT; default -> PoseKeys.Group.DELETE;
            };
            int delta=switch(action) { case 9,10 -> (action==9?-1:1)*(editAxis<3?5:1); case 12 -> -1; case 13 -> 1; default -> 0; };
            GlbPreview.transport(minecraft,true,cursor.advance(0));
            editNotice=asset.edits.group(cursor,selection,op,editAxis,delta);
            if(op==PoseKeys.Group.MOVE && editNotice.startsWith("已修改")) GlbPreview.transport(minecraft,true,cursor.advance(delta));
            return;
        }
        if(action==17) { graph=!graph; if(graph) editNotice="点图加键 · 上下拖动"; return; }
        if(graph && (action==15 || action==3)) { editNotice=GlbPreview.export(timelineSide,action==3,text->editNotice=text); return; }
        if(graph && action==2) {
            if(handles) { handles=false; return; }
            var source=GlbPreview.editor(timelineSide); if(source==null) return;
            if(cursor.frame()==cursor.intervals()) { editNotice="末帧没有后续曲线"; return; }
            int bone=source.bones().get(selectedBone[timelineSide]%source.bones().size());
            GlbPreview.transport(minecraft,true,cursor.advance(0));
            handles=source.edits.put(cursor.name(),bone,cursor.frame(),source.edits.at(cursor,bone).style(PoseKeys.Ease.BEZIER));
            editNotice=handles?"拖橙蓝点 · 横时间 纵进度":"已达 4096 键上限"; return;
        }
        if(action<=3) { editNotice=GlbPreview.adjustMotion(minecraft,timelineSide,(action==1?0:action==2?-10:10)); return; }
        if(action==4) { GlbPreview.cycleEnvironment(); return; }
        if(action==5) { GlbPreview.toggleReflection(); return; }
        var asset=GlbPreview.editor(timelineSide); if(asset==null) return;
        int size=asset.bones().size();
        if(action==6 || action==7) { selectedBone[timelineSide]=Math.floorMod(selectedBone[timelineSide]+(action==6?-1:1),size); return; }
        if(action==8) { editAxis=(editAxis+1)%6; return; }
        if(action==11) { editNotice=GlbPreview.save(timelineSide); return; }
        int node=asset.bones().get(selectedBone[timelineSide]%size);
        int f=cursor.frame(); var curve=asset.edits.keys(cursor.name(),node);
        if(action==12 || action==13) {
            Integer key=action==12?curve.lowerKey(f):curve.higherKey(f);
            if(key!=null) GlbPreview.transport(minecraft,true,(double)key/cursor.intervals());
            else editNotice="该方向没有关键帧";
            return;
        }
        GlbPreview.transport(minecraft,true,cursor.advance(0));
        var value=asset.edits.at(cursor,node);
        if(action==9 || action==10) value=value.change(editAxis,(action==9?-1:1)*(editAxis<3?5:1));
        if(graph && action==14) {
            if(f==cursor.intervals()) { editNotice="末帧没有后续曲线"; return; }
            var modes=PoseKeys.Ease.values(); value=value.style(modes[(value.ease().ordinal()+1)%modes.length]);
        }
        if(action==15) value=value.ease()==PoseKeys.Ease.BEZIER?PoseKeys.Offset.ZERO.bend(value.handles()):PoseKeys.Offset.ZERO.style(value.ease());
        if(action==16) value=null;
        editNotice=asset.edits.put(cursor.name(),node,f,value)?"已修改 · 记得保存":"已达 4096 键上限";
    }
    private void drawTimeline(GuiGraphicsExtractor g,int mx,int my) {
        int x=axisLeft(), r=width-x, y=height-44;
        box(g,x-10,y-28,r-x+20,67,7,0xed191618);
        var cursor=GlbPreview.cursor(minecraft,timelineSide);
        String[] buttons={timelineSide==0?"UE":"Unity","上一帧",GlbPreview.paused()?"播放":"暂停","下一帧","材质","返回"};
        for(int i=0;i<buttons.length;i++) {
            int a=x+(r-x)*i/6,b=x+(r-x)*(i+1)/6;
            boolean over=inside(mx,my,a,y+12,b,y+32);
            box(g,a,y+13,b-a-2,18,4,over?ink():0xff40383c);
            center(g,buttons[i],(a+b)/2-1,y+22,over?DARK:i==2?ink():TEXT);
        }
        if(cursor==null) { label(g,"预览已结束，请返回并重新播放",x,y-12,MUTED); return; }
        String position=String.format(java.util.Locale.ROOT,"%.2f / %.2f 秒   %d/%d 帧",cursor.phase()*cursor.duration(),cursor.duration(),cursor.frame(),cursor.intervals());
        aligned(g,position,r,y-16,TEXT);
        label(g,fit(GlbPreview.syncLabel(timelineSide,cursor)+" · "+cursor.name(),r-x-font.width(position)-8),x,y-16,ink());
        int head=x+(int)Math.round(cursor.phase()*(r-x));
        g.fill(x,y-1,r,y+2,0xff60545a);
        if(head>x) g.fill(x,y-1,head,y+2,ink());
        for(int i=0;i<=20;i++) {
            int t=x+i*(r-x)/20;
            g.fill(t,y-(i%5==0?5:3),t+1,y+4,MUTED);
        }
        drawEditor(g,mx,my,cursor);
        box(g,head-2,y-7,5,15,2,ink());
    }
    private void scrub(double x) {
        handles=false;
        double phase=Math.clamp((x-axisLeft())/(width-2*axisLeft()),0,1);
        GlbPreview.transport(minecraft,true,phase);
    }
    private void timelineButton(int button) {
        dragFrame=-1;
        handles=false;
        if(button==0) editNotice="";
        var cursor=GlbPreview.cursor(minecraft,timelineSide);
        switch(button) {
            case 0 -> { if(GlbPreview.cursor(minecraft,1-timelineSide)!=null) timelineSide=1-timelineSide; }
            case 1,3 -> { if(cursor!=null) GlbPreview.transport(minecraft,true,cursor.advance(button-2)); }
            case 2 -> GlbPreview.transport(minecraft,!GlbPreview.paused(),null);
            case 4 -> GlbPreview.cycleView();
            case 5 -> { timeline=false; scrubbing=false; }
        }
    }
    @Override public void extractRenderState(GuiGraphicsExtractor g,int mx,int my,float partial) {
        if(gallery) { drawGallery(g,mx,my,partial); return; }
        if(timeline) { drawTimeline(g,mx,my); return; }
        if (peek) return;
        long now=System.nanoTime();
        ease=(float)(1-Math.exp(-18.0*Math.clamp((now-lastDraw)*1e-9,0,0.25)));
        lastDraw=now;
        int alpha=settings.get(Key.DIM)*255/100;
        if (alpha!=0) g.fill(0,0,width,height,(alpha<<24)|0x100e14);
        navigation(g,mx,my);
        int middle=top-16;
        box(g,left,top-28,right-left,23,radius(),0xf41e1b1d);
        label(g,(particles?"粒子":"棱光")+"  /  "+tabs[tab],left+11,middle,TEXT);
        var loading=tab==MODEL_TAB?GlbPreview.progress():null;
        if(loading==null) aligned(g,fit(status(),right-left-123),right-28,middle,ink());
        else {
            int x=left+95,end=right-28;
            aligned(g,fit(loading.percent()+"% · "+loading.stage(),end-x),end,middle-2,ink());
            g.fill(x,middle+5,end,middle+7,0xff50494b);
            int filled=(end-x)*loading.percent()/100;
            if(filled>0) g.fill(x,middle+5,x+filled,middle+7,ink());
        }
        boolean close=inside(mx,my,right-24,top-28,right,top-5);
        box(g,right-21,middle-8,16,16,6,close?0xff73474b:0xff3c3436);
        for (int i=-3;i<=3;i++) {
            g.fill(right-13+i,middle+i,right-12+i,middle+i+1,TEXT);
            g.fill(right-13+i,middle-i,right-12+i,middle-i+1,TEXT);
        }
        int hovered=lineAt(mx,my);
        g.enableScissor(left,top,right,bottom);
        for (var card:cards) {
            int y=top+card.top-scroll;
            if (y>=bottom || y+card.size()<=top) continue;
            box(g,left+1,y+2,right-left-2,card.size(),radius(),0x52000000);
            box(g,left,y,right-left,card.size(),radius(),0xff433b3f);
            box(g,left+1,y+1,right-left-2,card.size()-2,Math.max(0,radius()-1),0xff191618);
            box(g,left+11,y+8,2,8,1,ink());
            label(g,card.name,left+18,y+12,ink());
            int x=left+26+font.width(card.name);
            if (x<right-12) g.fill(x,y+12,right-12,y+13,0x24ffffff);
        }
        for (int i=0;i<lines.size();i++) {
            var line=lines.get(i);
            int y=top+line.y-scroll;
            if (y+ROW<=top || y>=bottom) continue;
            drawLine(g,i,line.row,y,mx,hovered==i);
            if(i==editing) drawInput(g,right-49,y+ROW/2-8,37,mx,my,partial);
            else if(textRow(line.row)) drawInput(g,start(),y+ROW/2-8,right-12-start(),mx,my,partial);
        }
        g.disableScissor();
        if (maxScroll()>0) {
            box(g,right+3,top,2,bottom-top,1,0x66000000);
            box(g,right+2,thumbY(),scrollDrag?5:3,thumbHeight(),1,ink());
        }
        int target=hovered>=0?hovered:focus;
        String hint=editing>=0?"输入整数 · 回车确认 · Esc 取消":target>=0?lines.get(target).row.hint:
            maxScroll()>0?"滚轮浏览 · 调整即时生效，关闭保存":"调整即时生效 · 关闭自动保存";
        box(g,left,footer()+4,right-left,19,Math.min(6,radius()),0xe51e1b1d);
        label(g,fit(hint,right-left-80),left+9,footer()+13,MUTED);
        boolean over=inside(mx,my,right-65,footer()+4,right,footer()+23);
        box(g,right-60,footer()+6,56,15,6,over?ink():ink()&0x25ffffff);
        center(g,"按住看景",right-32,footer()+13,over?DARK:ink());
    }
    private void drawLine(GuiGraphicsExtractor g,int index,Row row,int y,int mx,boolean hover) {
        int cy=y+ROW/2, r=right-12;
        int value=row.key==null?0:settings.get(row.key);
        boolean lit=hover || focus==index;
        if (lit && row.kind!=Kind.CHOICE) box(g,left+6,y+1,right-left-12,ROW-2,4,0x13ffffff);
        if (row.kind!=Kind.CHOICE && row.kind!=Kind.RESET)
            label(g,fit(row.label,start()-left-16),left+12,cy,lit?ink():TEXT);
        switch (row.kind) {
            case TOGGLE -> {
                int k=row.key.ordinal();
                switches[k]+=(value-switches[k])*ease;
                box(g,r-26,cy-7,26,14,7,value==1?ink():0xff524a4c);
                box(g,r-24+Math.round(switches[k]*12),cy-5,10,10,5,value==1?DARK:TEXT);
            }
            case SLIDER -> {
                int knob=start()+(end()-start())*(value-row.key.min)/(row.key.max-row.key.min);
                box(g,start(),cy-2,end()-start(),4,2,0xff554b4c);
                box(g,start(),cy-2,knob-start(),4,2,ink());
                box(g,knob-3,cy-7,6,14,2,DARK);
                box(g,knob-1,cy-6,3,12,1,ink());
                if(editing==index) break;
                box(g,r-37,cy-8,37,16,4,0xff62585a);
                box(g,r-36,cy-7,35,14,3,0xff171416);
                String unit=switch(row.key) {
                    case PARTICLE_MEMORY -> "M";
                    case PARTICLE_SPLIT -> "格";
                    case PARTICLE_LAYERS -> "层";
                    case PARTICLE_STEPS -> "步";
                    case RADIUS, PARTICLE_FPS, PARTICLE_CLIP_CAP -> "";
                    default -> "%";
                };
                center(g,value+unit,r-18,cy,TEXT);
            }
            case LIVE -> {
                var p=ParticleResourceScheduler.performance();
                String text=row.label.equals("当前上限")?ParticleResourceScheduler.clipLimit()+" 颗 / "+ParticleResourceScheduler.stepLimit()+" 步":
                    p.percent()+"%  /  "+(p.gpuMs()<0?"未计时":Math.round(p.gpuMs()*100)/100.0+" ms");
                aligned(g,fit(text,r-start()+5),r,cy,ink());
            }
            case PRESETS, CHOICE -> {
                boolean palette=row.key==Key.ACCENT;
                if(row.kind==Kind.PRESETS) value=activePreset();
                String[] labels=row.kind==Kind.PRESETS?PRESETS:palette?COLORS:row.key==Key.AA_MODE?AA:MODES;
                for (int i=0;i<labels.length;i++) {
                    int x=choiceX(row.key,i),w=choiceX(row.key,i+1)-x-3;
                    boolean over=hover && mx>=x && mx<x+w;
                    int tint=palette?INKS[i]:ink();
                    box(g,x,cy-8,w,17,7,value==i?tint:over || focus==index?0xff8a7b7e:0xff51494c);
                    if (value!=i) box(g,x+1,cy-7,w-2,15,6,0xff221e20);
                    center(g,labels[i],x+w/2,cy,value==i?DARK:palette?tint:TEXT);
                }
            }
            case STUDIO -> aligned(g,"创作  /  时间轴   >",r,cy,ink());
            case ACTION -> {
                String key=fit(row.action.shortcut(),right-start()-40);
                int w=font.width(key)+12;
                box(g,r-w-12,cy-7,w,15,4,0xff3c3538);
                center(g,key,r-12-w/2,cy,ink());
                aligned(g,">",r,cy,MUTED);
            }
            case INFO -> {
                String s=row.label.equals("纹理过滤")?switch (minecraft.options.textureFiltering().get()) {
                    case ANISOTROPIC -> "各向异性";
                    case RGSS -> "RGSS";
                    default -> "关闭";
                }:minecraft.options.mipmapLevels().get().toString();
                aligned(g,s,r,cy,ink());
            }
            case MODEL -> {
                if(textRow(row)) break;
                int side=switch(row.command) { case "left","ueBatch" -> 0; case "right","unityBatch" -> 1; default -> -1; };
                String text=switch(row.command) {
                    case "gallery" -> scanning?"处理中…":"分类与收藏  >";
                    case "browse" -> scanning?"处理中…":browsing?"素材库  >":"临时批次  >";
                    case "search" -> browsing && !query.isEmpty()?query:"输入关键词  >";
                    case "exportPack" -> scanning?"处理中…":"保存为单文件  >";
                    case "selectPack" -> selectedArchive==null?"轮换 exports  >":selectedArchive.getFileName().toString();
                    case "importPack" -> selectedArchive==null?"检查 exports  >":"入库并加载  >";
                    case "savePack" -> "双模型与联动  >";
                    case "cueSide","cueFinish","cueParticles","cueBone","cueAdd","cueRemove","pointSelect","pointOn","pointEffect","pointSize","pointWindow","cueCheck","cueWindow","cueClear" -> GlbPreview.cueLabel(dropSide,row.command);
                    case "cueNext" -> "下一段  >";
                    case "cueFill" -> "仅填空白  >";
                    case "composite" -> scanning?"处理中…":packLabel();
                    case "prevPack" -> "<  上一包";
                    case "nextPack" -> "下一包  >";
                    case "loadPack" -> GlbPreview.busy()?"加载中…":GlbPreview.activePack().isEmpty()?"加载  >":"当前："+GlbPreview.activePack();
                    case "store","storeBatch" -> dropSide==0?"UE  >":"Unity  >";
                    case "ueBatch","unityBatch" -> (browsing?"库 ":"")+activeShelves()[side].label();
                    case "nextItem","backItem","clearBatch","loadOne" -> dropSide==0?"UE  >":"Unity  >";
                    case "errors" -> activeShelves()[dropSide].stats();
                    case "left","right" -> GlbPreview.summary(side);
                    case "channel" -> GlbPreview.viewName()+"  >";
                    case "toggle" -> GlbPreview.paused()?"继续  >":"暂停  >";
                    case "restore" -> dropSide==0?"左侧 UE  >":"右侧 Unity  >";
                    default -> ">";
                };
                if(side==dropSide) box(g,left+6,cy-6,2,12,1,ink());
                aligned(g,fit(text,r-start()+4),r,cy,side<0 || side==dropSide?ink():MUTED);
            }
            case VIDEO -> aligned(g,">",r,cy,ink());
            case RESET -> center(g,row.label,(left+right)/2,cy,lit?ink():MUTED);
        }
        if (disabled(row.key)) box(g,left+5,y,right-left-10,ROW,4,0x9f191618);
    }
    private void assign(Key key,int value) {
        if (key==Key.QUALITY) quality.accept(key.limit(value));
        else settings.set(key,value);
        if (disabled(Key.MOTION_VIEW)) settings.set(Key.MOTION_VIEW,0);
        if (key==Key.AA_MODE) { focus=0; scroll=0; populate(); }
    }
    private void commit() {
        if(editing<0) return;
        var key=lines.get(editing).row.key;
        String value=inputValue();
        editing=-1; endInput();
        if(!value.isEmpty()) assign(key,Integer.parseInt(value));
    }
    private void changeTab(int next) {
        if(!particles && Math.floorMod(next,tabs.length)==MODEL_TAB) {
            commit();
            focus=drag=-1;
            minecraft.gui.setScreen(new ModelPickerScreen(this,dropSide));
            return;
        }
        showTab(next);
    }
    void modelSettings(int side) {
        dropSide=side;
        showTab(MODEL_TAB);
        minecraft.gui.setScreen(this);
    }
    private void showTab(int next) {
        commit();
        focus=drag=-1;
        positions[tab]=scroll;
        clearViews();
        tab=Math.floorMod(next,tabs.length);
        scroll=positions[tab];
        populate();
    }
    private void dragTo(double x) {
        Key key=lines.get(drag).row.key;
        double portion=Math.clamp((x-start())/(end()-start()),0.0,1.0);
        assign(key,key.min+(int)Math.round(portion*(key.max-key.min)));
    }
    private void activate(int i, double x, boolean keyboard) {
        Row row=lines.get(i).row;
        Key key=row.key;
        if (disabled(key)) return;
        switch (row.kind) {
            case STUDIO -> minecraft.gui.setScreen(new FxStudioScreen(this));
            case ACTION -> {
                if (row.action==Action.PERFORMANCE) minecraft.gui.setScreen(new PrismScreen(settings,failed,quality,run,true));
                else { onClose(); run.accept(row.action); }
            }
            case PRESETS -> {
                int selected=keyboard?(activePreset()+1)%PRESETS.length:-1;
                if (!keyboard) for(int j=0;j<PRESETS.length;j++) if(x>=choiceX(null,j) && x<choiceX(null,j+1)) selected=j;
                if(selected>=0) settings.profile(PrismSettings.Profile.values()[selected]);
            }
            case LIVE -> { }
            case MODEL -> {
                var candidates=activeShelves();
                switch(row.command) {
                    case "gallery","browse","store","storeBatch","search" -> libraryAction(row.command);
                    case "left","right" -> {
                        dropSide=row.command.equals("left")?0:1;
                        dropInfo=dropSide==0?"拖入 GLB 到左侧 UE":"拖入 GLB 到右侧 Unity";
                    }
                    case "timeline" -> {
                        timelineSide=GlbPreview.cursor(minecraft,dropSide)!=null?dropSide:1-dropSide;
                        timeline=GlbPreview.cursor(minecraft,timelineSide)!=null;
                        if(!timeline) dropInfo="请先开启模型预览";
                    }
                    case "ueBatch","unityBatch" -> {
                        dropSide=row.command.equals("ueBatch")?0:1;
                        var e=candidates[dropSide].selected();
                        dropInfo=e==null?candidates[dropSide].stats():e.note();
                    }
                    case "backItem","nextItem" -> dropInfo=candidates[dropSide].step(row.command.equals("backItem")?-1:1);
                    case "errors" -> dropInfo=candidates[dropSide].toggle();
                    case "pair" -> dropInfo=candidates[dropSide].match(candidates[1-dropSide]);
                    case "loadPair","loadOne" -> dropInfo=GlbPreview.loadSelection(minecraft,candidates,dropSide,row.command.equals("loadPair"),text->dropInfo=text);
                    case "clearBatch" -> {
                        if(browsing) dropInfo="库内副本不会被移除，请先切回批次";
                        else { shelves[dropSide].clear(); dropInfo="已移出清单，源文件不变"; }
                    }
                    case "restore" -> dropInfo=GlbPreview.replace(minecraft,dropSide,null,text->dropInfo=text);
                    case "exportPack","importPack","selectPack","savePack","composite","prevPack","nextPack","loadPack" -> packAction(row.command);
                    case "cueFill" -> dropInfo=GlbPreview.fillCues();
                    case "cueSide" -> { dropSide=1-dropSide; dropInfo=GlbPreview.cueLabel(dropSide,"cueSide"); }
                    case "cueNext" -> dropInfo=GlbPreview.cursor(minecraft,dropSide)==null?"请先预览此侧":GlbPreview.adjustMotion(minecraft,dropSide,0);
                    case "cueFinish","cueParticles","cueBone","cueAdd","cueRemove","pointSelect","pointOn","pointEffect","pointSize","pointWindow","cueCheck","cueWindow","cueClear" -> dropInfo=GlbPreview.changeCue(dropSide,row.command);
                    case "channel" -> GlbPreview.cycleView();
                    default -> {
                        onClose();
                        GlbPreview.ask(row.command.equals("toggle")?(GlbPreview.paused()?"resume":"pause"):row.command);
                    }
                }
            }
            case TOGGLE -> assign(key,1-settings.get(key));
            case SLIDER -> {
                if (keyboard || x>=right-51) {
                    editing=i; revealTextRow();
                    beginInput(row.label,Integer.toString(settings.get(key)),Format.INTEGER,4);
                }
                else if (x>=start()-5) { drag=i; dragTo(x); }
            }
            case CHOICE -> {
                if (keyboard) assign(key,(settings.get(key)+1)%(key.max+1));
                else for (int c=0;c<=key.max;c++) if (x>=choiceX(key,c) && x<choiceX(key,c+1)) { assign(key,c); break; }
            }
            case RESET -> {
                if (tab==2) {
                    for (Key k:new Key[]{Key.STRENGTH,Key.HISTORY,Key.REJECTION,Key.SHARPEN,Key.ENTITY_MOTION,Key.MOTION_VIEW,Key.AA_MODE,Key.PARTICLE_AA,Key.PARTICLE_TAA,Key.PARTICLE_OIT,Key.PARTICLE_DUAL,Key.PARTICLE_LAYERS,Key.PARTICLE_AUTO_LAYERS,Key.PARTICLE_AUTO_DEPTH,Key.PARTICLE_SPLIT,Key.PARTICLE_FAR_VIEW}) assign(k,k.initial);
                } else for (var line:lines) if (line.row.key!=null) assign(line.row.key,line.row.key.initial);
            }
            case VIDEO -> minecraft.gui.setScreen(new VideoSettingsScreen(this,minecraft,minecraft.options));
            case INFO -> { }
        }
    }
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean twice) {
        double x=event.x(), y=event.y();
        if((searching || editing>=0) && super.mouseClicked(event,twice)) return true;
        if(gallery) { if(event.button()==MOUSE_BUTTON_LEFT) galleryClick(x,y); return true; }
        if(searching && naming==NAME_PACK) { dropInfo="请按回车保存或 Esc 取消"; return true; }
        if(searching) finishText();
        if(timeline) {
            int l=axisLeft(),r=width-l,cy=height-44;
            if(event.button()==MOUSE_BUTTON_LEFT) {
                int row=y>=8 && y<27?0:poseEditing && y>=64 && y<83?6:poseEditing && y>=height-95 && y<height-76?12:-1;
                if(row>=0 && x>=l && x<r) editorButton(row+(int)((x-l)*6/(r-l)));
                else if(!poseEditing && x>=l && x<r && (y>=44 && y<63 || y>=66 && y<85)) {
                    int b=(y>=66?6:0)+(int)((x-l)*6/(r-l));
                    if(b==10) { GlbPreview.bounces=GlbPreview.bounces%3+1; editNotice="场景或屏幕模式生效"; }
                    else if(b==11) { GlbPreview.contact=!GlbPreview.contact; editNotice="场景或屏幕模式生效"; }
                    else editNotice=GlbPreview.direct(minecraft,timelineSide,b);
                }
                else if(poseEditing && !graph && y>=89 && y<108 && x>=l && x<r) {
                    int col=(int)((x-l)*6/(r-l)); editorButton(18+col);
                }
                else if(poseEditing && multi && x>=l && x<=r && y>=110 && y<110+visibleTracks()*15) trackClick(x,y);
                else if(graph && poseEditing && inside(x,y,l-3,graphTop()-3,r+4,graphBottom()+4)) graphPoint(x,y,true);
                else if(inside(x,y,l-5,cy-10,r+5,cy+11)) { scrubbing=true; scrub(x); }
                else for(int i=0;i<6;i++) if(inside(x,y,l+(r-l)*i/6,cy+12,l+(r-l)*(i+1)/6,cy+32)) { timelineButton(i); break; }
            }
            return true;
        }
        commit();
        drag=-1;
        if (event.button()==MOUSE_BUTTON_LEFT) {
            if (inside(x,y,right-24,top-28,right,top-5) || inside(x,y,rail,height-25,rail+44,height-6)) { onClose(); return true; }
            if (inside(x,y,right-65,footer()+4,right,footer()+23)) { peek=true; return true; }
            if (maxScroll()>0 && inside(x,y,right,top,right+9,bottom)) {
                scrollDrag=true;
                thumbOffset=y>=thumbY() && y<thumbY()+thumbHeight()?(int)y-thumbY():thumbHeight()/2;
                return mouseDragged(event,0,0);
            }
            for (int i=0;i<tabs.length;i++) if (inside(x,y,rail,navY+i*navStep,rail+44,navY+(i+1)*navStep)) { changeTab(i); return true; }
        }
        focus=lineAt(x,y);
        if (focus<0) return false;
        var key=lines.get(focus).row.key;
        if (event.button()==MOUSE_BUTTON_RIGHT && key!=null) assign(key,key.initial);
        else if (event.button()==MOUSE_BUTTON_LEFT) activate(focus,x,false);
        return true;
    }
    @Override public boolean mouseDragged(MouseButtonEvent event,double dx,double dy) {
        if(isDragging()) return super.mouseDragged(event,dx,dy);
        if(gallery) {
            if(grabbed!=null && Math.hypot(event.x()-grabX,event.y()-grabY)>4) carrying=true;
            return true;
        }
        if(timeline) { if(scrubbing) scrub(event.x()); else if(dragFrame>=0) graphPoint(event.x(),event.y(),false); return true; }
        if (scrollDrag && maxScroll()>0) {
            double t=(event.y()-top-thumbOffset)/(bottom-top-thumbHeight());
            scroll=(int)Math.round(Math.clamp(t,0,1)*maxScroll());
            return true;
        }
        if (drag<0) return false;
        dragTo(event.x());
        return true;
    }
    @Override public boolean mouseReleased(MouseButtonEvent event) {
        if(isDragging()) return super.mouseReleased(event);
        if (event.button()==MOUSE_BUTTON_LEFT) {
            int l=axisLeft();
            if(gallery && carrying && grabbed!=null && event.x()>=l && event.x()<width-l && event.y()>=46 && event.y()<65) {
                String target=folderAt((int)((event.x()-l)*6/(width-2*l)));
                if(target!=null) changeFolder(null,target,grabbed);
            }
            grabbed=null; carrying=false;
            drag=-1; dragFrame=-1; peek=false; scrollDrag=false; scrubbing=false;
        }
        return true;
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        if(searching) return true;
        if(gallery) { if(dy!=0) page(dy>0?-1:1); return true; }
        if(timeline) {
            var asset=GlbPreview.editor(timelineSide);
            if(multi && asset!=null && dy!=0) trackPage(asset,dy>0?-1:1);
            return true;
        }
        if (drag<0) {
            commit();
            focus=-1;
            scroll=Math.clamp(scroll-(int)Math.round(dy*ROW),0,maxScroll());
        }
        return true;
    }
    private void move(int step) {
        focus=focus<0?(step>0?0:lines.size()-1):Math.floorMod(focus+step,lines.size());
        int y=lines.get(focus).y;
        scroll=Math.clamp(scroll,y+ROW-(bottom-top),y);
    }
    @Override public boolean keyPressed(KeyEvent event) {
        int key=event.key();
        if(timeline) {
            if((event.modifiers()&MOD_CONTROL)!=0 && (key==KEY_Z || key==KEY_Y)) history(key==KEY_Y || (event.modifiers()&MOD_SHIFT)!=0);
            else if((event.modifiers()&MOD_CONTROL)!=0 && (key==KEY_C || key==KEY_V)) clipboard(key==KEY_V,(event.modifiers()&MOD_SHIFT)!=0);
            else if(key==KEY_ESCAPE) timelineButton(5);
            else if(key==KEY_SPACE) timelineButton(2);
            else if(key==KEY_LEFT || key==KEY_RIGHT) timelineButton(key==KEY_LEFT?1:3);
            else if(key==KEY_TAB) timelineButton(0);
            else if(Action.MENU.key.matches(event)) onClose();
            return true;
        }
        boolean enter=key==KEY_RETURN || key==KEY_NUMPADENTER;
        if(searching) {
            if(key==KEY_ESCAPE) cancelText();
            else if(enter) finishText();
            else inputKey(event);
            return true;
        }
        if(gallery) {
            if(grabbed!=null) { if(key==KEY_ESCAPE) { grabbed=null; carrying=false; } return true; }
            if(key==KEY_ESCAPE) gallery=false;
            else if(key==KEY_LEFT || key==KEY_RIGHT) page(key==KEY_LEFT?-1:1);
            else if(key==KEY_TAB) galleryAction(0);
            return true;
        }
        if (editing>=0) {
            if (key==KEY_ESCAPE) { editing=-1; endInput(); }
            else if (enter) commit();
            else inputKey(event);
            return true;
        }
        if (key==KEY_ESCAPE || Action.MENU.key.matches(event) || (particles && Action.PERFORMANCE.key.matches(event))) { onClose(); return true; }
        if (key==KEY_TAB) { changeTab(tab+((event.modifiers()&MOD_SHIFT)!=0?-1:1)); return true; }
        if (key==KEY_UP || key==KEY_DOWN) { move(key==KEY_UP?-1:1); return true; }
        if (focus>=0) {
            Row row=lines.get(focus).row;
            if (enter || key==KEY_SPACE) { activate(focus,0,true); return true; }
            if (row.key!=null && !disabled(row.key) && (key==KEY_LEFT || key==KEY_RIGHT)) {
                int step=key==KEY_LEFT?-1:1;
                assign(row.key,settings.get(row.key)+step);
                return true;
            }
        }
        return super.keyPressed(event);
    }
}
