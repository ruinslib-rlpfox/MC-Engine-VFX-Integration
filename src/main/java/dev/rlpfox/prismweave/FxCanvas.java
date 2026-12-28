package dev.rlpfox.prismweave;

import java.util.*;
import static dev.rlpfox.prismweave.FxLayout.*;
import static dev.rlpfox.prismweave.FxPatch.*;
import static dev.rlpfox.prismweave.FxPatch.Node.*;

/** 画布只产生候选改动。世界坐标、布局矩形、端口命中及离屏导出共用一套变换。 */
final class FxCanvas {
    static final int TOP=54,FOOT=41;
    static final int PURPLE=0xffc39aff,BLUE=0xff78c7ff,PINK=0xffff92c6;
    static final Node[] INPUTS={SPAWN,SPEED,NOISE,COLOR,MATERIAL};
    static final String[] TRIGGERS={"出生","碰撞","死亡"};
    record Card(int id,Node node){}
    record Port(Card card,boolean input,int pin){}
    record Change(int id,FxPatch patch,boolean layout){}
    private final Map<Card,Point> cards=new LinkedHashMap<>();
    private final Map<Port,Point> ports=new LinkedHashMap<>();
    private final Map<String,Port> handles=new LinkedHashMap<>();
    private static final Node[] NODES=Node.values();
    private record Scene(FxTimeline project,int selected,boolean events,int width,int bottom,int scale,int panX,int panY){}
    private Scene scene;
    private List<Box> backdrop=List.of();
    private int cardOffset;
    private record Proposal(Change change,String hint){}
    private final Map<Port,Proposal> proposals=new HashMap<>();
    private boolean focus;
    private int visibleTrack=-1;
    private int panX,panY,startX,startY,dx,dy,scale=100,bottom,width;
    private boolean pan;
    private Card moving;
    private Port cable;
    boolean events;
    private FxLayout ui;
    private FxSession session;
    boolean busy(){return pan||cable!=null||moving!=null;}
    void cancel(){pan=false;cable=null;moving=null;dx=dy=0;proposals.clear();}
    void home(int w,int h){
        cancel();visibleTrack=-1;focus=false;
        int extent=events?246:268;scale=Math.clamp(Math.min((w-8)*100/570,(h-TOP-FOOT)*100/extent),54,125);
        panX=Math.max(0,(w-s(570))/2);panY=Math.max(0,(h-TOP-FOOT-s(extent))/2);
    }
    void focus(){focus=true;}
    private void reveal(){
        int id=session.index(),h=bottom-TOP;
        if(!focus&&id==visibleTrack)return;
        if(events){
            var p=pos(new Card(id,EVENT));int x=panX+s(p.x()),y=panY+s(p.y());
            if(focus||x<6||x+s(142)>width-6)panX=(width-s(142))/2-s(p.x());
            if(focus||y<3||y+s(110)>h-3)panY=(h-s(110))/2-s(p.y());
        }else if(focus){
            int l=4096,r=-4096,t=4096,b=-4096;
            for(var node:NODES)if(node!=EVENT){
                var p=pos(new Card(id,node));l=Math.min(l,p.x());t=Math.min(t,p.y());
                r=Math.max(r,p.x()+(node==OUT?110:105));b=Math.max(b,p.y()+(node==OUT?250:42));
            }
            scale=Math.clamp(Math.min((width-16)*100/(r-l),(h-4)*100/(b-t)),54,125);
            panX=(width-s(l)-s(r))/2;panY=(h-s(t)-s(b))/2;
        }
        visibleTrack=id;focus=false;
    }
    void zoom(double x,double y,double step){
        if(busy()||y<TOP||y>=bottom)return;
        int z=Math.clamp(scale+(step>0?10:-10),54,160);
        panX=(int)Math.round(x-(x-panX)*z/scale);panY=(int)Math.round(y-TOP-(y-TOP-panY)*z/scale);scale=z;
    }
    private int s(int n){return Math.round(n*scale*.01f);}
    private int world(int n){return Math.round(n*100f/scale);}
    private int x(Card c){return s(cards.get(c).x())+panX+(c.equals(moving)?dx:0);}
    private int y(Card c){return s(cards.get(c).y())+panY+TOP+(c.equals(moving)?dy:0);}
    private static int color(Node n){return switch(n){case SPAWN->MINT;case SPEED->BLUE;case NOISE->AMBER;case COLOR->PINK;case OUT->TEXT;case EVENT->AMBER;default->PURPLE;};}
    private static int triggerColor(int pin){return pin==0?MINT:pin==1?AMBER:PINK;}
    private int ink(Port p){return events?(p.input?TEXT:triggerColor(p.pin)):color(NODES[p.pin]);}
    private Point pos(Card c){
        var stored=session.project().tracks().get(c.id).patch().positions().get(c.node);if(stored!=null)return stored;
        return switch(c.node){
            case SPAWN,SPEED,NOISE,COLOR->new Point(12,4+c.node.ordinal()*45);
            case MATERIAL->new Point(12,199);
            case FLOW,RIM,DISSOLVE,GLASS->{int i=c.node.ordinal()-FLOW.ordinal();yield new Point(161+i%2*139,172+i/2*49);}
            case OUT->new Point(444,4);
            case EVENT->new Point(12+c.id%3*194,16+c.id/3*129);
        };
    }
    private void pin(Card c,boolean input,int pin,int u,int v){
        var port=new Port(c,input,pin);var p=new Point(Math.clamp(x(c)+s(u),-4096,4096),Math.clamp(y(c)+s(v),-4096,4096));
        ports.put(port,p);handles.put("jack:"+c.id+":"+c.node+":"+(input?"i":"o")+pin,port);
    }
    private void add(Card c){
        cards.put(c,pos(c));var n=c.node;
        if(events){pin(c,true,0,0,46);for(int k=0;k<3;k++)pin(c,false,k,142,37+k*20);}
        else if(n==OUT){for(int i=0;i<INPUTS.length;i++)pin(c,true,i,0,38+39*i);}
        else{if(n.filter())pin(c,true,n.ordinal(),0,21);pin(c,false,n.ordinal(),105,21);}
    }
    private Port upstream(Port p){
        var g=session.project().tracks().get(p.card.id).patch();
        if(events)return g.source()<0?null:new Port(new Card(g.source(),EVENT),false,g.event().ordinal());
        var from=g.wires().get(NODES[p.pin]);return from==null?null:new Port(new Card(p.card.id,from),false,from.ordinal());
    }
    private void area(int x,int y,int w,int h,int fill,int ink,String label,String action){
        int left=Math.max(0,x),top=Math.max(TOP,y),right=Math.min(width,x+w),low=Math.min(bottom,y+h);
        if(left>=right||top>=low)return;
        if(top!=y||low!=y+h||left!=x||low-top<9||right-left<10)label="";
        ui.boxes.add(new Box(left,top,right-left,low-top,fill,ink,label,action,true));
    }
    private void rect(int x,int y,int w,int h,int fill){area(x,y,w,h,fill,0,"","");}
    private void link(Port from,Port to,int ink){
        var a=ports.get(from);var b=ports.get(to);
        if(events&&a!=null&&b!=null&&(b.x()-a.x()>s(180)||b.x()<=a.x())){
            int top=y(from.card),other=y(to.card);
            if(Math.abs(top-other)<s(22)){
                // 同排跨卡片和反向事件走行间空隙，避免看起来像接到了中间轨。
                int above=Math.min(top,other)-s(8),below=Math.max(top,other)+s(119);
                int lane=(from.pin==2||above<TOP)&&below+2<=bottom?below:above;
                int u=a.x()+s(20),v=b.x()-s(20);
                if(lane>=TOP&&lane+2<=bottom&&u+2<=width&&v>=0){
                    rect(a.x(),a.y(),u-a.x()+2,2,ink);
                    rect(u,Math.min(a.y(),lane),2,Math.abs(a.y()-lane)+2,ink);
                    rect(Math.min(u,v),lane,Math.abs(u-v)+2,2,ink);
                    rect(v,Math.min(b.y(),lane),2,Math.abs(b.y()-lane)+2,ink);
                    rect(v,b.y(),b.x()-v+2,2,ink);return;
                }
            }
        }
        cable(a,b,ink);
    }
    private void cable(Point a,Point b,int ink){
        if(a==null||b==null)return;
        int x=a.x(),y=a.y(),bend=Math.clamp(Math.abs(b.x()-a.x())/2,24,120);
        if(Math.max(x,b.x())+bend<0||Math.min(x,b.x())-bend>=width||Math.max(y,b.y())+2<=TOP||Math.min(y,b.y())>=bottom)return;
        // 同一行相邻或回折的线段合为一个矩形，不重复向界面提交几十个小方块。
        int left=x,right=x;
        int steps=Math.clamp((Math.abs(a.x()-b.x())+Math.abs(a.y()-b.y()))/3,16,150);
        for(int i=1;i<=steps;i++){
            double t=(double)i/steps,k=t*t*(3-2*t);
            int nx=(int)Math.round(a.x()+(b.x()-a.x())*k+3*t*(1-t)*(1-2*t)*bend);
            int ny=(int)Math.round(a.y()+(b.y()-a.y())*k);
            left=Math.min(left,nx);right=Math.max(right,nx);
            if(y!=ny||i==steps){
                rect(left,y,right-left+2,2,ink);
                if(y!=ny)rect(nx,Math.min(y,ny),2,Math.abs(y-ny)+2,ink);
                left=right=nx;y=ny;
            }
        }
    }
    private String summary(Node n,FxTimeline.Track t){
        var v=t.doc().values();var g=t.patch();
        return switch(n){
            case SPAWN->g.source()>=0?"事件驱动":number(v.get("rate"))+" / 秒";
            case SPEED->"向上 "+number(v.getAsJsonArray("velocity").get(1));
            case COLOR->"初色 / 末色";
            case MATERIAL->t.material()==null?"默认星雨":t.material().name();
            default->FxStrip.value(g.amount(n));
        };
    }
    private void card(Card c){
        int x=x(c),y=y(c);Node n=c.node;var t=session.project().tracks().get(c.id);var g=t.patch();
        int w=s(events?142:n==OUT?110:105),h=s(events?110:n==OUT?250:42);
        boolean selected=events&&c.id==session.index();int accent=selected||c.equals(moving)?MINT:color(n);
        rect(x+3,y+4,w,h,0x85030912);rect(x-1,y-1,w+2,h+2,selected?MINT:LINE);
        String drag="card:"+c.id+":"+n;
        area(x,y,w,h,0xff152435,TEXT,"",drag);rect(x,y,2,h,accent);
        String name=events?(c.id+1)+"  /  "+t.name():n==OUT?"输出 · "+(c.id+1):n.title;
        area(x+2,y,w-2,s(20),selected?0xff174a50:0xff24384d,accent,name,drag);
        if(events){
            area(x+s(8),y+s(36),s(65),s(20),DARK,TEXT,g.source()<0?(g.has(SPAWN)?"连续":"已关闭"):"来自 "+(g.source()+1),"focus:"+c.id);
            for(int k=0;k<3;k++)area(x+s(83),y+s(28+k*20),s(49),s(18),0,triggerColor(k),TRIGGERS[k],drag);
            area(x+s(8),y+s(65),s(70),s(19),SOFT,AMBER,(scale<75?"x":"继承 ")+FxStrip.value(g.amount(EVENT)),"inherit:"+c.id);
            area(x+s(8),y+s(88),s(126),s(18),DARK,DIM,t.start()+" — "+(t.end()-1)+" 帧","focus:"+c.id);
        }else if(n==OUT){
            for(int i=0;i<INPUTS.length;i++){
                var k=INPUTS[i];String tag=i==0&&g.source()>=0?"事件":k==MATERIAL?!g.bound()?"默认":"接通":g.has(k)?"接通":"断开";
                area(x+s(9),y+s(29+39*i),w-s(15),s(19),DARK,color(k),scale<75?k.title+" "+(tag.equals("接通")?"开":tag.equals("断开")?"关":tag):k.title+"  /  "+tag,drag);
            }
            area(x+s(6),y+s(222),w-s(12),s(19),SOFT,MINT,"事件连线","events");
        }else{
            String action=switch(n){case SPAWN->"params:0";case SPEED->"params:1";case COLOR->"params:4";case MATERIAL->"material";default->"amount:"+n.ordinal();};
            area(x+s(7),y+s(22),w-s(14),s(18),DARK,TEXT,summary(n,t),action);
        }
    }
    private void buildScene(){
        var s=session;cards.clear();ports.clear();handles.clear();
        int start=ui.boxes.size();
        area(0,TOP,width,bottom-TOP,0xe3091320,TEXT,"","pan");int grid=s(24);
        for(int x=Math.floorMod(panX,grid);x<width;x+=grid)rect(x,TOP,1,bottom-TOP,0x602c4255);
        for(int y=TOP+Math.floorMod(panY,grid);y<bottom;y+=grid)rect(0,y,width,1,0x602c4255);
        if(events){for(int i=0;i<s.project().tracks().size();i++)add(new Card(i,EVENT));}
        else for(Node n:Node.values())if(n!=EVENT)add(new Card(s.index(),n));
        for(var p:ports.keySet())if(p.input){var from=upstream(p);if(from!=null)link(from,p,ink(from));}
        cardOffset=ui.boxes.size()-start;
        for(var c:cards.keySet())if(!c.equals(moving))card(c);if(moving!=null)card(moving);
        handles.forEach((action,p)->{
            var q=ports.get(p);int x=q.x(),y=q.y();var source=p.input?upstream(p):p;
            rect(x-5,y-5,11,11,DARK);rect(x-3,y-3,7,7,source==null?ink(p):ink(source));if(source==null)rect(x-2,y-2,5,5,DARK);
            int reach=events&&!p.input?Math.min(6,(s(20)-1)/2):6;
            area(x-6,y-reach,13,2*reach+1,0,TEXT,"",action);
        });
        if(moving==null&&!pan)backdrop=List.copyOf(ui.boxes.subList(start,ui.boxes.size()));
    }
    private Proposal propose(Port other){
        if(other.input==cable.input)return new Proposal(null,"需要从输出连向输入");
        var in=cable.input?cable:other;var out=cable.input?other:cable;
        try{
            var change=connect(in,out);
            String description;
            if(events){
                var p=session.project();var t=p.tracks().get(change.id());int n=p.tracks().size();
                FxNetwork.routes(p.replace(change.id(),t.patch(change.patch())).tracks(),new int[n],new int[n]);
                description="第 "+(out.card.id+1)+" 轨 · "+TRIGGERS[out.pin]+" → 第 "+(in.card.id+1)+" 轨";
            }else description=out.card.node.title+" → "+(in.card.node==OUT?"输出 · "+NODES[in.pin].title:in.card.node.title);
            var old=upstream(in);
            String action=out.equals(old)?"已连接":old!=null?"松开替换":events?"松开改为事件驱动":"松开连接";
            return new Proposal(change,description+"  /  "+action);
        }catch(IllegalArgumentException ex){return new Proposal(null,ex.getMessage());}
    }
    // 预览和释放共享命中规则。直接指向错误插口时明确告知，不偷偷改接附近的线。
    private Port target(String action,int x,int y){
        if(y<TOP||y>=bottom||x<0||x>=width)return null;
        var direct=handles.get(action);if(direct!=null)return direct;
        Port result=null;int best=12*12+1;
        for(var e:ports.entrySet()){
            var p=e.getKey();var q=e.getValue();
            if(p.input==cable.input||q.x()<0||q.x()>=width||q.y()<TOP||q.y()>=bottom)continue;
            int dx=x-q.x(),dy=y-q.y(),d=dx*dx+dy*dy;
            if(d<best&&proposals.computeIfAbsent(p,this::propose).change!=null){best=d;result=p;}
        }
        return result;
    }
    private void ring(Point p,int ink){
        int x=p.x()-5,y=p.y()-5;
        rect(x,y,11,1,ink);rect(x,y+10,11,1,ink);rect(x,y,1,11,ink);rect(x+10,y,1,11,ink);
    }
    void draw(FxLayout layout,FxSession s,int mx,int my,boolean running,String status,String notice,int tint){
        ui=layout;session=s;width=ui.width;bottom=ui.height-FOOT;reveal();
        ui.header(s);ui.rect(0,28,width,26,BAR);
        String[] ids={"board","events","prevTrack","nextTrack","add","arrange","pause","view","backStrip"};
        String[] titles={"节点","事件","上轨","下轨","加轨","整理",running?"暂停":"播放","看景","时间轴"};
        int col=Math.min(80,(width-6)/ids.length);
        for(int i=0;i<ids.length;i++)ui.button(4+col*i,31,col-2,titles[i],ids[i],i==(events?1:0));
        int start=ui.boxes.size();
        var key=new Scene(s.project(),s.index(),events,width,bottom,scale,panX,panY);
        if(moving!=null||pan){scene=null;buildScene();}
        else if(!key.equals(scene)){scene=key;proposals.clear();buildScene();}
        else ui.boxes.addAll(backdrop);
        if(cable!=null){
            var other=target(ui.hit(mx,my),mx,my);
            if(cable.equals(other))other=null;
            var q=other==null?null:proposals.computeIfAbsent(other,this::propose);
            var mouse=other==null?new Point(Math.clamp(mx,-4096,4096),Math.clamp(my,-4096,4096)):ports.get(other);
            tint=q==null?AMBER:q.change==null?WARN:MINT;
            notice=q==null?"拖到亮框端口  /  松开空处或按 Esc 取消":q.hint;
            int before=ui.boxes.size();
            if(q!=null&&q.change!=null)link(cable.input?other:cable,cable.input?cable:other,tint);
            else cable(cable.input?mouse:ports.get(cable),cable.input?ports.get(cable):mouse,q==null?ink(cable):tint);
            // 临时连线置于卡片下方，跨轨时不挡住文字和输入框。
            Collections.rotate(ui.boxes.subList(start+cardOffset,ui.boxes.size()),ui.boxes.size()-before);
            for(var p:ports.keySet()){
                if(p.equals(other)){
                    var point=ports.get(p);ring(point,TEXT);
                    rect(point.x()-3,point.y()-3,7,7,tint);
                    rect(point.x()-1,point.y()-1,3,3,DARK);
                }
                else if(p.equals(cable))ring(ports.get(p),TEXT);
                else if(p.input!=cable.input&&proposals.computeIfAbsent(p,this::propose).change!=null)ring(ports.get(p),MINT);
            }
        }
        ui.rect(0,bottom,width,FOOT,BAR);ui.rect(0,bottom,width,1,LINE);
        ui.label(7,bottom+5,width-130,scale+"%   /   "+status+(width>=550?"   /   拖端口连线 · 右键输入断线 · 滚轮缩放":""),DIM);
        ui.button(width-119,bottom+3,42,events?"定位":"居中","focusView",false);
        ui.button(width-74,bottom+3,68,"联动示例","linked",false);
        ui.label(7,bottom+24,width-12,notice,tint);
    }
    Change press(String action,int x,int y,boolean right){
        if(busy())return null;
        startX=x;startY=y;
        var port=handles.get(action);
        if(right){if(port!=null&&port.input)return connect(port,null);return null;}
        if(port!=null)cable=port;
        else if(action.startsWith("card:")){var p=action.split(":");moving=new Card(Integer.parseInt(p[1]),Node.valueOf(p[2]));}
        else if(action.equals("pan"))pan=true;
        return null;
    }
    void drag(int x,int y){
        dx=x-startX;dy=y-startY;
        if(pan){panX=Math.clamp(panX+dx,-8000,8000);panY=Math.clamp(panY+dy,-8000,8000);startX=x;startY=y;}
    }
    Change release(String action,int x,int y){
        try{
            if(moving!=null){drag(x,y);var c=moving;var g=session.project().tracks().get(c.id).patch();var p=cards.get(c);
                if(Math.abs(dx)+Math.abs(dy)>2)g=g.move(c.node,new Point(p.x()+world(dx),p.y()+world(dy)));
                return new Change(c.id,g,true);
            }
            if(cable==null)return null;
            var other=target(action,x,y);
            if(other==null||other.equals(cable))return null;
            var q=proposals.computeIfAbsent(other,this::propose);
            if(q.change==null)throw new IllegalArgumentException(q.hint);
            return q.change;
        }finally{cancel();}
    }
    private Change connect(Port in,Port out){
        int id=in.card.id;var g=session.project().tracks().get(id).patch();
        if(events)g=out==null?g.listen(-1,g.event()):g.listen(out.card.id,ParticleEvents.Trigger.values()[out.pin]);
        else g=g.wire(NODES[in.pin],out==null?null:out.card.node);
        return new Change(id,g,false);
    }
}
