package dev.rlpfox.prismweave;

import com.google.gson.*;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 保留原 GLB 的网格、贴图和数据索引，在二进制块后追加当前动作的采样结果。 */
final class ClipWriter {
    private final JsonObject doc;
    private final ByteBuffer source;
    private final JsonArray animations=new JsonArray();
    private JsonArray channels,samplers;
    private final List<ByteBuffer> chunks=new ArrayList<>();
    private final Map<Integer,Map<String,ByteBuffer>> tracks=new TreeMap<>();
    private int count,input,size,keys;
    private static int aligned(int n) { return (n+3)&~3; }
    ClipWriter(JsonObject root,ByteBuffer bin) {
        doc=root; source=bin.duplicate(); size=aligned(bin.limit()); root.add("animations",animations);
    }
    void begin(String name,float seconds,int intervals) {
        tracks.clear(); count=intervals+1;
        channels=new JsonArray(); samplers=new JsonArray();
        var animation=new JsonObject(); animation.addProperty("name",name);
        animation.add("channels",channels); animation.add("samplers",samplers);
        animations.add(animation);
        var times=allocate(1,"SCALAR");
        float last=-1;
        for(int i=0;i<count;i++) {
            float time=(float)(seconds*((double)i/intervals));
            if(time<=last) throw new IllegalArgumentException("动作时间间隔太短");
            times.putFloat(time); last=time;
        }
        input=doc.getAsJsonArray("accessors").size()-1;
        var accessor=doc.getAsJsonArray("accessors").get(input).getAsJsonObject();
        var min=new JsonArray(); min.add(0); var max=new JsonArray(); max.add(seconds);
        accessor.add("min",min); accessor.add("max",max);
    }
    private ByteBuffer allocate(int components,String type) {
        int bytes=count*components*4;
        if(size+bytes>GlbAsset.MAX_BYTES) throw new IllegalArgumentException("导出超过 32 MiB");
        var views=doc.getAsJsonArray("bufferViews");
        var view=new JsonObject(); view.addProperty("buffer",0); view.addProperty("byteOffset",size);
        view.addProperty("byteLength",bytes); views.add(view); size+=bytes;
        var a=new JsonObject(); a.addProperty("bufferView",views.size()-1); a.addProperty("componentType",5126);
        a.addProperty("count",count); a.addProperty("type",type); doc.getAsJsonArray("accessors").add(a);
        var b=ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN); chunks.add(b); return b;
    }
    void track(int id,String path) {
        if((keys+=count)>1_000_000) throw new IllegalArgumentException("导出超过一百万键");
        var values=path.equals("rotation")?allocate(4,"VEC4"):allocate(3,"VEC3");
        tracks.computeIfAbsent(id,k->new HashMap<>()).put(path,values);
        var target=new JsonObject(); target.addProperty("node",id); target.addProperty("path",path);
        var c=new JsonObject(); c.add("target",target); c.addProperty("sampler",samplers.size()); channels.add(c);
        var s=new JsonObject(); s.addProperty("input",input); s.addProperty("output",doc.getAsJsonArray("accessors").size()-1);
        s.addProperty("interpolation","LINEAR"); samplers.add(s);
    }
    private static void vector(ByteBuffer out,Vector3f v) {
        if(out==null) return;
        if(!v.isFinite() || Math.max(Math.abs(v.x),Math.max(Math.abs(v.y),Math.abs(v.z)))>1e7f) throw new IllegalArgumentException("动作数值过大");
        out.putFloat(v.x).putFloat(v.y).putFloat(v.z);
    }
    void write(int id,int frame,Vector3f t,Quaternionf r,Vector3f scale) {
        var track=tracks.get(id);
        vector(track.get("translation"),t); vector(track.get("scale"),scale);
        var rot=track.get("rotation");
        if(rot==null) return;
        r.normalize();
        if(!r.isFinite()) throw new IllegalArgumentException("旋转无效");
        int last=16*(frame-1);
        if(frame>0 && r.x*rot.getFloat(last)+r.y*rot.getFloat(last+4)+r.z*rot.getFloat(last+8)+r.w*rot.getFloat(last+12)<0) r.mul(-1f);
        rot.putFloat(r.x).putFloat(r.y).putFloat(r.z).putFloat(r.w);
    }
    byte[] finish() {
        doc.getAsJsonArray("buffers").get(0).getAsJsonObject().addProperty("byteLength",size);
        byte[] json=doc.toString().getBytes(StandardCharsets.UTF_8);
        int length=28+aligned(json.length)+size;
        if(json.length>GlbInput.JSON_LIMIT || length>GlbAsset.MAX_BYTES) throw new IllegalArgumentException("导出文件超过限制");
        var out=ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0x46546c67).putInt(2).putInt(length).putInt(aligned(json.length)).putInt(0x4e4f534a).put(json);
        while(out.position()%4!=0) out.put((byte)32);
        out.putInt(size).putInt(0x004e4942).put(source.rewind());
        out.position(aligned(out.position()));
        for(var data:chunks) out.put(data.flip());
        if(out.hasRemaining()) throw new IllegalStateException("采样不完整");
        return out.array();
    }
}
