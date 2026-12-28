package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.nio.ByteBuffer;
import java.util.*;

/** 按声明顺序编译标量节点。灯只能引用整帧一致的结果，材质还可以引用逐像素数据。 */
final class MaterialNodes {
    static final int LIMIT=16;
    static final MaterialNodes EMPTY=new MaterialNodes(List.of(),Map.of());
    // 与 glb_surface.fsh 的运行码对应；整帧结果上传时折叠成 0 号常量。
    private enum Op {
        phase(0,0), u(1,0), v(2,0), rim(3,0), metallic(4,0), roughness(5,0), time(11,0),
        // constant 引用逐像素值时按加零转发，不能把引用编码当成字面值。
        constant(6,1), add(6,2), multiply(7,2), mix(8,3), wave(9,1), saturate(10,1),
        abs(12,1), min(13,2), max(14,2), pow(15,2), fract(16,1), noise(17,2);
        final int code,arity;
        Op(int code,int arity) { this.code=code; this.arity=arity; }
    }
    // 输入常量限于 ±16；32 起为前序节点下标。输出端口 0 表示未连接。
    private record Node(Op op,float a,float b,float c,boolean spatial,boolean uv) {}
    private final List<Node> program;
    private final Map<String,Integer> names;
    private MaterialNodes(List<Node> program,Map<String,Integer> names) {
        this.program=List.copyOf(program); this.names=Map.copyOf(names);
    }
    int size() { return program.size(); }
    private static String text(JsonElement e,String path) {
        if(e==null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException(path+" 应为字符串");
        return e.getAsString();
    }
    boolean usesUV(int port) { return port>0 && program.get(port-1).uv; }
    static MaterialNodes read(JsonElement nodes,boolean stage2) {
        if(nodes==null) return EMPTY;
        if(!nodes.isJsonArray() || nodes.getAsJsonArray().isEmpty() || nodes.getAsJsonArray().size()>LIMIT)
            throw new IllegalArgumentException("nodes 需要 1～16 个节点");
        var program=new ArrayList<Node>();
        var names=new HashMap<String,Integer>();
        for(var entry:nodes.getAsJsonArray()) {
            String path="nodes["+program.size()+"]";
            var obj=LookRecipe.fields(entry,path,"id","op","args");
            var id=text(obj.get("id"),path+".id");
            if(!id.matches("[A-Za-z][A-Za-z0-9_]{0,31}") || names.containsKey(id))
                throw new IllegalArgumentException(path+" 节点名不合法或重复："+id);
            String key=text(obj.get("op"),path+".op");
            Op op;
            try { op=Op.valueOf(key); }
            catch(IllegalArgumentException bad) { throw new IllegalArgumentException(path+" 未知操作："+key); }
            var args=obj.get("args");
            if(args!=null && !args.isJsonArray() || (args==null?0:args.getAsJsonArray().size())!=op.arity)
                throw new IllegalArgumentException(path+" "+key+" 需要 "+op.arity+" 个输入");
            float[] input=new float[3];
            if(!stage2 && op.code>=11) throw new IllegalArgumentException(path+" "+key+" 需要 version 3");
            boolean uv=op==Op.u || op==Op.v;
            boolean spatial=op.code>=1 && op.code<=5 || op==Op.noise;
            for(int i=0;i<op.arity;i++) {
                String arg=path+".args["+i+"]";
                var value=args.getAsJsonArray().get(i);
                if(value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
                    input[i]=LookRecipe.number(value,arg,-16,16);
                } else {
                    var ref=text(value,arg);
                    var index=names.get(ref);
                    if(index==null) throw new IllegalArgumentException(arg+" 只能引用前面的节点："+ref);
                    input[i]=32+index;
                    spatial|=program.get(index).spatial;
                    uv|=program.get(index).uv;
                }
            }
            names.put(id,program.size());
            program.add(new Node(op,input[0],input[1],input[2],spatial,uv));
        }
        return new MaterialNodes(program,names);
    }
    int port(JsonObject obj,String path,String key,boolean lamp) {
        if(!obj.has(key)) return 0;
        String ref=text(obj.get(key),path+"."+key);
        var index=names.get(ref);
        if(index==null) throw new IllegalArgumentException(path+"."+key+" 未找到节点："+ref);
        if(lamp && program.get(index).spatial) throw new IllegalArgumentException(path+" 灯光不能引用逐像素节点："+ref);
        return index+1;
    }
    private static float arg(float input,float[] values) { return input<32?input:values[(int)input-32]; }
    void evaluate(float phase,float[] values) { evaluate(phase,phase,values); }
    void evaluate(float phase,float time,float[] values) {
        for(int i=0;i<size();i++) {
            var n=program.get(i);
            if(n.spatial) continue;
            float a=arg(n.a,values),b=arg(n.b,values),c=arg(n.c,values);
            float v=switch(n.op) {
                case phase -> phase;
                case time -> time;
                case constant -> a;
                case add -> a+b;
                case multiply -> a*b;
                case mix -> a+(b-a)*Math.clamp(c,0,1);
                case wave -> (float)(0.5-0.5*Math.cos(2*Math.PI*a));
                case saturate -> Math.clamp(a,0,1);
                case abs -> Math.abs(a);
                case min -> Math.min(a,b);
                case max -> Math.max(a,b);
                case pow -> (float)Math.pow(Math.max(0,a),Math.clamp(b,0.01f,8f));
                case fract -> a-(float)Math.floor(a);
                default -> throw new IllegalStateException("不能在整帧计算像素输入");
            };
            values[i]=Math.clamp(v,-256,256);
        }
    }
    void pack(ByteBuffer dst,int count,float[] values) {
        for(int i=0;i<count;i++) {
            var n=program.get(i);
            if(n.spatial) dst.putFloat(n.op.code).putFloat(n.a).putFloat(n.b).putFloat(n.c);
            else dst.putFloat(0).putFloat(values[i]).putLong(0);
        }
        for(int i=count;i<LIMIT;i++) dst.putLong(0).putLong(0);
    }
}
