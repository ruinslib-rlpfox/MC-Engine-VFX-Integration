package dev.rlpfox.prismweave;

import java.util.*;
import static dev.rlpfox.prismweave.FxLayout.*;
import static dev.rlpfox.prismweave.FxTimeline.*;

/** 时间轴的显示与命中共用一个帧到像素映射。拖动过程中只画候选，松手才提交历史。 */
final class FxStrip {
    final int left,right,top,rows,first,span,base,length;
    static final int ROW=18;
    FxStrip(int w,int h,int length,int playhead,int zoom,int selected,int count){this(w,h,length,playhead,zoom,selected,count,false);}
    FxStrip(int w,int h,int length,int playhead,int zoom,int selected,int count,boolean curve){
        this.length=length;left=w>=620?136:84;right=w-8;
        rows=Math.min(count,Math.clamp((h-180)/ROW,2,8));top=curve?Math.max(103,h-65-Math.min(192,h/3)):h-65-rows*ROW;
        first=Math.clamp(selected-rows/2,0,count-rows);
        span=Math.min(length,Math.max(12,Math.ceilDiv(length,zoom)));
        base=Math.clamp(playhead-span/2,0,length-span);
    }
    int px(int f){return left+Math.round((f-base)*(float)(right-left)/span);}
    int frame(double x,int snap){return Math.clamp((int)Math.round((base+(x-left)*span/(right-left))/snap)*snap,0,length-1);}
    int row(double y){return first+(int)((y-top-18)/ROW);}
    static String time(int f){return String.format(Locale.ROOT,"%.2f",f/(double)HZ);}
    static String value(float v){return new java.math.BigDecimal(Float.toString(v)).setScale(3,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();}
    private static void tools(FxLayout ui,int y,String[] ids,String[] labels,Set<String> on){
        int col=Math.min(88,(ui.width-8)/ids.length);
        for(int i=0;i<ids.length;i++)ui.button(5+i*col,y,col-2,labels[i],ids[i],on.contains(ids[i]));
    }
    void draw(FxLayout ui,FxSession s,int frame,Channel channel,int zoom,int snap,int speed,boolean running,String status,String notice,int tint,FxTimeline.Peak peak,Track drag,FxCurve curve){
        var p=s.project();var t=s.track();int w=ui.width,h=ui.height;
        ui.header(s);var on=new HashSet<String>();if(t.solo())on.add("solo");if(t.mute())on.add("mute");if(t.material()!=null)on.add("material");
        tools(ui,31,new String[]{"board","timeline","add","duplicate","delete","mute","solo","clip","material"},new String[]{"节点","参数","加轨","复制","删除","静音","独奏","片段","材质"},on);
        tools(ui,53,new String[]{"pause","play","stop","loop","speed","zoom","snap","curve"},new String[]{running?"暂停":"播放","重播","停止",p.loop()?"循环":"单次",speed+"%",zoom+"x",snap==1?"逐帧":snap+"帧",curve==null?"曲线":"多轨"},p.loop()?Set.of("pause","loop"):Set.of("pause"));
        ui.rect(5,75,Math.min(w-63,216),19,BAR);ui.label(10,78,Math.min(w-73,206),status,MINT);
        ui.button(w-51,75,45,"看景","view",false);
        if(w>=520){ui.rect(w-288,75,233,19,BAR);ui.label(w-283,78,225,"峰值 "+peak.tracks()+" 轨   /   "+peak.slots()+" 槽   /   "+peak.sprites()+" 颗",AMBER);}
        ui.rect(0,top-3,w,h-top+3,BAR);ui.rect(0,top-3,w,1,LINE);
        ui.boxes.add(new Box(5,top,left-8,16,SOFT,MINT,frame+" / "+length,"goto",true));
        ui.boxes.add(new Box(left,top,right-left,16,0xff132539,TEXT,"","seek",false));
        int div=Math.clamp((right-left)/58,2,12);
        for(int i=0;i<div;i++){
            int f=base+span*i/div,x=px(f);ui.rect(x,top,1,curve==null?16+rows*ROW:16,LINE);ui.label(x+3,top+2,(right-left)/div-4,time(f)+"s",DIM);
        }
        if(curve!=null)curve.draw(ui,drag==null?t:drag,frame);
        else for(int j=0;j<rows;j++){
            int i=first+j,y=top+18+j*ROW;boolean sel=s.index()==i;
            var tr=sel&&drag!=null?drag:p.tracks().get(i);boolean enabled=p.enabled(tr);
            String prefix=tr.mute()?"静 ":tr.solo()?"独 ":(i+1)+" ";
            ui.boxes.add(new Box(5,y,left-8,16,sel?MINT:SOFT,sel?DARK:enabled?TEXT:DIM,prefix+tr.name(),"track:"+i,true));
            ui.boxes.add(new Box(left,y,right-left,16,0x88203148,0,"","lane:"+i,false));
            int x=Math.max(left,px(tr.start())),end=Math.min(right,Math.max(px(tr.start())+1,px(tr.end())));
            if(x>=end)continue;
            int fill=enabled?(sel?0xff24676c:0xff304f70):0xff394150;
            ui.rect(x,y,end-x,16,fill);ui.rect(x,y,1,16,enabled?MINT:DIM);ui.rect(end-1,y,1,16,AMBER);
            if(end-x>52)ui.label(x+5,y+1,end-x-10,(tr.material()==null?tr.doc().source().engine():tr.material().name())+"  ·  "+time(tr.duration())+"s",enabled?TEXT:DIM);
            for(var k:tr.keys()){
                int pos=px(tr.start()+k.frame());if(pos<left||pos>=right)continue;
                boolean active=sel&&channel==k.channel();ui.rect(pos-1,y+(active?4:12),3,active?9:3,active?AMBER:DIM);
            }
        }
        int pos=px(frame);ui.rect(pos,top,1,curve==null?rows*ROW+16:16,AMBER);ui.rect(pos-2,top,5,3,AMBER);
        int local=frame-t.start();var key=t.at(channel,local);
        int col=Math.min(96,(w-8)/6),y=h-44;
        ui.button(5,y,col-2,channel.title,"channel",true);
        ui.button(5+col,y,col-2,value(t.sample(channel,local)),"keyValue",key!=null);
        ui.button(5+2*col,y,col-2,key==null?"打关键帧":"删关键帧","key",key!=null);
        ui.button(5+3*col,y,col-2,key==null?"插值":key.ease().title,"ease",false);
        ui.button(5+4*col,y,col-2,"上一帧","prev",false);ui.button(5+5*col,y,col-2,"下一帧","next",false);
        if(w>=700)ui.label(5+6*col,y+3,w-10-6*col,"选中 "+(s.index()+1)+" / "+p.tracks().size()+" 轨",DIM);
        ui.label(7,h-18,w-14,notice,tint);
    }
}
