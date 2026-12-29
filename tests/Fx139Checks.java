package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static dev.rlpfox.prismweave.FxWorkbench.*;

/** 运行实际导入器、编译器、合并器与界面命中，不依赖游戏窗口。 */
public final class Fx139Checks {
    private static ParticleSimulation.Cost cost(Document d){return ParticleSimulation.cost(compile(d.values()),List.of());}
    interface Attempt {void run()throws Exception;}
    static void rejects(Attempt op)throws Exception {
        try {op.run();throw new AssertionError("错误输入被接收");}
        catch(IllegalArgumentException|IOException expected){}
    }
    public static void main(String[] args)throws Exception {
        var folder=Files.createDirectories(Path.of(args[0]));
        var s=new FxSession();var original=s.doc();
        assert cost(original).slots()==41&&cost(original).sprites()==287;
        var rate=original.copy();rate.values().addProperty("rate",48);s.commit(rate);assert cost(rate).slots()==60;
        var life=rate.copy();life.values().addProperty("lifetime",.75);s.commit(life);assert cost(life).sprites()==252;
        var ember=life.copy();ember.toggle("deathBurst");ember.values().add("startColor",array(2,.46f,.08f,1));s.commit(ember);
        assert cost(ember).slots()==36&&cost(ember).sprites()==36;
        assert original.values().getAsJsonObject("deathBurst").get("count").getAsInt()==6;
        var file=folder.resolve("test.fx.json");s.save(folder.resolve("sequence.fx.json"));assert !s.dirty();
        save(file,ember,false);
        assert s.history(false)&&s.dirty()&&cost(s.doc()).sprites()==252;
        assert s.history(true)&&!s.dirty();
        var reopened=load(file); assert reopened.values().equals(ember.values());reopened.toggle("deathBurst");assert cost(reopened).sprites()==252;
        var invalid=ember.copy();invalid.values().addProperty("rate",1000000);
        rejects(()->s.commit(invalid));rejects(()->save(file,invalid,false));assert s.doc()==ember&&load(file).values().equals(ember.values());
        var remote=star().values();remote.addProperty("rate",40);remote.addProperty("spin",10);
        var merged=s.merge(convert("新星雨",remote));assert merged.conflicts().size()==1;
        var conflict=merged.conflicts().getFirst();assert conflict.path().equals("rate");
        assert merged.draft().values().get("spin").getAsInt()==10&&!merged.draft().values().has("deathBurst");
        merged.choose(conflict,false);assert merged.draft().values().get("rate").getAsInt()==48;
        merged.choose(conflict,true);assert merged.draft().values().get("rate").getAsInt()==40;
        var ue=load(Path.of("tools/unreal_emitter.json"));var unity=load(Path.of("tools/unity_emitter.json"));
        var a=compile(ue.values());var b=compile(unity.values());
        assert a.physics().equals(b.physics())&&a.capacity()==36&&a.size()==b.size()&&a.seed()==b.seed();
        var v=a.physics().velocity(); // 0.3f × 100 有末位浮点误差；容差为十万分之一厘米。
        assert Math.abs(v.x()-20)<1e-5&&Math.abs(v.y()-30)<1e-5&&Math.abs(v.z()-200)<1e-5:v;
        assert !ue.values().has("collision")&&!ue.values().has("deathBurst");
        for(var d:List.of(ue,unity,blank(),original)){
            save(file,d,false);assert load(file).values().equals(d.values());
            var export=folder.resolve("copy.json");save(export,d,true);assert load(export).values().equals(d.values());
        }
        var bad=ue.source().raw().deepCopy();bad.add("Scripts",new JsonObject());rejects(()->convert("脚本",bad));
        var curve=unity.source().raw().deepCopy();curve.add("startLifetime",array(.5f,2));rejects(()->convert("随机区间",curve));
        var tiny=unity.source().raw().deepCopy();tiny.addProperty("maxParticles",30);rejects(()->convert("容量不足",tiny));
        rejects(()->load(Path.of("tools/unity_preview.csv")));
        rejects(()->parse(new ByteArrayInputStream("{\"a\":1,\"a\":2}".getBytes(StandardCharsets.UTF_8)),1024));
        for(var wh:List.of(new int[]{320,240},new int[]{480,270},new int[]{640,360},new int[]{960,540})){
            FxSession uiSession=new FxSession();
            for(int g=0;g<FxLayout.GROUPS.length;g++){
                var ui=new FxLayout(wh[0],wh[1]);int scroll=ui.maxScroll(g,uiSession.doc());
                ui.main(uiSession,g,scroll,"草稿 #0  ·  未播放","点重播看星雨  /  工程可恢复草稿  /  也可拖入 JSON",FxLayout.DIM,false,false,cost(original));
                for(var box:ui.boxes){
                    assert box.x()>=0&&box.y()>=0&&box.x()+box.w()<=ui.width&&box.y()+box.h()<=ui.height:box;
                    if(!box.action().isEmpty()) {
                        assert ui.hit(box.x(),box.y()).equals(box.action()):box;
                        assert ui.hit(box.x()+box.w()-1,box.y()+box.h()-1).equals(box.action()):box;
                    }
                }
                assert ui.boxes.stream().anyMatch(q->q.action().equals("play"));
                if(g==4)Files.writeString(folder.resolve("layout-"+ui.width+".json"),new Gson().toJson(ui.boxes));
            }
        }
        System.out.println("r139：导入、校验、历史、草稿、重导和四档界面命中通过");
    }
}
