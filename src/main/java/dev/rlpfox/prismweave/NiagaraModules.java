package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.io.*;
import java.util.*;
import static dev.rlpfox.prismweave.ParticlePhysics.*;

/** Lower one fixed-lifetime, continuous, local-space Niagara stack to GPU emitter settings. */
public final class NiagaraModules {
    private NiagaraModules() {}
    public static EmitterSettings convert(Reader reader) throws IOException {
        try { return compile(JsonParser.parseReader(reader).getAsJsonObject()); }
        catch (RuntimeException e) { throw new IOException("Niagara 模块转换失败：" + e.getMessage(), e); }
    }
    private static void only(JsonObject o, String... allowed) {
        var names = Set.of(allowed);
        for (String name : o.keySet()) if (!names.contains(name)) throw new IllegalArgumentException("未知输入 " + name);
    }
    private static JsonPrimitive number(JsonElement value, String name) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() || !Float.isFinite(value.getAsFloat()))
            throw new IllegalArgumentException(name + " 需要有限数值，不支持动态脚本");
        return value.getAsJsonPrimitive();
    }
    private static float num(JsonObject o, String name) { return number(o.get(name),name).getAsFloat(); }
    private static float optional(JsonObject o, String name, float fallback) { return o.has(name) ? num(o,name) : fallback; }
    private static boolean flag(JsonObject o, String name, boolean fallback) {
        if (!o.has(name)) return fallback;
        if (!o.get(name).isJsonPrimitive() || !o.getAsJsonPrimitive(name).isBoolean()) throw new IllegalArgumentException(name + " 需要布尔值");
        return o.get(name).getAsBoolean();
    }
    private static float[] array(JsonObject o, String name, int count) {
        if (!o.has(name) || !o.get(name).isJsonArray() || o.getAsJsonArray(name).size() != count)
            throw new IllegalArgumentException(name + " 需要 " + count + " 个分量");
        var a = o.getAsJsonArray(name);
        var out = new float[count];
        for (int i = 0; i < count; ++i) out[i] = number(a.get(i),name).getAsFloat();
        return out;
    }
    private static Vec vector(JsonObject o, String name) {
        var a = array(o,name,3);
        return new Vec(a[0],a[1],a[2]);
    }
    private static Color color(JsonObject o, String name) {
        var a = array(o,name,4);
        return new Color(a[0],a[1],a[2],a[3]);
    }
    private static Vec add(Vec a, Vec b) { return new Vec(a.x()+b.x(),a.y()+b.y(),a.z()+b.z()); }
    private enum Stage { EMITTER, SPAWN, FORCE, SOLVE, COLLISION, APPEARANCE }
    private enum Module {
        SpawnRate(Stage.EMITTER), InitializeParticle(Stage.SPAWN), ShapeLocation(Stage.SPAWN), AddVelocity(Stage.SPAWN),
        GravityForce(Stage.FORCE), Drag(Stage.FORCE), PointAttractionForce(Stage.FORCE),
        VortexForce(Stage.FORCE), WindForce(Stage.FORCE), SolveForcesAndVelocity(Stage.SOLVE),
        Collision(Stage.COLLISION), Color(Stage.APPEARANCE), ScaleSpriteSize(Stage.APPEARANCE),
        SpriteRotationRate(Stage.APPEARANCE);
        final Stage stage;
        Module(Stage stage) { this.stage = stage; }
        static Module parse(String label) {
            String key = label.replace(" ","").replace("_","");
            for (var m : values()) if (m.name().equalsIgnoreCase(key)) return m;
            throw new IllegalArgumentException("不支持的模块：" + label);
        }
    }
    private static ParticleEvents events(JsonObject p) {
        only(p,"Triggers","Count","Lifetime","MinSpeed","Speed","Spread","Gravity","SpriteSize","Color","QueueSize");
        var triggers = EnumSet.noneOf(ParticleEvents.Trigger.class);
        for (var value : p.getAsJsonArray("Triggers")) {
            if (!triggers.add(ParticleEvents.Trigger.valueOf(value.getAsString()))) throw new IllegalArgumentException("事件触发类型重复");
        }
        if (triggers.isEmpty()) throw new IllegalArgumentException("至少需要一种事件触发类型");
        return new ParticleEvents(triggers,number(p.get("Count"),"Count").getAsBigDecimal().intValueExact(),num(p,"Lifetime"),
            optional(p,"MinSpeed",30),optional(p,"Speed",100),optional(p,"Spread",50),optional(p,"Gravity",-395),
            num(p,"SpriteSize"),color(p,"Color"),p.has("QueueSize") ? number(p.get("QueueSize"),"QueueSize").getAsBigDecimal().intValueExact() : 1);
    }
    static EmitterSettings compile(JsonObject root) { return compile(root,0); }
    static EmitterSettings compile(JsonObject root,int sourceSlots) {
        only(root,"Format","Seed","Modules","Scripts","Events","PreviewRoute","MeshRenderer");
        MeshParticle mesh = null;
        if (root.has("MeshRenderer")) {
            var p = root.getAsJsonObject("MeshRenderer");
            only(p,"Model","Facing","Scale","Roll","Clip","Rate","Loop","RandomPhase");
            mesh = new MeshParticle(p.get("Model").getAsString(), p.has("Facing") ?
                MeshParticle.Facing.valueOf(p.get("Facing").getAsString()) : MeshParticle.Facing.Velocity,
                optional(p,"Scale",1),optional(p,"Roll",0),p.has("Clip") ? p.get("Clip").getAsString() : "",
                optional(p,"Rate",1),flag(p,"Loop",true),flag(p,"RandomPhase",false));
        }
        if (root.has("PreviewRoute") && (sourceSlots!=0 || !root.getAsJsonPrimitive("PreviewRoute").isString() ||
                !root.get("PreviewRoute").getAsString().matches("[a-z0-9_-]{1,64}")))
            throw new IllegalArgumentException("PreviewRoute 仅允许来源指定一个简单名称");
        if (!root.has("Format") || !root.get("Format").getAsString().equals("Prism.Niagara/1"))
            throw new IllegalArgumentException("需要 Format: Prism.Niagara/1");
        int seed = number(root.get("Seed"),"Seed").getAsBigDecimal().intValueExact();
        var modules = root.getAsJsonArray("Modules");
        if (modules == null || modules.size() > 64) throw new IllegalArgumentException("需要 Modules 数组，最多 64 个模块");
        var seen = EnumSet.noneOf(Module.class);
        var fields = new ArrayList<Field>();
        Stage stage = Stage.EMITTER;
        float rate = 0, lifetime = 0, radius = 0, speed = 0, spread = 0, drag = 0, size = 0, spin = 0, endSize = 1;
        boolean randomSpeed = false;
        var velocity = Vec.ZERO;
        var acceleration = Vec.ZERO;
        var collision = Collision.OFF;
        var start = new Color(1,1,1,1);
        var end = start;
        for (int i = 0; i < modules.size(); ++i) {
            String label = "";
            try {
                var entry = modules.get(i).getAsJsonObject();
                if (!flag(entry,"Enabled",true)) continue;
                only(entry,"Module","Inputs","Enabled");
                label = entry.get("Module").getAsString();
                var m = Module.parse(label);
                if (m.stage.ordinal() < stage.ordinal()) throw new IllegalArgumentException("顺序错误，不能放在 " + stage + " 之后");
                stage = m.stage;
                if (stage == Stage.SPAWN && m != Module.InitializeParticle && !seen.contains(Module.InitializeParticle))
                    throw new IllegalArgumentException("请先放 Initialize Particle");
                if (!seen.add(m) && stage != Stage.FORCE && m != Module.AddVelocity) throw new IllegalArgumentException("模块重复");
                var p = entry.has("Inputs") ? entry.getAsJsonObject("Inputs") : new JsonObject();
                switch (m) {
                    case SpawnRate -> {
                        only(p,"SpawnRate");
                        rate = num(p,"SpawnRate");
                        if (rate <= 0) throw new IllegalArgumentException("生成速率必须大于零");
                    }
                    case InitializeParticle -> {
                        only(p,"Lifetime","SpriteSize","Color");
                        lifetime = num(p,"Lifetime"); size = num(p,"SpriteSize");
                        if (p.has("Color")) start = end = color(p,"Color");
                    }
                    case ShapeLocation -> {
                        only(p,"Shape","Radius");
                        if (!"Disc".equals(p.get("Shape").getAsString())) throw new IllegalArgumentException("只支持 Disc 圆盘");
                        radius = num(p,"Radius");
                    }
                    case AddVelocity -> {
                        only(p,"Velocity","UpSpeed","RadialSpeed","RandomizeUpSpeed");
                        if (p.has("Velocity")) velocity = add(velocity,vector(p,"Velocity"));
                        speed += optional(p,"UpSpeed",0); spread += optional(p,"RadialSpeed",0);
                        randomSpeed |= flag(p,"RandomizeUpSpeed",false);
                    }
                    case GravityForce -> { only(p,"Gravity"); acceleration = add(acceleration,vector(p,"Gravity")); }
                    case Drag -> {
                        only(p,"Drag");
                        float d = num(p,"Drag");
                        if (d < 0) throw new IllegalArgumentException("阻力不能为负");
                        drag += d;
                    }
                    case PointAttractionForce, VortexForce, WindForce -> {
                        var kind = m == Module.PointAttractionForce ? Type.POINT : m == Module.WindForce ? Type.WIND : Type.VORTEX;
                        if (kind == Type.POINT) only(p,"Center","Radius","Strength","Falloff");
                        else only(p,"Center","Axis","Radius","Strength","Falloff");
                        if (fields.size() == MAX_FIELDS) throw new IllegalArgumentException("最多 8 个力场");
                        fields.add(new Field(kind, p.has("Center") ? vector(p,"Center") : Vec.ZERO,
                            kind == Type.POINT ? Vec.ZERO : vector(p,"Axis"), num(p,"Radius"), num(p,"Strength"), optional(p,"Falloff",1)));
                    }
                    case SolveForcesAndVelocity -> only(p);
                    case Collision -> {
                        only(p,"WorldBlocks","PlaneHeight","Radius","Restitution","Friction");
                        boolean blocks = flag(p,"WorldBlocks",true);
                        if (!blocks && !p.has("PlaneHeight")) throw new IllegalArgumentException("需要方块或平面");
                        collision = new Collision(blocks, p.has("PlaneHeight") ? num(p,"PlaneHeight") : null,
                            optional(p,"Radius",0), num(p,"Restitution"),num(p,"Friction"));
                    }
                    case Color -> { only(p,"Start","End"); start = color(p,"Start"); end = color(p,"End"); }
                    case ScaleSpriteSize -> { only(p,"EndScale"); endSize = num(p,"EndScale"); }
                    case SpriteRotationRate -> { only(p,"DegreesPerSecond"); spin = num(p,"DegreesPerSecond"); }
                }
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("第 " + (i+1) + " 个模块 " + label + "：" + e.getMessage(),e);
            }
        }
        if (sourceSlots>0 && seen.contains(Module.SpawnRate)) throw new IllegalArgumentException("接收器由事件触发，不能设置 Spawn Rate");
        if (sourceSlots==0 && !seen.contains(Module.SpawnRate)) throw new IllegalArgumentException("缺少启用的 Spawn Rate");
        for (var required : List.of(Module.InitializeParticle,Module.SolveForcesAndVelocity))
            if (!seen.contains(required)) throw new IllegalArgumentException("缺少启用的 " + required);
        int slots = sourceSlots>0 ? sourceSlots : ParticleSimulation.slots(rate,lifetime);
        var physics = new ParticlePhysics(velocity, acceleration, fields, collision, start, end, endSize, randomSpeed);
        var vm = root.has("Scripts") ? NiagaraVm.compile(root.getAsJsonObject("Scripts")) : NiagaraVm.EMPTY;
        var events = root.has("Events") ? events(root.getAsJsonObject("Events")) : ParticleEvents.OFF;
        return new EmitterSettings(slots,seed,lifetime,radius,speed,spread,0,drag,0,size,spin,physics,vm,events,mesh,rate);
    }
}
