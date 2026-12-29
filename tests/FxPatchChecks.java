package dev.rlpfox.prismweave;

import java.nio.*;
import java.nio.file.*;
import java.util.*;
import com.google.gson.Gson;
import static dev.rlpfox.prismweave.FxPatch.Node.*;
import static dev.rlpfox.prismweave.ParticleEvents.Trigger.*;
import static dev.rlpfox.prismweave.Fx139Checks.rejects;

/** 与实际鼠标操作相同的按下、拖动、释放、校验、序列化链。 */
public final class FxPatchChecks {
    static FxLayout.Box hit(FxLayout ui,String action){return ui.boxes.stream().filter(b->b.action().equals(action)).findFirst().orElseThrow();}
    static void preview(FxSession s,Path dir,boolean events,int w)throws Exception{
        var canvas=new FxCanvas();var ui=new FxLayout(w,Math.max(240,w*9/16));canvas.events=events;canvas.home(w,ui.height);
        canvas.draw(ui,s,0,0,true,"1.63s  ·  播放中",events?"拖出生、碰撞或死亡端口到另一轨的左侧输入":"拖标题移动 · 拖端口连线 · 右键输入断线 · 点数值编辑",FxLayout.MINT);
        for(var b:ui.boxes){
            assert b.x()>=0&&b.y()>=0&&b.x()+b.w()<=w&&b.y()+b.h()<=ui.height&&b.w()>0&&b.h()>0:b;
            if(b.action().startsWith("jack:")&&b.w()==13&&b.h()==13)assert ui.hit(b.x()+6,b.y()+6).equals(b.action()):b;
        }
        Files.writeString(dir.resolve((events?"events":"nodes")+"-"+w+".json"),new Gson().toJson(ui.boxes));
        if(w<640)return;
        String out=events?"jack:0:EVENT:o0":"jack:0:MATERIAL:o4",in=events?"jack:2:EVENT:i0":"jack:0:GLASS:i8";
        var a=hit(ui,out);var b=hit(ui,in);canvas.press(out,a.x(),a.y(),false);canvas.drag(b.x(),b.y());
        var change=canvas.release(ui.hit(b.x()+6,b.y()+6),b.x(),b.y());assert change!=null&&!change.layout();
        if(events){assert change.id()==2&&change.patch().source()==0&&change.patch().event()==Spawn;}
        else assert change.patch().wires().get(GLASS)==MATERIAL;
        var clear=canvas.press(in,0,0,true);assert clear.patch().source()==-1;
        String card=events?"card:0:EVENT":"card:0:FLOW";
        canvas.press(card,0,0,false);canvas.drag(42,32);var move=canvas.release("",42,32);
        assert move.layout()&&!move.patch().positions().isEmpty();assert FxPatch.read(move.patch().encode()).equals(move.patch());
    }
    static FxLayout draw(FxCanvas canvas,FxSession s,int x,int y){
        var ui=new FxLayout(320,240);canvas.draw(ui,s,x,y,true,"1.63s  ·  播放中","拖端口连线",FxLayout.MINT);return ui;
    }
    static void interaction(FxTimeline p,Path dir)throws Exception{
        var s=new FxSession();s.commit(p,0);s.markOpened();var a=s.track();var network=s.network();
        var first=network.runs.getFirst();var m=network.material(first,UeMaterial.DEFAULT);
        assert m==network.material(first,UeMaterial.DEFAULT);
        assert m.packedJson().equals(a.patch().material(a.material(),UeMaterial.DEFAULT).packedJson());
        var canvas=new FxCanvas();canvas.home(320,240);var ui=draw(canvas,s,0,0);
        var cached=draw(canvas,s,110,120);assert cached.boxes.equals(ui.boxes);
        assert hit(cached,"card:0:FLOW")==hit(ui,"card:0:FLOW");
        assert ui.boxes.size()<350:ui.boxes.size();
        var out=hit(ui,"jack:0:MATERIAL:o4");var in=hit(ui,"jack:0:GLASS:i8");
        int x=in.x()+6,y=in.y()+6;
        canvas.press(out.action(),out.x(),out.y(),false);
        var snapped=draw(canvas,s,x,y+10);
        assert snapped.boxes.getLast().label().contains("材质 → 玻璃")&&snapped.boxes.getLast().ink()==FxLayout.MINT;
        Files.writeString(dir.resolve("snap-320.json"),new Gson().toJson(snapped.boxes));
        var snap=canvas.release(snapped.hit(x,y+10),x,y+10);assert snap.patch().wires().get(GLASS)==MATERIAL;
        canvas.press(in.action(),x,y,false);assert canvas.release(out.action(),out.x()+6,out.y()+6).equals(snap);
        canvas.press(out.action(),0,0,false);assert canvas.release("",155,40)==null;
        canvas.press("jack:0:RIM:o6",0,0,false);var flow=hit(ui,"jack:0:FLOW:i5");
        assert draw(canvas,s,flow.x()+6,flow.y()+6).boxes.getLast().label().contains("循环");
        rejects(()->canvas.release(flow.action(),flow.x()+6,flow.y()+6));assert !canvas.busy()&&!s.dirty();
        var moved=a.patch(a.patch().move(FLOW,new FxPatch.Point(12,20)));
        s.replace(moved);assert s.network()==network&&s.dirty();
        assert hit(draw(canvas,s,0,0),"card:0:FLOW").x()!=hit(ui,"card:0:FLOW").x();
        assert s.history(false)&&s.network()==network&&!s.dirty();assert s.history(true)&&s.network()==network;
        rejects(()->s.replace(moved.patch(moved.patch().listen(2,Death))));assert s.track()==moved&&s.network()==network;
        s.replace(a.patch(snap.patch()));assert s.network()!=network;
        s.commit(p,0);s.markOpened();canvas.events=true;canvas.home(320,240);ui=draw(canvas,s,0,0);
        var src=hit(ui,"jack:2:EVENT:o2");var dest=hit(ui,"jack:0:EVENT:i0");
        canvas.press(src.action(),0,0,false);var invalid=draw(canvas,s,dest.x()+6,dest.y()+6);
        assert invalid.boxes.getLast().ink()==FxLayout.WARN&&invalid.boxes.getLast().label().contains("环");
        rejects(()->canvas.release(dest.action(),dest.x()+6,dest.y()+6));assert !s.dirty();
        canvas.press("jack:0:EVENT:o1",0,0,false);var middle=hit(ui,"jack:1:EVENT:i0");
        assert draw(canvas,s,middle.x()+6,middle.y()+6).boxes.getLast().label().contains("启用碰撞");canvas.cancel();
        canvas.press("jack:0:EVENT:o0",0,0,false);var last=hit(ui,"jack:2:EVENT:i0");
        var replace=draw(canvas,s,last.x()+6,last.y()+6);assert replace.boxes.getLast().label().contains("替换");
        Files.writeString(dir.resolve("rewire-320.json"),new Gson().toJson(replace.boxes));canvas.cancel();
        var many=p;while(many.tracks().size()<16)many=many.add(FxTimeline.Track.of(FxWorkbench.blank(),60));
        s.commit(many,15);var focus=hit(draw(canvas,s,0,0),"card:15:EVENT");assert focus.y()>FxCanvas.TOP;
        canvas.press("pan",10,80,false);canvas.drag(140,220);canvas.release("",140,220);canvas.focus();
        var centered=hit(draw(canvas,s,0,0),"card:15:EVENT");assert Math.abs(centered.x()+centered.w()/2-160)<=1;
        s.select(1);assert hit(draw(canvas,s,0,0),"jack:1:EVENT:i0").w()==13;
        System.out.println("小屏节点画布矩形数："+cached.boxes.size()+"；缓存复用、定位、吸附、替换提示与拒绝无效连线通过");
    }
    static void program(UeMaterial m,Path path)throws Exception{
        var buf=ByteBuffer.allocate(UeMaterial.GPU_BYTES+UeMaterial.LIGHT_BYTES).order(ByteOrder.nativeOrder());
        m.writeGpuProgram(buf);m.writeLighting(buf);assert !buf.hasRemaining();Files.write(path,buf.array());
    }
    public static void main(String[] args)throws Exception{
        Path dir=Files.createDirectories(Path.of(args[0]));var s=new FxSession();var p=FxProjectIO.read(Path.of("tools/relay.fx.json")).project();
        interaction(p,dir);
        var n=new FxNetwork(p,false);assert n.runs.size()==3;
        var a=p.tracks().getFirst();var b=p.tracks().get(1);var c=p.tracks().get(2);
        assert a.patch().chain().equals(List.of(FLOW,RIM));assert b.patch().chain().equals(List.of(GLASS,DISSOLVE));
        int slots=n.runs.getFirst().config().capacity();assert n.peak.slots()==slots*3;
        for(var r:n.runs){
            var t=r.track();var m=t.patch().material(t.material(),UeMaterial.DEFAULT);
            assert m.instructionCount()>5&&m.instructionCount()<=32;
            assert r.config().capacity()==slots;assert r.mask()==(r.id()==0?0:4);
            if(r.publishes())assert r.config().events().publishOnly()&&ParticleSimulation.layout(r.config()).lanes()==1;
            program(m,dir.resolve("track"+r.id()+".bin"));
        }
        var file=dir.resolve("linked.fx.json");
        for(boolean portable:new boolean[]{false,true}){
            FxProjectIO.save(file,p,portable);var copy=FxProjectIO.read(file).project();
            assert FxProjectIO.encode(copy,portable).equals(FxProjectIO.encode(p,portable));
        }
        var moved=p.move(0,2);assert moved.tracks().getFirst().patch().source()==2&&moved.tracks().get(1).patch().source()==0;
        assert new FxNetwork(moved,false).runs.getFirst().id()==2;
        var removed=p.remove(1);assert !removed.tracks().get(1).patch().has(SPAWN)&&removed.peak(false).tracks()==1;
        assert p.replace(0,a.flags(true,false)).peak(false).tracks()==0;
        var solo=new FxNetwork(p.replace(2,c.flags(false,true)),false);assert solo.runs.size()==3&&!solo.runs.getFirst().visible();
        var fan=new FxNetwork(p.replace(2,c.patch(c.patch().listen(0,Spawn))),false);
        assert fan.runs.getFirst().config().events().queueSize()==2&&fan.peak.slots()==5*slots;
        rejects(()->p.replace(0,a.patch(a.patch().listen(2,Spawn))).peak(false));
        rejects(()->p.replace(1,b.patch(b.patch().listen(0,Collision))).peak(false));
        rejects(()->a.patch().wire(FLOW,RIM));rejects(()->a.patch().wire(SPEED,COLOR));rejects(()->a.patch().amount(NOISE,Float.NaN));
        var collision=FxTimeline.Track.of(FxWorkbench.star(),300);assert new FxNetwork(p.replace(0,collision).replace(1,b.patch(b.patch().listen(0,Collision))),false).runs.get(1).mask()==2;
        assert FxTransport.linked(150,170,false,4).reset()&&FxTransport.linked(150,170,false,4).begin()==0;
        assert FxTransport.linked(160,153,false,4).pending()&&FxTransport.linked(160,160,false,4).count()==0;
        var mat=FxProjectIO.read(Path.of("tools/tide/particle.fxmat.json")).material().compile();assert mat.instructionCount()==30;
        program(mat,dir.resolve("glass.bin"));
        var slash=FxProjectIO.read(Path.of("tools/slash.fx.json")).project().tracks().getFirst().material().compile();
        assert slash.instructionCount()==31;program(slash,dir.resolve("slash.bin"));
        assert FxProjectIO.read(Path.of("tools/tide/bound.fx.json")).project().peak(false).slots()==1;
        var animated=a.patch().material(a.material(),UeMaterial.DEFAULT);
        var early=ByteBuffer.allocate(UeMaterial.GPU_BYTES);var late=ByteBuffer.allocate(UeMaterial.GPU_BYTES);
        animated.writeGpuProgram(early,a,0);animated.writeGpuProgram(late,a,150);
        assert !Arrays.equals(early.array(),late.array());
        animated.writeGpuProgram(late.clear(),a,0);assert Arrays.equals(early.array(),late.array());
        try(var input=Files.newInputStream(Path.of("tools/tide/look.json"))){
            var recipe=LookRecipe.read(input);var f=recipe.layers().getFirst().finish();assert f.glass().transmissionNode()>0;
            var buf=recipe.pack(ByteBuffer.allocate(LookRecipe.BYTES),0,new org.joml.Matrix4f(),new float[16],null,f,true);
            assert buf.getFloat(268)==f.glass().transmissionNode();
        }
        s.commit(p,0);s.markOpened();s.replace(a.patch(a.patch().wire(NOISE,null)));assert s.history(false)&&!s.dirty();
        for(int w:new int[]{320,480,640,960})for(boolean events:new boolean[]{false,true})preview(s,dir,events,w);
        System.out.println("通过：跨轨转发、分支、环路、拖动连线、断开、重排、独奏、动态材质及原创样例校验");
    }
}
