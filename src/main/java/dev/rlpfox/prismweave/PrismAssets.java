package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.io.*;
import java.util.*;

/** 资源包内的逻辑路径由调用者解析；编译阶段不访问世界、渲染线程或显卡。 */
public final class PrismAssets {
    private PrismAssets() {}
    @FunctionalInterface public interface Source { Reader open(String path) throws IOException; }

    public record Effect(EmitterSettings emitter, List<EventRoute> routes, UeMaterial material) {
        public Effect {
            Objects.requireNonNull(emitter);
            Objects.requireNonNull(material);
            routes = List.copyOf(routes);
            if (routes.size() > EventRoute.MAX_HOPS) throw new IllegalArgumentException("事件链超过 4 跳");
            var parent = emitter;
            for (var route : routes) {
                route.mask(parent);
                parent = route.receiver();
            }
            ParticleSimulation.cost(emitter, routes).validate();
        }
        public ParticleSimulation.Cost cost() { return ParticleSimulation.cost(emitter, routes); }
    }

    private static String path(String name) {
        if (name.length()>160 || !name.matches("(?:[a-z0-9_-]+/)*[a-z0-9_-]+\\.json"))
            throw new IllegalArgumentException("需要资源包内的 JSON 相对路径："+name);
        return name;
    }
    private static JsonObject json(Source source, String file) throws IOException {
        try (var reader = source.open(path(file))) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (IOException | RuntimeException ex) { throw new IOException(file+"："+ex.getMessage(),ex); }
    }
    public static Effect load(String manifest, Source source) throws IOException {
        try {
            var root = json(source,manifest);
            only(root,"format","emitter","material","route");
            if (!"Prism.Effect/1".equals(text(root,"format"))) throw new IllegalArgumentException("需要 Prism.Effect/1");
            var file = path(text(root,"emitter"));
            var data = json(source,file);
            EmitterSettings emitter;
            try {
                emitter = data.has("format") ? particles(data) : EmitterSettings.parse(data);
            } catch (IOException | RuntimeException ex) { throw new IOException(file+"："+ex.getMessage(),ex); }
            String route = root.has("route") ? text(root,"route") : data.has("PreviewRoute") ? text(data,"PreviewRoute") : null;
            var links = EventRoute.chain(route,emitter,n -> source.open("niagara/"+n+".json"));
            var material = UeMaterial.DEFAULT;
            if (root.has("material")) {
                String name = path(text(root,"material"));
                try (var reader = source.open(name)) {
                    material = UeMaterial.read(reader,n -> source.open("materials/functions/"+n+".json"));
                } catch (IOException | RuntimeException ex) { throw new IOException(name+"："+ex.getMessage(),ex); }
            }
            return new Effect(emitter,links,material);
        } catch (IOException | RuntimeException ex) { throw new IOException("特效 "+manifest+"："+ex.getMessage(),ex); }
    }

    private static void only(JsonObject obj,String... keys) {
        var allowed = Set.of(keys);
        for (var key : obj.keySet()) if (!allowed.contains(key)) throw new IllegalArgumentException("未知字段："+key);
    }
    private static String text(JsonObject obj,String name) {
        if (!obj.has(name) || !obj.get(name).isJsonPrimitive() || !obj.getAsJsonPrimitive(name).isString())
            throw new IllegalArgumentException(name+" 需要字符串");
        return obj.get(name).getAsString();
    }
    private static JsonPrimitive number(JsonElement e,String name) {
        if (e==null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber() || !Float.isFinite(e.getAsFloat()))
            throw new IllegalArgumentException(name+" 需要有限数字");
        return e.getAsJsonPrimitive();
    }
    private static float num(JsonObject obj,String key) { return number(obj.get(key),key).getAsFloat(); }
    private static float[] array(JsonObject obj,String name,int length) {
        if (!obj.has(name) || !obj.get(name).isJsonArray() || obj.getAsJsonArray(name).size()!=length)
            throw new IllegalArgumentException(name+" 需要 "+length+" 个分量");
        var values = new float[length];
        for (int i=0;i<length;i++) values[i]=number(obj.getAsJsonArray(name).get(i),name).getAsFloat();
        return values;
    }
    private static ParticlePhysics.Color color(JsonObject obj,String name) {
        var a=array(obj,name,4);
        return new ParticlePhysics.Color(a[0],a[1],a[2],a[3]);
    }
    // 外部坐标只在这里转换一次，复用原有脚本、事件和显卡参数的厘米制接口。
    private enum Space {
        minecraft(100), unity(100), unreal(1);
        final float scale;
        Space(float scale) { this.scale=scale; }
        ParticlePhysics.Vec vector(JsonObject obj,String key) {
            var v=array(obj,key,3);
            return switch (this) {
                case minecraft -> new ParticlePhysics.Vec(-v[2]*scale,v[0]*scale,v[1]*scale);
                case unity -> new ParticlePhysics.Vec(v[2]*scale,v[0]*scale,v[1]*scale);
                case unreal -> new ParticlePhysics.Vec(v[0],v[1],v[2]);
            };
        }
    }
    static EmitterSettings particles(JsonObject o) {
        only(o,"format","space","seed","rate","lifetime","radius","spread","velocity","acceleration","drag","size","endScale","startColor","endColor","spin","collision","deathBurst");
        if (!"Prism.Particles/1".equals(text(o,"format"))) throw new IllegalArgumentException("未知粒子版本");
        Space space=Space.valueOf(text(o,"space"));
        float scale=space.scale, rate=num(o,"rate"), life=num(o,"lifetime");
        var collision=ParticlePhysics.Collision.OFF;
        if (o.has("collision")) {
            var c=o.getAsJsonObject("collision");
            only(c,"radius","bounce","friction");
            collision=new ParticlePhysics.Collision(true,null,num(c,"radius")*scale,num(c,"bounce"),num(c,"friction"));
        }
        var events=ParticleEvents.OFF;
        if (o.has("deathBurst")) {
            var b=o.getAsJsonObject("deathBurst");
            only(b,"count","lifetime","speed","spread","gravity","size","color");
            events=new ParticleEvents(Set.of(ParticleEvents.Trigger.Death),number(b.get("count"),"count").getAsBigDecimal().intValueExact(),
                num(b,"lifetime"),0,num(b,"speed")*scale,num(b,"spread")*scale,num(b,"gravity")*scale,num(b,"size")*scale,color(b,"color"));
        }
        var physics=new ParticlePhysics(space.vector(o,"velocity"),space.vector(o,"acceleration"),List.of(),collision,
            color(o,"startColor"),color(o,"endColor"),num(o,"endScale"),false);
        return new EmitterSettings(ParticleSimulation.slots(rate,life),number(o.get("seed"),"seed").getAsBigDecimal().intValueExact(),
            life,num(o,"radius")*scale,0,num(o,"spread")*scale,0,num(o,"drag"),0,num(o,"size")*scale,num(o,"spin"),
            physics,NiagaraVm.EMPTY,events,null,rate);
    }
}
