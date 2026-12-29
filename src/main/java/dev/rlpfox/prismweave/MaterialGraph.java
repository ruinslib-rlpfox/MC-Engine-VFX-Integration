package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.nio.ByteBuffer;
import java.util.*;

/** Compile reachable expressions once, not once per frame. Opcodes match niagara.fsh. */
final class MaterialGraph {
    static final int LIMIT = 32, BYTES = 16 + LIMIT * 32;
    private enum Op {
        Constant(0), ParticleColor(0), Time(0), TextureCoordinate(0), Sprite(0), ParticleRelativeTime(0),
        Add(2), Subtract(2), Multiply(2), Divide(2), Min(2), Max(2), LinearInterpolate(3),
        OneMinus(1), Saturate(1), Abs(1), Frac(1), Sine(1), Power(2), DotProduct(2),
        R(1), G(1), B(1), A(1), TextureSample(1), DepthFade(1), ScalarParameter(0), VectorParameter(0), ParticleEventType(0),
        // 29–38：双引擎公共子集，39–45：工作台材质串联。
        Panner(3), Noise(2), Fresnel(2), SmoothStep(3), Step(2), SinRadians(1), CosRadians(1),
        Distort(3), DefaultLight(0), DefaultAlpha(0), Surface(2), Flow(2), RimGlow(2), Dissolve(2), Glass(2), TilingAndOffset(3), RotateUV(3), Length2(1), Normalize2(1), Diamond(1), Palette(0), Greater(2), BiasScale(3), Atan2(2), Floor(1), Fmod(2), Append2(2), Distance2(2), Sqrt(1), Round(1);
        final int arity;
        Op(int arity) { this.arity = arity; }
    }
    private record Expr(Op op, List<Expr> args, float[] literal) {}
    private record Definition(Map<String,JsonObject> nodes, Set<String> inputs, JsonObject outputs) {
        static Definition read(JsonObject graph, boolean function) {
            var list = graph.getAsJsonArray("Nodes");
            if (list == null || list.size() > 128) throw new IllegalArgumentException("每张图需要 Nodes 数组，最多 128 个节点");
            var nodes = new HashMap<String,JsonObject>();
            var inputs = new HashSet<String>();
            for (var element : list) {
                var node = element.getAsJsonObject();
                String id = node.get("Id").getAsString();
                if (id.isBlank() || nodes.putIfAbsent(id,node) != null) throw new IllegalArgumentException("空或重复节点：" + id);
                if (function && type(node).equals("FunctionInput")) {
                    String name = node.get("Name").getAsString();
                    if (name.isBlank() || !inputs.add(name)) throw new IllegalArgumentException("空或重复函数输入：" + name);
                }
            }
            var outputs = graph.getAsJsonObject("Outputs");
            if (outputs == null || outputs.size() == 0 || outputs.keySet().stream().anyMatch(String::isBlank))
                throw new IllegalArgumentException("缺少命名输出 Outputs");
            return new Definition(nodes,inputs,outputs);
        }
    }
    private record Call(String name, JsonObject arguments) {}
    private static final class Scope {
        final Definition definition;
        final Map<String,Expr> bindings;
        final Map<String,Expr> compiled = new HashMap<>();
        final Set<String> visiting = new HashSet<>();
        final Map<Call,Scope> calls = new HashMap<>();
        Scope(Definition definition, Map<String,Expr> bindings) {
            this.definition = definition;
            this.bindings = bindings;
        }
    }
    private final Map<String,Definition> functions = new HashMap<>();
    private final Set<String> stack = new LinkedHashSet<>();
    private int depth, expanded;
    private static String type(JsonObject node) {
        return node.get("Op").getAsString().replaceFirst("^MaterialExpression", "");
    }
    private final Map<Expr,Integer> registers = new IdentityHashMap<>();
    private final Map<String,JsonElement> scalars, vectors;
    private final Set<String> usedScalars = new HashSet<>(), usedVectors = new HashSet<>();
    private final boolean textured;
    private final List<float[]> code = new ArrayList<>();
    private final int color, opacity, baseColor;
    int baseColorRegister() { return baseColor; }

