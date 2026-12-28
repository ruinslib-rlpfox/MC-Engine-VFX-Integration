package dev.rlpfox.prismweave;

import com.google.gson.*;
import com.google.gson.stream.*;
import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** 导入只做一次坐标变换。保留原稿和归一化基线，永远不反写源工程。 */
final class FxWorkbench {
    private FxWorkbench() {}
    static final int LIMIT=64*1024;
    record Source(String name, String engine, JsonObject raw, JsonObject base, List<String> report) {}
    record Document(Source source, JsonObject values, JsonObject muted) {
        Document copy(){ return new Document(source,values.deepCopy(),muted.deepCopy()); }
        void check(){
            if(!"minecraft".equals(text(values,"space"))) throw new IllegalArgumentException("草稿坐标须为东、上、南");
            compile(values);
            if(!muted.isEmpty()) {
                var full=values.deepCopy();
                for(var k:muted.keySet()) {
                    if(!Set.of("deathBurst","collision").contains(k)||values.has(k)) throw new IllegalArgumentException("禁用模块冲突："+k);
                    full.add(k,muted.get(k));
                }
                compile(full);
            }
        }
        void toggle(String key){
            if(values.has(key)) muted.add(key,values.remove(key));
            else values.add(key,muted.has(key)?muted.remove(key):star().values.get(key));
        }
    }
    static Document star(){
        try(var stream=FxWorkbench.class.getResourceAsStream("/assets/prismweave/prism/particles/star_rain.json")){
            if(stream==null) throw new IOException("缺少星雨模板");
            return convert("星雨花火",parse(stream,LIMIT));
        }catch(IOException ex){throw new IllegalStateException(ex);}
    }
    static Document blank(){
        var o=star().values;
        o.remove("deathBurst"); o.remove("collision");
        o.addProperty("rate",12); o.addProperty("spread",0); o.addProperty("radius",0); o.addProperty("spin",0);
        o.addProperty("drag",0); o.addProperty("endScale",1); o.addProperty("lifetime",1);
        o.add("velocity",array(0,1,0)); o.add("acceleration",array(0,0,0));
        o.add("startColor",array(1,1,1,1)); o.add("endColor",array(1,1,1,0));
        return convert("空白光点",o);
    }
    static JsonArray array(float... nums){var a=new JsonArray(); for(float f:nums)a.add(new BigDecimal(Float.toString(f))); return a;}
    static EmitterSettings compile(JsonObject values){
        var e=PrismAssets.particles(values);
        ParticleSimulation.cost(e,List.of()).validate();
        return e;
    }
    // 限量解析，避免文件拖入后阻塞游戏或重复键悄悄覆盖前面的参数。
    static JsonObject parse(InputStream stream,int limit) throws IOException {
        byte[] bytes=stream.readNBytes(limit+1);
        if(bytes.length>limit) throw new IOException("文件太大，最多 "+(limit/1024)+" KiB");
        try(var r=new JsonReader(new InputStreamReader(new ByteArrayInputStream(bytes),StandardCharsets.UTF_8.newDecoder()))){
            r.setStrictness(Strictness.STRICT);
            var value=read(r,0);
            if(r.peek()!=JsonToken.END_DOCUMENT||!value.isJsonObject())throw new IOException("需要单个 JSON 对象");
            return value.getAsJsonObject();
        }
    }
    private static JsonElement read(JsonReader r,int depth) throws IOException {
        if(depth>18)throw new IOException("JSON 嵌套太深");
        switch(r.peek()){
            case BEGIN_OBJECT -> {
                r.beginObject(); var o=new JsonObject();
                while(r.hasNext()) {var key=r.nextName(); if(o.has(key))throw new IOException("字段重复："+key);o.add(key,read(r,depth+1));}
                r.endObject();return o;
            }
            case BEGIN_ARRAY -> { r.beginArray();var a=new JsonArray();while(r.hasNext())a.add(read(r,depth+1));r.endArray();return a; }
            case STRING -> {return new JsonPrimitive(r.nextString());}
            case BOOLEAN -> {return new JsonPrimitive(r.nextBoolean());}
            case NUMBER -> {
                String v=r.nextString(); if(v.length()>40)throw new IOException("数字过长");
                var n=new BigDecimal(v); if(Math.abs((long)n.scale())>64)throw new IOException("数字指数超限"); return new JsonPrimitive(n);
            }
            default -> throw new IOException("不支持空值或缺少字段："+r.getPath());
        }
    }
    static Document load(Path path) throws IOException {
        if(!Files.isRegularFile(path))throw new IOException("找不到文件："+path.getFileName());
        String name=path.getFileName().toString();
        if(name.toLowerCase(Locale.ROOT).endsWith(".csv"))throw new IOException("CSV 只读轨迹：请用原有双引擎回放，不会替换草稿");
        if(!name.toLowerCase(Locale.ROOT).endsWith(".json"))throw new IOException("需要导出的粒子 JSON，不直接读取引擎原生工程");
        try(var stream=Files.newInputStream(path)){
            var o=parse(stream,name.endsWith(".fx.json")?LIMIT*3:LIMIT);
            return decode(name,o);
        }
    }
    static Document decode(String name,JsonObject o){
        if(!"Prism.FxDraft/1".equals(str(o,"format")))return convert(name,o);
        only(o,"format","name","raw","values","muted");
        var source=convert(text(o,"name"),obj(o,"raw")).source;
        var doc=new Document(source,obj(o,"values"),obj(o,"muted"));doc.check();return doc;
    }
    static JsonObject encode(Document d){
        d.check(); var json=new JsonObject();
        json.addProperty("format","Prism.FxDraft/1"); json.addProperty("name",d.source.name);
        json.add("raw",d.source.raw);json.add("values",d.values);json.add("muted",d.muted);
        return json;
    }
    static void save(Path path,Document d,boolean export) throws IOException {
        var json=encode(d);
        Files.createDirectories(path.getParent());
        Path temp=Files.createTempFile(path.getParent(),"prism-",export?".json":".fx.json");
        try {
            Files.writeString(temp,(export?d.values:json).toString()+"\n",StandardCharsets.UTF_8);
            var check=load(temp);
            if(!check.values.equals(d.values)||(!export&&!check.muted.equals(d.muted))) throw new IOException("复读校验失败");
            try { Files.move(temp,path,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE); }
            catch(AtomicMoveNotSupportedException ex){Files.move(temp,path,StandardCopyOption.REPLACE_EXISTING);}
        }finally{Files.deleteIfExists(temp);}
    }
    static String str(JsonObject o,String k){return o.has(k)&&o.get(k).isJsonPrimitive()&&o.getAsJsonPrimitive(k).isString()?o.get(k).getAsString():"";}
    static String text(JsonObject o,String k){var s=str(o,k);if(s.isBlank()||s.length()>256)throw new IllegalArgumentException(k+" 需要有效名称");return s;}
    static JsonObject obj(JsonObject o,String k){if(!o.has(k)||!o.get(k).isJsonObject())throw new IllegalArgumentException("缺少对象 "+k);return o.getAsJsonObject(k);}
    static void only(JsonObject o,String... keys){var allowed=Set.of(keys);for(String k:o.keySet())if(!allowed.contains(k))throw new IllegalArgumentException("不支持字段："+k);}
    static Document convert(String name,JsonObject raw){
        var log=new ArrayList<String>(); String engine; JsonObject out;
        if("Prism.Niagara/1".equals(str(raw,"Format"))){
            engine="UE"; out=niagara(raw,log);
        }else if("Prism.UnityEmitter/1".equals(str(raw,"format"))){
            engine="Unity"; out=unity(raw,log);
        }else if("Prism.Particles/1".equals(str(raw,"format"))){
            var e=compile(raw);
            engine=switch(text(raw,"space")){case "unreal" -> "UE";case "unity" -> "Unity";default -> "棱光";};
            out=engine.equals("棱光")?raw.deepCopy():normalize(e);
            log.add("原空间 "+text(raw,"space")+"  速度 "+raw.get("velocity"));
        }else if("Prism.UnityParticle/1".equals(str(raw,"format")))throw new IllegalArgumentException("这是 Unity 材质，不含发射规则；请导出可编辑粒子");
        else throw new IllegalArgumentException("未知格式：需要粒子参数或已整理的 Niagara 模块 JSON");
        // 浮点数以写盘后的十进制表示作为基线，避免 0.1f 重开后误判为本地覆盖。
        out=JsonParser.parseString(out.toString()).getAsJsonObject();
        var e=compile(out);
        log.add("创作坐标：东 / 上 / 南，单位格与秒");
        log.add("速度 "+out.get("velocity")+"  加速度 "+out.get("acceleration"));
        log.add("速率 "+e.rate()+"  寿命 "+e.lifetime()+"  主槽 "+e.capacity());
        log.add("发射规则不含材质；可另拖入材质 JSON 绑定到轨道");
        return new Document(new Source(name,engine,raw.deepCopy(),out.deepCopy(),List.copyOf(log)),out,new JsonObject());
    }
    private static JsonObject unity(JsonObject raw,List<String> log){
        only(raw,"format","version","object","local","seed","rateOverTime","startLifetime","startSize","startColor","velocity","acceleration","maxParticles");
        if(!raw.has("local")||!new JsonPrimitive(true).equals(raw.get("local")))throw new IllegalArgumentException("只支持 Unity 局部空间");
        log.add("Unity "+text(raw,"version")+" / "+text(raw,"object"));
        var o=new JsonObject();o.addProperty("format","Prism.Particles/1");o.addProperty("space","unity");
        for(var k:List.of("seed","velocity","acceleration","startColor"))o.add(k,raw.get(k));
        o.add("endColor",raw.get("startColor"));o.add("rate",raw.get("rateOverTime"));o.add("lifetime",raw.get("startLifetime"));o.add("size",raw.get("startSize"));
        for(var k:List.of("radius","spread","drag","spin"))o.addProperty(k,0);o.addProperty("endScale",1);
        var e=compile(o);
        if(!raw.has("maxParticles")||!raw.get("maxParticles").isJsonPrimitive()||!raw.getAsJsonPrimitive("maxParticles").isNumber()||raw.get("maxParticles").getAsBigDecimal().intValueExact()<e.capacity())throw new IllegalArgumentException("maxParticles 不足以容纳连续粒子");
        log.add("局部米 → 格，南北翻转："+raw.get("velocity"));
        log.add("常量速率与寿命；点发射，颜色和大小固定");
        return normalize(e);
    }
    private static JsonObject niagara(JsonObject raw,List<String> log){
        for(var k:List.of("MeshRenderer","PreviewRoute","Scripts"))if(raw.has(k)) throw new IllegalArgumentException(k+" 属于高级模块，不能简化为可编辑稿");
        var e=NiagaraModules.compile(raw);
        var p=e.physics();var b=e.events();
        if(!p.fields().isEmpty()||p.randomSpeed()||p.collision().floor()!=null) throw new IllegalArgumentException("局部力场、随机上升与平面碰撞需使用原高级播放器");
        if(b.count()>0&&(!b.triggers().equals(Set.of(ParticleEvents.Trigger.Death))||b.minSpeed()!=0||b.queueSize()!=1))throw new IllegalArgumentException("仅可转换单队列死亡火花，MinSpeed 必须为 0");
        log.add("Niagara 北 / 东 / 上厘米 → 东 / 上 / 南格");
        log.add("原模块 "+raw.getAsJsonArray("Modules").size()+" 项，关闭项仅保留在原稿");
        log.add("速度与重力分别合并为向量；阻力累加");
        var v=p.velocity();log.add("源初速 ["+v.x()+", "+v.y()+", "+(v.z()+e.speed())+"] 厘米/秒");
        return normalize(e);
    }
    private static BigDecimal meters(float v){return new BigDecimal(Float.toString(v)).movePointLeft(2).stripTrailingZeros();}
    private static JsonArray vector(ParticlePhysics.Vec v,float up){var a=new JsonArray();a.add(meters(v.y()));a.add(meters(v.z()+up));a.add(meters(-v.x()));return a;}
    private static JsonArray color(ParticlePhysics.Color c){return array(c.r(),c.g(),c.b(),c.a());}
    private static JsonObject normalize(EmitterSettings e){
        var o=new JsonObject();o.addProperty("format","Prism.Particles/1");o.addProperty("space","minecraft");
        o.addProperty("seed",e.seed());o.addProperty("rate",e.rate());o.addProperty("lifetime",e.lifetime());
        o.addProperty("radius",meters(e.radius()));o.addProperty("spread",meters(e.spread()));o.addProperty("size",meters(e.size()));
        o.addProperty("drag",e.drag());o.addProperty("spin",e.spin());var p=e.physics();
        o.add("velocity",vector(p.velocity(),e.speed()));o.add("acceleration",vector(p.acceleration(),0));
        o.addProperty("endScale",p.endSize());o.add("startColor",color(p.start()));o.add("endColor",color(p.end()));
        var c=p.collision();if(c.blocks()){
            var a=new JsonObject();a.addProperty("radius",meters(c.radius()));a.addProperty("bounce",c.bounce());a.addProperty("friction",c.friction());o.add("collision",a);
        }
        var b=e.events();if(b.count()>0){
            var a=new JsonObject();a.addProperty("count",b.count());a.addProperty("lifetime",b.lifetime());a.addProperty("speed",meters(b.speed()));a.addProperty("spread",meters(b.spread()));a.addProperty("gravity",meters(b.gravity()));a.addProperty("size",meters(b.size()));a.add("color",color(b.color()));o.add("deathBurst",a);
        }
        return o;
    }
}
