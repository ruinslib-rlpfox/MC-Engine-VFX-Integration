package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.math.BigDecimal;
import java.util.*;
import static dev.rlpfox.prismweave.FxSession.get;

/** 纯布局层：绘制、鼠标命中和离屏检查使用相同的矩形。所有尺寸均为缩放后的界面像素。 */
final class FxLayout {
    static final int PANEL=0xeb101927, BAR=0xf1101824, LINE=0xff314458, SOFT=0xff213247, DARK=0xff101a28,
        TEXT=0xffeff7ff, DIM=0xffacc2d6, MINT=0xff67e8d3, AMBER=0xffffbe77, WARN=0xffff9896;
    record Field(String path,String label,String step) {}
    static Field f(String key,String label,String step){return new Field(key,label,step);}
    static final String[] GROUPS={"生成","出生","受力","碰撞","初色","末色","外观","火花"};
    static final String[] HINTS={"连续生成  /  颗每秒","大小与速度  /  格、秒","加速度  /  格每秒²","仅撞完整方块","线性亮度  /  可大于 1","线性亮度  /  可大于 1","尺寸倍率与旋转","死亡时产生二次火花"};
    static Field[] rgba(String path){return new Field[]{f(path+"/0","红 R","0.05"),f(path+"/1","绿 G","0.05"),f(path+"/2","蓝 B","0.05"),f(path+"/3","透明度","0.05")};}
    static final Field[][] FIELDS={
        {f("rate","每秒颗数","0.5"),f("seed","随机种子","1"),f("radius","圆盘半径","0.02")},
        {f("lifetime","寿命 秒","0.05"),f("size","大小 格","0.01"),f("spread","向外速度","0.1"),f("velocity/0","向东速度","0.1"),f("velocity/1","向上速度","0.1"),f("velocity/2","向南速度","0.1")},
        {f("acceleration/0","向东","0.1"),f("acceleration/1","向上","0.1"),f("acceleration/2","向南","0.1"),f("drag","阻力","0.02")},
        {f("collision/radius","半径 格","0.005"),f("collision/bounce","反弹","0.05"),f("collision/friction","摩擦","0.05")},
        rgba("startColor"),rgba("endColor"),
        {f("endScale","末态倍率","0.05"),f("spin","度每秒","5")},
        {f("deathBurst/count","每簇颗数","1"),f("deathBurst/lifetime","寿命 秒","0.05"),f("deathBurst/size","大小 格","0.01"),f("deathBurst/speed","速度","0.05"),f("deathBurst/spread","散布","0.05"),f("deathBurst/gravity","重力","0.1"),rgba("deathBurst/color")[0],rgba("deathBurst/color")[1],rgba("deathBurst/color")[2],rgba("deathBurst/color")[3]}
    };
    static String option(int group){return group==3?"collision":group==7?"deathBurst":null;}
    static String number(JsonElement e){return e==null?"无":e.getAsBigDecimal().stripTrailingZeros().toPlainString();}
    record Box(int x,int y,int w,int h,int fill,int ink,String label,String action,boolean centered){
        boolean contains(double px,double py){return px>=x&&px<x+w&&py>=y&&py<y+h;}
    }
    final ArrayList<Box> boxes=new ArrayList<>();
    final int width,height,side,x,bottom,firstY,rows;
    final boolean wide;
    FxLayout(int width,int height){
        this.width=width;this.height=height;wide=width>=620&&height>=322;
        side=wide?Math.min(240,width/3):Math.min(202,Math.max(156,width*2/5));x=width-side-6;
        bottom=height-53;firstY=wide?66:95;rows=Math.max(1,(bottom-firstY-25)/22);
    }
    void rect(int x,int y,int w,int h,int color){boxes.add(new Box(x,y,w,h,color,0,"","",false));}
    void label(int x,int y,int w,String s,int ink){boxes.add(new Box(x,y,w,12,0,ink,s,"",false));}
    void button(int x,int y,int w,String label,String action,boolean active){
        boxes.add(new Box(x,y,w,19,active?MINT:SOFT,active?DARK:TEXT,label,action,true));
    }
    String hit(double x,double y){for(int i=boxes.size()-1;i>=0;i--){var b=boxes.get(i);if(!b.action.isEmpty()&&b.contains(x,y))return b.action;}return "";}
    int count(int group,FxWorkbench.Document doc){String opt=option(group);return opt!=null&&!doc.values().has(opt)?0:FIELDS[group].length;}
    int maxScroll(int group,FxWorkbench.Document doc){return Math.max(0,count(group,doc)-rows);}
    void main(FxSession session,int group,int scroll,String status,String notice,int tint,boolean hidden,boolean compare,ParticleSimulation.Cost cost){
        var doc=session.doc();var values=doc.values();
        if(hidden){button(width-72,6,66,"返回编辑","view",true);return;}
        header(session);
        if(wide){
            rect(6,34,132,bottom-34,PANEL); label(15,43,112,"01   /   模块栈",MINT);
            label(15,60,112,doc.source().engine()+"  ·  连续光片",DIM);
            for(int i=0;i<8;i++){
                int y=81+i*23;boolean active=i==group;
                var opt=option(i);String tag=opt!=null&&!values.has(opt)?"  关":"";
                boxes.add(new Box(12,y,120,20,active?0xff1c4148:0x681d2d41,active?MINT:TEXT,"  0"+(i+1)+"    "+GROUPS[i]+tag,"group:"+i,false));
                if(active)rect(12,y,2,20,MINT);
            }
        }
        rect(x,34,side,bottom-34,PANEL);
        if(wide){label(x+9,42,side-16,"02   /   "+GROUPS[group]+"    "+HINTS[group],MINT);rect(x+8,59,side-16,1,LINE);}
        else {
            for(int i=0;i<8;i++)button(x+4+(side-6)/4*(i%4),37+i/4*21,(side-6)/4-2,GROUPS[i],"group:"+i,i==group);
            label(x+7,80,side-12,HINTS[group],DIM);
        }
        for(int i=scroll;i<Math.min(count(group,doc),scroll+rows);i++){
            Field f=FIELDS[group][i];int y=firstY+(i-scroll)*22;
            var v=get(values,f.path);boolean changed=!Objects.equals(v,get(doc.source().base(),f.path));
            int keyW=Math.max(52,side/3);label(x+7,y+3,keyW-4,f.label,changed?AMBER:TEXT);
            button(x+keyW+4,y,18,"-","minus:"+i,false);
            boxes.add(new Box(x+keyW+24,y,side-keyW-50,19,DARK,changed?AMBER:MINT,number(v),"edit:"+i,true));
            button(x+side-24,y,18,"+","plus:"+i,false);
        }
        if(count(group,doc)==0)label(x+8,firstY+2,side-14,"已关闭 · 可重新启用",DIM);
        int foot=bottom-23;
        if(option(group)!=null)button(x+6,foot,66,count(group,doc)==0?"启用模块":"关闭模块","toggle",count(group,doc)==0);
        else if(group==4||group==5) {
            JsonArray a=values.getAsJsonArray(group==4?"startColor":"endColor");int rgb=0xff000000;
            for(int i=0;i<3;i++){float v=a.get(i).getAsFloat();rgb|=Math.round(255f*(float)Math.sqrt(v/(1+v)))<<(16-8*i);}
            rect(x+7,foot+2,48,14,rgb);
        }else label(x+7,foot+3,side-78,"点数值输入",DIM);
        if(maxScroll(group,doc)>0){
            label(x+side-82,foot+3,36,(scroll+1)+"/"+count(group,doc),DIM);
            button(x+side-47,foot,19,"上","up",false);button(x+side-26,foot,19,"下","down",false);
        }
        int left=wide?144:6, gap=x-left-5;
        rect(left,34,gap,19,BAR);label(left+5,37,gap-9,status,MINT);
        int center=(left+x-5)/2;
        if(width>=620){
            rect(center-63,bottom-23,126,18,BAR);label(center-57,bottom-20,116,"实景预览  /  视角固定",DIM);
        }
        rect(0,height-49,width,49,BAR);rect(0,height-49,width,1,LINE);
        int w=Math.min(62,(width-10)/5);
        button(5,height-43,w-3,"重播","play",true);button(5+w,height-43,w-3,"停止","stop",false);
        button(5+2*w,height-43,w-3,compare?"看草稿":"看原版","compare",compare);
        button(5+3*w,height-43,w-3,"看景","view",false);button(5+4*w,height-43,w-3,"时间轴","timeline",true);
        String budget="主槽 "+cost.slots()+"  /  候选 "+cost.sprites();
        if(width>=480)label(5+5*w,height-40,width-10-5*w,budget,AMBER);
        else {rect(left,bottom-19,gap,19,BAR);label(left+4,bottom-16,gap-8,budget,AMBER);}
        label(8,height-17,width-16,notice,tint);
    }
    void header(FxSession session){
        rect(0,0,width,28,BAR);rect(0,27,width,1,LINE);
        label(9,8,width-229,(width>=480?"棱光   /   ":"")+(session.index()+1)+" · "+session.track().name()+(session.dirty()?" *":""),MINT);
        String[] actions={"files","undo","redo","save","close"};String[] names={"工程","撤销","重做","保存","退出"};
        for(int i=0;i<5;i++)button(width-220+i*43,4,40,names[i],actions[i],i==3&&session.dirty());
    }
    Box inputBox;
    void inputModal(String title,String hint,String footer,String... buttons){
        modal(true,title,List.of(hint,"",footer),buttons);
    }
    void modal(String title,List<String> lines,String... buttons){modal(false,title,lines,buttons);}
    private void modal(boolean editing,String title,List<String> lines,String... buttons){
        boxes.clear();rect(0,0,width,height,0x77050913);
        int w=Math.min(400,width-16),x=(width-w)/2,h=Math.min(height-12,56+lines.size()*15+((buttons.length+2)/3)*23),y=(height-h)/2;
        rect(x,y,w,h,BAR);rect(x,y,w,2,MINT);label(x+12,y+10,w-24,title,MINT);
        inputBox=editing?new Box(x+12,y+44,w-24,16,0,0,"","",false):null;
        int bottom=y+h-8-((buttons.length+2)/3)*23;
        for(int i=0;i<lines.size()&&y+42+i*15<=bottom;i++)label(x+12,y+31+i*15,w-24,lines.get(i),lines.get(i).startsWith("!")?WARN:TEXT);
        for(int i=0;i<buttons.length;i++){
            String[] parts=buttons[i].split(":",2);int col=(w-16)/Math.min(3,buttons.length);
            button(x+9+i%3*col,bottom+i/3*23,col-3,parts[1],parts[0],i==0);
        }
    }
}
