package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.nio.ByteBuffer;
import java.util.*;

/** Straight-line three-component register programs. Inputs and results use UE axes and centimetres. */
public final class NiagaraVm {
    public static final int LIMIT = 16;
    public static final int BYTES = 16 + 3 * LIMIT * 32;
    private enum Stage { Spawn, Update, Event }
    // Stable order shared with gpu_simulate.fsh. Stage outputs select a local register.
    private enum Op {
        Constant(0), Position(0), Velocity(0), Age(0), NormalizedAge(0), DeltaTime(0), Random(0),
        Add(2), Subtract(2), Multiply(2), Divide(2), Min(2), Max(2), Dot(2), Normalize(1),
        Sine(1), Saturate(1), Lerp(3), Length(1), Less(2), Select(3), Normal(0), EventType(0), Slot(0), Generation(0),
        X(1), Y(1), Z(1), Compose(3), Mad(3), Negate(1), Abs(1);
        final int arity;
        Op(int arity) { this.arity = arity; }
    }
    private record Instruction(Op op, int a, int b, int c, float x, float y, float z) {
        void write(ByteBuffer buf) {
            buf.putFloat(op.ordinal()).putFloat(a).putFloat(b).putFloat(c);
            buf.putFloat(x).putFloat(y).putFloat(z).putFloat(0);
        }
    }
    private record Program(List<Instruction> code, int output) {
        static final Program EMPTY = new Program(List.of(),0);
        void write(ByteBuffer buf) {
            for (var instruction : code) instruction.write(buf);
            buf.position(buf.position() + (LIMIT-code.size())*32);
        }
    }
    public static final NiagaraVm EMPTY = new NiagaraVm(Program.EMPTY,Program.EMPTY,Program.EMPTY);
    private final Program spawn, update, event;
    private NiagaraVm(Program spawn, Program update, Program event) {
        this.spawn = spawn; this.update = update; this.event = event;
    }
    @Override public boolean equals(Object other) {
        return other instanceof NiagaraVm vm && spawn.equals(vm.spawn) && update.equals(vm.update) && event.equals(vm.event);
    }
    @Override public int hashCode() { return Objects.hash(spawn,update,event); }
    public int instructionCount() { return spawn.code.size()+update.code.size()+event.code.size(); }
    public boolean hasEvent() { return !event.code.isEmpty(); }
    public void write(ByteBuffer buf) {
        // Each header packs count and output: count * 16 + zero-based output register.
        for (var program : List.of(spawn,update,event)) buf.putFloat(program.code.size()*LIMIT+program.output);
        buf.putFloat(0);
        spawn.write(buf); update.write(buf); event.write(buf);
    }
    private static void only(JsonObject obj, String... allowed) {
        var names = Set.of(allowed);
        for (String name : obj.keySet()) if (!names.contains(name)) throw new IllegalArgumentException("未知脚本字段：" + name);
    }
    public static NiagaraVm compile(JsonObject scripts) {
        only(scripts,"Spawn","Update","Event");
        return new NiagaraVm(program(scripts,Stage.Spawn),program(scripts,Stage.Update),program(scripts,Stage.Event));
    }
    private static String name(JsonElement value) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() || value.getAsString().isBlank())
            throw new IllegalArgumentException("需要非空名称");
        return value.getAsString();
    }
    private static int register(Map<String,Integer> registers, JsonElement value) {
        String id = name(value);
        Integer index = registers.get(id);
        if (index == null) throw new IllegalArgumentException("寄存器尚未赋值：" + id);
        return index;
    }
    private static float component(JsonElement value) {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() || !(Math.abs(value.getAsFloat()) <= 1000000))
            throw new IllegalArgumentException("常量应在正负一百万以内");
        return value.getAsFloat();
    }
    private static Program program(JsonObject scripts, Stage stage) {
        if (!scripts.has(stage.name())) return Program.EMPTY;
        var code = new ArrayList<Instruction>();
        var registers = new HashMap<String,Integer>();
        try {
            var script = scripts.getAsJsonObject(stage.name());
            String output = switch (stage) {
                case Spawn -> "Velocity"; case Update -> "Acceleration"; case Event -> "LaunchVelocity";
            };
            if (script.has("Bytecode")) {
                only(script,"Bytecode");
                script = NiagaraBytecode.convert(script.getAsJsonObject("Bytecode"),output);
            }
            only(script,"Code",output);
            var lines = script.getAsJsonArray("Code");
            if (lines == null || lines.isEmpty() || lines.size() > LIMIT) throw new IllegalArgumentException("每段需要 1–16 条指令");
            for (var line : lines) {
                var node = line.getAsJsonObject();
                String id = name(node.get("Id"));
                var op = Op.valueOf(name(node.get("Op")));
                if ((op == Op.Normal || op == Op.EventType) && stage != Stage.Event)
                    throw new IllegalArgumentException(op + " 只能用于 Event");
                if (registers.containsKey(id)) throw new IllegalArgumentException("寄存器重名：" + id);
                int[] args = new int[3];
                float[] literal = new float[3];
                if (op == Op.Constant) {
                    only(node,"Id","Op","Value");
                    var v = node.get("Value");
                    if (v == null || v.isJsonArray() && v.getAsJsonArray().size() != 3)
                        throw new IllegalArgumentException("常量需要一个数字或三分量向量");
                    for (int i=0; i<3; ++i) literal[i] = component(v.isJsonArray() ? v.getAsJsonArray().get(i) : v);
                } else {
                    only(node,"Id","Op","Inputs");
                    var pins = node.has("Inputs") ? node.getAsJsonArray("Inputs") : new JsonArray();
                    if (pins.size() != op.arity) throw new IllegalArgumentException(op + " 需要 " + op.arity + " 个输入");
                    for (int i=0; i<op.arity; ++i) args[i] = register(registers,pins.get(i));
                }
                registers.put(id,code.size());
                code.add(new Instruction(op,args[0],args[1],args[2],literal[0],literal[1],literal[2]));
            }
            return new Program(List.copyOf(code),register(registers,script.get(output)));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("脚本 " + stage + "，已编译 " + code.size() + " 条：" + e.getMessage(),e);
        }
    }
}
