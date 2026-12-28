package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import static dev.rlpfox.prismweave.FxTimeline.*;
import static dev.rlpfox.prismweave.FxWorkbench.*;
import static dev.rlpfox.prismweave.Fx139Checks.rejects;

/** 时间轴及转换器输出的实际联调，使用真实编译器、序列化器和图形常量布局。 */
public final class FxTimelineChecks {
    static boolean close(float a,float b){return Math.abs(a-b)<.00001f;}
    static void denseKeys(){
        var keys=new ArrayList<Key>();
        for(int i=0;i<MAX_KEYS;i++){
            var ch=Channel.values()[i%Channel.values().length];
            keys.add(new Key(ch,i*3,(i%11)*.1f,Ease.values()[i%3]));
        }
        var t=new Track("满轨",blank(),0,800,false,false,keys,null);
        for(var ch:Channel.values())for(int f=-1;f<=800;f++){
            Key left=null,right=null;
            for(var k:t.keys())if(k.channel()==ch){if(k.frame()>f){right=k;break;}left=k;}
            assert t.at(ch,f)==(left!=null&&left.frame()==f?left:null);
            float expected=left==null?right.value():right==null?left.value():left.value()+(right.value()-left.value())*left.ease().apply((float)(f-left.frame())/(right.frame()-left.frame()));
            assert close(t.sample(ch,f),expected):ch+" / "+f;
        }
    }
    public static void main(String[] args)throws Exception{
        denseKeys();
        var folder=Files.createDirectories(Path.of(args[0]));
        var p=demo();var a=p.tracks().getFirst();var b=p.tracks().get(1);
        assert p.peak(false).tracks()==3&&p.peak(false).slots()==151;
        assert a.covers(0)&&a.covers(239)&&!a.covers(240)&&!a.covers(-1);
        assert close(a.pose(15).gain(),.8f)&&a.pose(239).gain()==0&&a.pose(0).gain()==0;
        assert close(a.pose(105).gain(),1.3f)&&close(b.pose(0).x(),-.8f)&&close(b.pose(149).x(),.8f);
        var hold=b.key(Channel.Z,5,new Key(Channel.Z,5,-2,Ease.HOLD)).key(Channel.Z,15,new Key(Channel.Z,15,2,Ease.LINEAR));
        assert hold.pose(0).z()==-2&&hold.pose(14).z()==-2&&hold.pose(15).z()==2;
        rejects(()->hold.key(Channel.Z,5,new Key(Channel.Z,15,1,Ease.LINEAR)));
        rejects(()->a.span(1,5));rejects(()->p.duration(239));rejects(()->new Key(Channel.ALPHA,0,1.1f,Ease.HOLD));
        rejects(()->new Key(Channel.GAIN,0,Float.NaN,Ease.HOLD));rejects(()->new FxTimeline(1,false,List.of()));
        assert p.replace(0,a.flags(true,false)).peak(false).tracks()==2;
        assert p.replace(0,a.flags(false,true)).peak(false).tracks()==1;
        var heavy=blank();heavy.values().addProperty("rate",65536);var full=Track.of(heavy,60);
        var separate=new FxTimeline(240,false,List.of(full,full.span(60,60),full.span(120,60),full.span(180,60)));
        assert separate.peak(false).slots()==65536;
        rejects(()->new FxTimeline(240,false,List.of(full,full,full,full)).peak(false));
        rejects(()->new FxTimeline(240,false,Collections.nCopies(17,full)));
        var session=new FxSession();session.commit(p,1);session.markOpened();session.select(2);assert !session.dirty();
        session.append(a);assert session.index()==3&&session.dirty()&&session.project().tracks().size()==4;
        session.history(false);assert session.index()==2&&!session.dirty();session.history(true);assert session.index()==3;
        session.history(false);session.replace(session.track().named("云"));assert !session.history(true);
        var mixed=FxProjectIO.read(Path.of("tools/crossfire.fx.json")).project();
        assert mixed.tracks().getFirst().doc().source().engine().equals("UE");
        assert mixed.tracks().get(1).doc().source().engine().equals("Unity");
        assert mixed.tracks().get(2).material().engine().equals("UE");
        assert mixed.tracks().getFirst().material().compile().blend()==UeMaterial.Blend.ADDITIVE;
        assert mixed.tracks().get(1).material().compile().blend()==UeMaterial.Blend.TRANSLUCENT;
        var file=folder.resolve("sequence.fx.json");
        for(var seq:List.of(p,session.project(),mixed))for(boolean portable:new boolean[]{false,true}){
            FxProjectIO.save(file,seq,portable);var reopened=FxProjectIO.read(file).project();
            assert reopened.peak(false).equals(seq.peak(false));assert FxProjectIO.encode(seq,portable).equals(FxProjectIO.encode(reopened,portable));
            if(!portable)assert reopened.tracks().getFirst().doc().source().engine().equals(seq.tracks().getFirst().doc().source().engine());
        }
        var single=folder.resolve("old.fx.json");save(single,star(),false);assert FxProjectIO.read(single).emitter()!=null;
        var bad=FxProjectIO.encode(mixed,false);bad.getAsJsonArray("tracks").get(1).getAsJsonObject().addProperty("duration",0);
        rejects(()->FxProjectIO.decode(bad));assert FxProjectIO.read(file).project().tracks().size()==3;
        var fx=FxProjectIO.read(Path.of("tools/unity_preview.json")).material();assert fx.engine().equals("Unity");
        assert FxProjectIO.read(Path.of("tools/unreal_preview.json")).material().engine().equals("UE");
        var edited=fx.edit(0,6.25f).edit(1,.7f).edit(4,3);
        assert edited.value(0)==6.25f&&edited.value(1)==.7f&&edited.compile().blockLight().radius()==3;
        assert fx.value(0)!=6.25f;rejects(()->fx.edit(0,300));rejects(()->fx.edit(1,-.5f));rejects(()->fx.edit(10,1));
        assert FxMaterial.glow().edit(2,5).compile().blend()==UeMaterial.Blend.ADDITIVE;
        Files.copy(Path.of("tools/unity_preview.csv"),folder.resolve("unity_preview.csv"),StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(folder.resolve("unity_preview.json"),edited.encode().toString());
        var replay=ParticleTake.load(folder,"unity_preview",null,null);assert replay.material().blockLight().radius()==3;
        var props=fx.encode().getAsJsonObject("material");var uv=new JsonArray();
        for(String k:new String[]{"UOffset","VOffset","UScroll","VScroll","SheetColumns","SheetRows","SheetFrames","SheetFPS"}){
            var item=new JsonObject();item.addProperty("ParameterName",k);item.addProperty("ParameterValue",2);uv.add(item);
        }
        props.add("ScalarParameterValues",uv);rejects(()->FxMaterial.read("缺失主图",props));
        props.add("TextureParameterValues",JsonParser.parseString("[{\"ParameterName\":\"ParticleTexture\",\"ParameterValue\":\"prismfx:textures/fx/test.png\"}]"));
        var mat=FxMaterial.read("序列图",props).compile();var light=ByteBuffer.allocate(UeMaterial.LIGHT_BYTES);
        mat.writeLighting(light);assert light.position()==64&&light.getFloat(48)==2&&light.getFloat(60)==2;
        uv.get(5).getAsJsonObject().addProperty("ParameterValue",2.5);rejects(()->FxMaterial.read("非法行数",props));
        var e=compile(a.doc().values());var params=ByteBuffer.allocate(EmitterSettings.GPU_BYTES);
        e.writeGpu(params,0,0,0,0,true,0,0,0,new int[ParticlePhysics.GRID_WORDS]);
        float r=params.getFloat(112),radius=params.getFloat(64),spark=params.getFloat(params.capacity()-20);
        new Pose(1,2,3,2,1.5f,.25f,2,1,1).apply(params);
        assert close(params.getFloat(112),r*3)&&close(params.getFloat(124),e.physics().start().a()*.25f);
        assert close(params.getFloat(64),2*radius)&&close(params.getFloat(params.capacity()-20),2*spark);
        clock(p,e);layout(folder,mixed);
        var external=Path.of("tests/fx-sample");
        try(var modelSource=Files.newInputStream(external.resolve("model.glb"))){
            var model=GlbAsset.read(modelSource);
            var part=model.parts().getFirst();
            assert part.base().width()==32&&part.base().height()==32&&part.key().transmission()>0;
            assert model.parts().size()==2&&model.skin().clips().size()>=2;
            var bound=FxProjectIO.read(external.resolve("bound.fx.json")).project();
            assert bound.tracks().getFirst().material().compile().texture().startsWith("prismweave:textures/fx/");
            FxProjectIO.save(folder.resolve("glass.fx.json"),bound,false);
        }
        System.out.println("通过：多轨、预算、关键帧、定位、双引擎样例、工程回读、GPU 参数和布局");
    }
    static void clock(FxTimeline p,EmitterSettings e){
        var clock=new FxTransport(p,238,false,100);assert clock.advance(0,4).frame()==238;
        var s=clock.advance(.05,4);assert s.frame()==1&&s.cycle()==1;
        clock.pause(true);assert clock.advance(.1,4).frame()==1;
        clock.seek(180);assert clock.paused()&&clock.frame()==180;clock.pause(false);clock.speed(200);
        clock.advance(.2,4);assert clock.advance(.25,4).frame()==184;
        clock.defer(2);assert clock.advance(.3,4).frame()==184;clock.waitForBudget();assert clock.advance(.35,4).frame()==184;
        var once=new FxTransport(p.flipLoop(),238,false,100);once.advance(0,4);once.advance(.05,4);
        assert once.paused()&&once.frame()==239;once.pause(false);assert once.frame()==0;
        int done=0,batches=0;
        do{
            var step=FxTransport.plan(e,7100,done,batches==0,4);
            assert step.count()<=4&&step.count()>0;
            if(batches==0)assert step.begin()>6800&&step.reset();else assert !step.reset()&&step.begin()==done;
            done=step.begin()+step.count();batches++;
        }while(done<7100&&batches<100);
        assert done==7100&&batches<80;assert FxTransport.plan(e,0,done,false,4).reset();
        assert FxTransport.plan(e,100,100,false,4).count()==0;
    }
    static void layout(Path folder,FxTimeline mixed)throws Exception{
        var s=new FxSession();s.commit(mixed,1);
        for(int w:new int[]{320,427,480,640,960})for(int zoom:new int[]{1,8,64})for(boolean show:new boolean[]{false,true}){
            int h=Math.max(240,w*9/16);var ui=new FxLayout(w,h);
            var strip=new FxStrip(w,h,240,90,zoom,1,3,show);
            var curve=show?new FxCurve(strip,h,s.track(),Channel.X):null;
            if(show){
                assert Math.abs(curve.value(curve.y(0)))<.05f;assert curve.closest(s.track(),strip.px(30),curve.y(.9f))==0;
                assert curve.value(curve.top)==curve.high&&curve.value(curve.bottom)==curve.low;
            }
            strip.draw(ui,s,90,Channel.X,zoom,1,100,true,"1.50s  ·  播放中  #1","空格暂停或继续  /  左右逐帧  /  Tab 看景",FxLayout.MINT,mixed.peak(false),null,curve);
            assert Math.abs(strip.frame(strip.px(90),1)-90)<=1;
            for(var b:ui.boxes){
                assert b.x()>=0&&b.y()>=0&&b.w()>0&&b.h()>0&&b.x()+b.w()<=w&&b.y()+b.h()<=h:b;
                if(!b.action().isEmpty()){
                    assert ui.hit(b.x(),b.y()).equals(b.action()):b;
                    assert ui.hit(b.x()+b.w()-1,b.y()+b.h()-1).equals(b.action()):b;
                }
            }
            if(zoom==1)Files.writeString(folder.resolve((show?"curve-":"layout-")+w+".json"),new Gson().toJson(ui.boxes));
        }
    }
}