    MaterialGraph(JsonObject graph, Map<String,JsonElement> scalars, Map<String,JsonElement> vectors, boolean textured) {
        this.scalars = scalars;
        this.vectors = vectors;
        this.textured = textured;
        if (graph == null) { color = opacity = baseColor = 0; return; }
        if (graph.has("Functions")) {
            var library = graph.getAsJsonObject("Functions");
            if (library.size() > 32) throw new IllegalArgumentException("最多定义 32 个材质函数");
            for (String name : library.keySet()) {
                if (name.isBlank()) throw new IllegalArgumentException("函数名不能为空");
                functions.put(name,Definition.read(library.getAsJsonObject(name),true));
            }
        }
        var root = new Scope(Definition.read(graph,false),Map.of());
        var outputs = root.definition.outputs;
        for (String pin : outputs.keySet()) if (!pin.equals("EmissiveColor") && !pin.equals("Opacity") && !pin.equals("BaseColor"))
            throw new IllegalArgumentException("不支持的材质输出：" + pin);
        color = outputs.has("EmissiveColor") ? emit(resolve(root,outputs.get("EmissiveColor").getAsString())) : 0;
        opacity = outputs.has("Opacity") ? emit(resolve(root,outputs.get("Opacity").getAsString())) : 0;
        baseColor = outputs.has("BaseColor") ? emit(resolve(root,outputs.get("BaseColor").getAsString())) : 0;
        usedScalars.forEach(scalars::remove);
        usedVectors.forEach(vectors::remove);
        functions.clear(); registers.clear();
    }
    private Expr call(Scope parent, JsonObject node) {
        String name = node.get("Function").getAsString();
        var def = functions.get(name);
        if (def == null) throw new IllegalArgumentException("找不到材质函数：" + name);
        String output = node.has("Output") ? node.get("Output").getAsString() : "Result";
        if (!def.outputs.has(output)) throw new IllegalArgumentException(name + " 没有输出 " + output);
        var pins = node.has("Inputs") ? node.getAsJsonObject("Inputs") : new JsonObject();
        var key = new Call(name,pins);
        var local = parent.calls.get(key);
        if (local == null) {
            var bindings = new HashMap<String,Expr>();
            for (String pin : pins.keySet()) {
                if (!def.inputs.contains(pin)) throw new IllegalArgumentException(name + " 没有输入 " + pin);
                bindings.put(pin,resolve(parent,pins.get(pin).getAsString()));
            }
            local = new Scope(def,bindings);
            parent.calls.put(key,local);
        }
        if (stack.size() >= 16 || !stack.add(name)) throw new IllegalArgumentException("递归调用或超过 16 层：" + name);
        try { return resolve(local,def.outputs.get(output).getAsString()); }
        finally { stack.remove(name); }
    }
    private Expr resolve(Scope scope, String id) {
        if (scope.compiled.containsKey(id)) return scope.compiled.get(id);
        var node = scope.definition.nodes.get(id);
        if (node == null) throw new IllegalArgumentException("找不到节点：" + id);
        if (!scope.visiting.add(id)) throw new IllegalArgumentException("节点循环引用：" + id);
        try {
            if (++depth > 128 || ++expanded > 1024) throw new IllegalArgumentException("材质展开超过深度或节点预算");
            String type = type(node);
            Expr expr;
            if (type.equals("FunctionCall") || type.equals("MaterialFunctionCall")) expr = call(scope,node);
            else if (type.equals("FunctionInput")) {
                String name = node.get("Name").getAsString();
                if (stack.isEmpty()) throw new IllegalArgumentException("函数输入只能用于函数体");
                expr = scope.bindings.get(name);
                if (expr == null) {
                    if (!node.has("Default")) throw new IllegalArgumentException("缺少函数输入：" + name);
                    expr = new Expr(Op.Constant,List.of(),constant(node.get("Default")));
                }
            } else if (type.equals("FunctionOutput")) expr = resolve(scope,node.get("Input").getAsString());
            else expr = operation(scope,node,type);
            scope.compiled.put(id,expr);
            return expr;
        } catch (RuntimeException e) {
            if (e instanceof GraphError ge) throw ge;
            throw new GraphError("节点 " + String.join("/",stack) + "/" + id + "：" + e.getMessage(), e);
        } finally {
            scope.visiting.remove(id);
            depth--;
        }
    }
    private Expr operation(Scope scope, JsonObject node, String type) {
        Op op = Op.valueOf(type.equals("Lerp") ? "LinearInterpolate" : type);
        var inputs = node.has("Inputs") ? node.getAsJsonArray("Inputs") : new JsonArray();
        if (inputs.size() != op.arity) throw new IllegalArgumentException(op + " 需要 " + op.arity + " 个输入");
        var args = new ArrayList<Expr>();
        for (var pin : inputs) args.add(resolve(scope,pin.getAsString()));
        float[] literal = null;
        if (op == Op.Constant) literal = constant(node.get("Value"));
        if (op == Op.ScalarParameter || op == Op.VectorParameter) {
            String name = UeMaterial.key(node.get("Name").getAsString());
            var params = op == Op.ScalarParameter ? scalars : vectors;
            var value = params.getOrDefault(name, node.get("Default"));
            if (value == null) throw new IllegalArgumentException("缺少参数：" + name);
            if (op == Op.ScalarParameter && !value.isJsonPrimitive() || op == Op.VectorParameter && value.isJsonPrimitive())
                throw new IllegalArgumentException("参数类型不匹配：" + name);
            literal = constant(value);
            (op == Op.ScalarParameter ? usedScalars : usedVectors).add(name);
        }
        if (op == Op.TextureSample && !textured) throw new IllegalArgumentException("TextureSample 需要绑定贴图");
        if (op.arity > 0 && op.ordinal()<Op.TextureSample.ordinal() && args.stream().allMatch(e -> e.literal != null))
            literal = fold(op, args);
        return literal == null ? new Expr(op, args, null) : new Expr(Op.Constant, List.of(), literal);
    }
    private static final class GraphError extends IllegalArgumentException {
        GraphError(String message, Throwable cause) { super(message, cause); }
    }
    private static float number(JsonElement v) {
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber() || !(Math.abs(v.getAsFloat()) <= 65504))
            throw new IllegalArgumentException("常量必须是 -65504 到 65504 的数值");
        return v.getAsFloat();
    }
    private static float[] constant(JsonElement v) {
        if (v == null) throw new IllegalArgumentException("缺少 Value");
        if (v.isJsonObject()) {
            var c = v.getAsJsonObject();
            return new float[]{number(c.get("R")), number(c.get("G")), number(c.get("B")), c.has("A") ? number(c.get("A")) : 1};
        }
        if (v.isJsonArray()) {
            var a = v.getAsJsonArray();
            if (a.size() < 2 || a.size() > 4) throw new IllegalArgumentException("向量需要 2 至 4 个分量");
            float[] out = {0,0,0,1};
            for (int i = 0; i < a.size(); ++i) out[i] = number(a.get(i));
            return out;
        }
        float x = number(v);
        return new float[]{x,x,x,x};
    }
    private static float[] fold(Op op, List<Expr> args) {
        var a = args.get(0).literal;
        var b = args.size() > 1 ? args.get(1).literal : a;
        var out = new float[4];
        for (int i = 0; i < 4; i++) {
            float x = a[i], y = b[i];
            float value = switch (op) {
                case Add -> x + y; case Subtract -> x - y; case Multiply -> x * y;
                case Divide -> Math.abs(y) < 1e-6f ? 0 : x / y;
                case Min -> Math.min(x,y); case Max -> Math.max(x,y);
                case LinearInterpolate -> x + (y-x) * args.get(2).literal[i];
                case OneMinus -> 1-x; case Saturate -> Math.clamp(x,0,1); case Abs -> Math.abs(x);
                case Frac -> x - (float)Math.floor(x); case Sine -> (float)Math.sin(x * 2 * Math.PI);
                case Power -> (float)Math.pow(Math.max(1e-6f,x), Math.clamp(y,-4,16));
                case DotProduct -> a[0]*b[0] + a[1]*b[1] + a[2]*b[2];
                case R, G, B, A -> a[op.ordinal() - Op.R.ordinal()];
                default -> throw new IllegalArgumentException(op.name());
            };
            out[i] = Math.clamp(value,-65504,65504);
        }
        return out;
    }
    private int emit(Expr expr) {
        if (registers.containsKey(expr)) return registers.get(expr);
        float[] instruction = new float[8];
        instruction[0] = expr.op.ordinal();
        for (int i = 0; i < expr.args.size(); ++i) instruction[1+i] = emit(expr.args.get(i));
        if (expr.literal != null) System.arraycopy(expr.literal,0,instruction,4,4);
        if (code.size() >= LIMIT) throw new IllegalArgumentException("常量折叠后最多支持 32 条材质指令");
        code.add(instruction);
        registers.put(expr,code.size());
        return code.size();
    }
    int size() { return code.size(); }
    void write(ByteBuffer target) {write(target,null,0);}
    void write(ByteBuffer target,FxTimeline.Track track,int frame) {
        target.putFloat(code.size()).putFloat(color).putFloat(opacity).putFloat(0);
        for (var instruction : code) {
            for (float v : instruction) target.putFloat(v);
            // 滤镜没有字面值，复用其空闲分量。只写本帧副本，不改共享编译结果。
            if(track!=null&&instruction[0]>=Op.Flow.ordinal()&&instruction[0]<=Op.Glass.ordinal()){
                FxTimeline.Channel channel=switch((int)instruction[0]-Op.Flow.ordinal()){
                    case 0->FxTimeline.Channel.FLOW;case 1->FxTimeline.Channel.RIM;case 2->FxTimeline.Channel.DISSOLVE;default->FxTimeline.Channel.GLASS;
                };
                target.putFloat(target.position()-16,track.sample(channel,frame)-1);
            }
        }
        target.position(target.position() + (LIMIT - code.size()) * 32);
    }
}
