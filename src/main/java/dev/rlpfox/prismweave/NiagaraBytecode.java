package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.nio.*;
import java.util.*;

/** Decode a bounded, unoptimized scalar VectorVM arithmetic slice, not a serialized UE asset.
 * Register numbers are mutable in the input. Snapshot each write into a fresh VM instruction.
 * Legacy raw streams use the fixed arithmetic prefix; Math/1 accepts a custom opcode table. */
public final class NiagaraBytecode {
    private NiagaraBytecode() {}
    private enum MathOp {
        add("Add",2), sub("Subtract",2), mul("Multiply",2), div("Divide",2), mad("Mad",3),
        lerp("Lerp",3), min("Min",2), max("Max",2), neg("Negate",1), abs("Abs",1);
        final String op; final int arity;
        MathOp(String op,int arity) { this.op=op; this.arity=arity; }
    }
    private static final Set<String> SCALARS = Set.of("Age","NormalizedAge","DeltaTime","Slot","Generation","EventType");
    private static final Set<String> VECTORS = Set.of("Velocity","Position","Normal");
    private static final class Decoder {
        final JsonArray code = new JsonArray();
        final Map<Integer,String> registers = new HashMap<>();
        final Map<String,String> inputs = new HashMap<>();
        final Map<Integer,String> constants = new HashMap<>();
        final Map<Integer,MathOp> ops = new HashMap<>();
        final JsonArray pool;
        int pc;
        final ByteBuffer rawConstants;
        Decoder(JsonObject bindings, ByteBuffer constants) {
            pool = null;
            rawConstants = constants;
            ops.putAll(Map.of(1,MathOp.add,2,MathOp.sub,3,MathOp.mul,4,MathOp.div,5,MathOp.mad,6,MathOp.lerp));
            bind(bindings);
        }
        Decoder(JsonObject block) {
            rawConstants = null;
            if (!block.keySet().equals(Set.of("Format","Hex","Endian","Opcodes","Inputs","Constants","Output")) ||
                !"VectorVM.Math/1".equals(block.get("Format").getAsString()))
                throw new IllegalArgumentException("需要 VectorVM.Math/1 或 VectorVM.Legacy/1");
            pool = block.getAsJsonArray("Constants");
            if (pool.size()>16384) throw new IllegalArgumentException("常量表过大");
            for (var v : pool) if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber() || !(Math.abs(v.getAsFloat())<=1000000))
                throw new IllegalArgumentException("需要正负一百万以内的浮点常量");
            for (var e : block.getAsJsonObject("Opcodes").entrySet()) {
                int id = Integer.parseInt(e.getKey());
                if (id<=0 || id>255 || ops.put(id,MathOp.valueOf(e.getValue().getAsString()))!=null)
                    throw new IllegalArgumentException("操作码非法或重复：" + id);
            }
            bind(block.getAsJsonObject("Inputs"));
        }
        void bind(JsonObject bindings) {
            for (var e : bindings.entrySet()) {
                int id = Integer.parseInt(e.getKey());
                if (id<0 || id>65535 || registers.put(id,input(e.getValue().getAsString()))!=null)
                    throw new IllegalArgumentException("输入寄存器非法或重复："+id);
            }
        }
        String input(String name) {
            if (VECTORS.contains(name)) throw new IllegalArgumentException("向量需要指定分量：" + name);
            if (inputs.containsKey(name)) return inputs.get(name);
            String id;
            if (SCALARS.contains(name)) id = emit(name);
            else {
                String[] part = name.split("\\.",-1);
                if (part.length!=2 || !VECTORS.contains(part[0]) || !part[1].matches("[XYZ]"))
                    throw new IllegalArgumentException("未知标量输入："+name);
                id = emit(part[1],inputs.computeIfAbsent(part[0],key -> emit(key)));
            }
            inputs.put(name,id);
            return id;
        }
        String emit(String op,String... args) {
            if (code.size()>=NiagaraVm.LIMIT) throw new IllegalArgumentException("转换后超过 16 条指令");
            var node = new JsonObject();
            String id = "v"+code.size();
            node.addProperty("Id",id); node.addProperty("Op",op);
            var pins = new JsonArray();
            for (String arg : args) pins.add(arg);
            if (args.length!=0) node.add("Inputs",pins);
            code.add(node);
            return id;
        }
        String reg(int id) {
            if (!registers.containsKey(id)) throw new IllegalArgumentException("读取未赋值寄存器 r"+id);
            return registers.get(id);
        }
        String constant(int offset) {
            int size = rawConstants == null ? pool.size()*4 : rawConstants.remaining();
            if (offset%4!=0 || offset+4>size) throw new IllegalArgumentException("常量字节偏移无效："+offset);
            return constants.computeIfAbsent(offset, key -> {
                float value = rawConstants == null ? pool.get(key/4).getAsFloat() : rawConstants.getFloat(key);
                if (!(Math.abs(value)<=1000000)) throw new IllegalArgumentException("常量超出范围："+key);
                String id = emit("Constant");
                code.get(code.size()-1).getAsJsonObject().addProperty("Value",value);
                return id;
            });
        }
        JsonObject lower(ByteBuffer bytes, JsonArray outputs, String pin) {
            while (true) {
                pc = bytes.position();
                if (!bytes.hasRemaining()) throw new IllegalArgumentException("缺少结束指令 00");
                int opcode = Byte.toUnsignedInt(bytes.get());
                if (opcode==0) break;
                var op = ops.get(opcode);
                if (op==null) throw new IllegalArgumentException("未支持的操作码："+opcode);
                if (bytes.remaining()<1+2*(op.arity+1)) throw new IllegalArgumentException("指令被截断");
                int mask = Byte.toUnsignedInt(bytes.get());
                if ((mask>>op.arity)!=0) throw new IllegalArgumentException("操作数掩码越界");
                String[] args = new String[op.arity];
                for (int i=0;i<args.length;i++) {
                    int operand = Short.toUnsignedInt(bytes.getShort());
                    args[i] = (mask & (1<<i))==0 ? reg(operand) : constant(operand);
                }
                registers.put(Short.toUnsignedInt(bytes.getShort()),emit(op.op,args));
            }
            if (bytes.hasRemaining()) throw new IllegalArgumentException("结束后仍有字节");
            if (outputs.size()!=3) throw new IllegalArgumentException("Output 需要三个寄存器编号");
            String[] result = new String[3];
            for (int i=0;i<3;i++) {
                var v = outputs.get(i).getAsJsonPrimitive();
                if (!v.isNumber()) throw new IllegalArgumentException("输出寄存器编号须为整数");
                result[i] = reg(v.getAsBigDecimal().intValueExact());
            }
            var script = new JsonObject();
            script.addProperty(pin,emit("Compose",result)); script.add("Code",code);
            return script;
        }
    }
    /** Consume only the remaining slices. The caller keeps ownership and buffer positions. */
    public static JsonObject decodeLegacy(ByteBuffer stream, ByteBuffer constants, ByteOrder order,
                                          JsonObject inputs, JsonArray outputs, String outputPin) {
        if (stream.remaining()>2048 || constants.remaining()>65536 || constants.remaining()%4!=0)
            throw new IllegalArgumentException("原始指令最多 2048 字节，常量最多 65536 字节且须四字节对齐");
        Objects.requireNonNull(order);
        var d = new Decoder(inputs, constants.slice().order(order));
        return translate(d,stream.slice().order(order),outputs,outputPin);
    }
    private static ByteBuffer binary(JsonObject block,String key,int limit) {
        var value = block.getAsJsonPrimitive(key);
        if (!value.isString() || value.getAsString().length()>4*((limit+2)/3))
            throw new IllegalArgumentException(key+" 需要长度受限的 Base64 字符串");
        return ByteBuffer.wrap(Base64.getDecoder().decode(value.getAsString()));
    }
    public static JsonObject convert(JsonObject block,String outputPin) {
        boolean legacy = block.has("Format") && "VectorVM.Legacy/1".equals(block.get("Format").getAsString());
        if (legacy && !block.keySet().equals(Set.of("Format","Stream","Endian","Inputs","ConstantData","Output")))
            throw new IllegalArgumentException("VectorVM.Legacy/1 需要 Stream、Endian、Inputs、ConstantData 和 Output");
        ByteOrder order = switch(block.get("Endian").getAsString()) {
            case "LE" -> ByteOrder.LITTLE_ENDIAN; case "BE" -> ByteOrder.BIG_ENDIAN;
            default -> throw new IllegalArgumentException("Endian 需要 LE 或 BE");
        };
        if (legacy) return decodeLegacy(binary(block,"Stream",2048),binary(block,"ConstantData",65536),order,
            block.getAsJsonObject("Inputs"),block.getAsJsonArray("Output"),outputPin);
        var d = new Decoder(block);
        var hex = block.getAsJsonPrimitive("Hex");
        if (!hex.isString() || hex.getAsString().length()>4096) throw new IllegalArgumentException("Hex 最多 4096 字符");
        var bytes = ByteBuffer.wrap(HexFormat.of().parseHex(hex.getAsString().replaceAll("\\s+","")));
        return translate(d,bytes.order(order),block.getAsJsonArray("Output"),outputPin);
    }
    private static JsonObject translate(Decoder d,ByteBuffer bytes,JsonArray outputs,String outputPin) {
        try { return d.lower(bytes,outputs,outputPin); }
        catch (RuntimeException e) {
            throw new IllegalArgumentException("VectorVM 字节偏移 " + d.pc + "：" + e.getMessage(),e);
        }
    }
}
