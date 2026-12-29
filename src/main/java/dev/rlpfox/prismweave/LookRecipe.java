package dev.rlpfox.prismweave;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** v4 在每侧基础外观上，按模型材质名或编号依次覆盖。 */
record LookRecipe(Finish unreal,Finish unity,List<Lamp> lamps,MaterialNodes nodes,List<Layer> layers) {
    static final int MAX_LIGHTS=4, BYTES=32+48*MAX_LIGHTS+16+32+16*MaterialNodes.LIMIT+32;
    private static final Triple WHITE=new Triple(1,1,1);
    private static final Finish ORIGINAL=new Finish(-1,-1,-1,0,false,1,0,0,0,WHITE,null);
    static final LookRecipe OFF=new LookRecipe(ORIGINAL,ORIGINAL,List.of(),MaterialNodes.EMPTY,List.of());
    record Glass(float transmission,float ior,float thickness,Triple tint,float absorption,float dispersion,int transmissionNode) {
        Glass(float transmission,float ior,float thickness,Triple tint,float absorption,float dispersion){this(transmission,ior,thickness,tint,absorption,dispersion,0);}
    }
    record Finish(float metal,float rough,float grain,float degrees,boolean rotate,float glow,
                  int metalNode,int roughNode,int glowNode,Triple glowColor,Glass glass) {
        boolean transmits() { return glass!=null && glass.transmission>0; }
        Finish overlay(Finish f) {
            return new Finish(f.metal<0?metal:f.metal,f.rough<0?rough:f.rough,f.grain<0?grain:f.grain,
                f.rotate?f.degrees:degrees,rotate||f.rotate,f.glow<0?glow:f.glow,
                f.metalNode!=0 || f.metal>=0?f.metalNode:metalNode,f.roughNode!=0 || f.rough>=0?f.roughNode:roughNode,
                f.glowNode==0?glowNode:f.glowNode,f.glowNode==0?glowColor:f.glowColor,f.glass==null?glass:f.glass);
        }
    }
    record Layer(int side,String name,int index,Finish finish) {
        boolean matches(int slot,GlbAsset.MaterialKey key) {
            return (side<0 || side==slot) && (name==null?index==key.index():name.equals(key.name()));
        }
    }
    Finish resolve(int side,GlbAsset.MaterialKey key) {
        var f=side==0?unreal:unity;
        for(var layer:layers) if(layer.matches(side,key)) f=f.overlay(layer.finish);
        if(key.unlit()) return ORIGINAL;
        if(f.glass==null && key.transmission()>0) {
            f=f.overlay(new Finish(-1,-1,-1,0,false,-1,0,0,0,WHITE,new Glass(key.transmission(),key.ior(),.16f,WHITE,0,0)));
        }
        return f;
    }
    record Triple(float x,float y,float z) {}
    record Cone(Triple axis,float innerCos,float outerCos) {}
    record Lamp(Triple position,String bone,Triple color,float power,float radius,boolean shadow,Cone cone,int powerNode) {}
    LookRecipe { lamps=List.copyOf(lamps); layers=List.copyOf(layers); }
    static byte[] glassDemo() throws IOException { return demo("look.glass.json"); }
    boolean hasBoneLamps() { return lamps.stream().anyMatch(lamp->lamp.bone()!=null); }

    static byte[] demo() throws IOException { return demo(false); }
    static byte[] demo(boolean nodes) throws IOException {
        return demo(nodes?"look.nodes.json":"look.json");
    }
    static byte[] stage2() throws IOException { return demo("look.stage2.json"); }
    private static byte[] demo(String name) throws IOException {
        try(var stream=LookRecipe.class.getResourceAsStream("/prismweave-import/"+name)) {
            if(stream==null) throw new IOException("缺少内置示例");
            return stream.readAllBytes();
        }
    }
    static LookRecipe read(InputStream input) throws IOException {
        byte[] bytes=input.readNBytes(16385);
        if(bytes.length>16384) throw new IllegalArgumentException("配方不能超过 16 KiB");
        String json=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        var reader=new JsonReader(new StringReader(json));
        reader.setStrictness(Strictness.STRICT);
        JsonElement root=value(reader,0);
        if(reader.peek()!=JsonToken.END_DOCUMENT) throw new IllegalArgumentException("配方末尾有多余内容");
        var doc=fields(root,"配方","format","version","unreal","unity","lights","nodes","layers");
        if(!new JsonPrimitive("prismweave.look").equals(doc.get("format"))) throw new IllegalArgumentException("format 应为 prismweave.look");
        number(doc.get("version"),"version",1,4);
        double version=doc.get("version").getAsDouble();
        if(version!=Math.rint(version)) throw new IllegalArgumentException("version 只能为 1～4 的整数");
        boolean modern=version>=2;
        boolean stage2=version>=3;
        if(!modern && doc.has("nodes")) throw new IllegalArgumentException("nodes 需要 version 2 以上");
        if(version<4 && doc.has("layers")) throw new IllegalArgumentException("layers 需要 version 4");
        var nodes=MaterialNodes.read(doc.get("nodes"),stage2);
        var lamps=new ArrayList<Lamp>();
        if(doc.has("lights")) {
            var list=doc.get("lights");
            if(!list.isJsonArray() || list.getAsJsonArray().size()>MAX_LIGHTS) throw new IllegalArgumentException("lights 应为最多 4 盏灯的数组");
            for(var element:list.getAsJsonArray()) {
                String path="lights["+lamps.size()+"]";
                var lamp=modern?fields(element,path,"position","bone","color","intensity","radius","shadow","direction","innerDegrees","outerDegrees","powerNode")
                    :fields(element,path,"position","color","intensity","radius","shadow");
                var shadow=lamp.get("shadow");
                if(shadow!=null && (!shadow.isJsonPrimitive() || !shadow.getAsJsonPrimitive().isBoolean()))
                    throw new IllegalArgumentException(path+".shadow 应为 true 或 false");
                String bone=null;
                if(lamp.has("bone")) {
                    bone=text(lamp.get("bone"),path+".bone");
                    if(bone.isBlank() || bone.length()>64) throw new IllegalArgumentException(path+".bone 名称无效");
                }
                lamps.add(new Lamp(triple(lamp,path,"position",-16,16),bone,triple(lamp,path,"color",0,1),
                    number(lamp.get("intensity"),path+".intensity",0,32),number(lamp.get("radius"),path+".radius",0.25,16),
                    shadow!=null && shadow.getAsBoolean(),cone(lamp,path),nodes.port(lamp,path,"powerNode",true)));
            }
        }
        var layers=new ArrayList<Layer>();
        if(doc.has("layers")) {
            var list=doc.get("layers");
            if(!list.isJsonArray() || list.getAsJsonArray().isEmpty() || list.getAsJsonArray().size()>32)
                throw new IllegalArgumentException("layers 应为 1～32 层的数组");
            for(var entry:list.getAsJsonArray()) {
                String path="layers["+layers.size()+"]";
                var layer=fields(entry,path,"side","material","finish");
                int side=switch(layer.has("side")?text(layer.get("side"),path+".side"):"both") {
                    case "unreal" -> 0; case "unity" -> 1; case "both" -> -1;
                    default -> throw new IllegalArgumentException(path+".side 应为 unreal、unity 或 both");
                };
                var selector=layer.get("material");
                int index=-1; String name=null;
                if(selector!=null && selector.isJsonPrimitive() && selector.getAsJsonPrimitive().isNumber()) {
                    number(selector,path+".material",-1,65535);
                    index=selector.getAsInt();
                    if(index!=selector.getAsDouble()) throw new IllegalArgumentException(path+".material 编号应为整数");
                } else {
                    name=text(selector,path+".material");
                    if(name.isBlank() || name.length()>128) throw new IllegalArgumentException(path+".material 名称无效");
                }
                if(!layer.has("finish")) throw new IllegalArgumentException(path+" 缺少 finish");
                layers.add(new Layer(side,name,index,finish(layer.get("finish"),path+".finish",4,nodes,true)));
            }
        }
        if(!doc.has("unreal") && !doc.has("unity") && lamps.isEmpty() && layers.isEmpty()) throw new IllegalArgumentException("至少填写一侧材质、一层或一盏灯");
        return new LookRecipe(finish(doc.get("unreal"),"unreal",version,nodes,false),finish(doc.get("unity"),"unity",version,nodes,false),lamps,nodes,layers);
    }
    // 流式限制层数与重复键，避免同名参数被无声覆盖。
    private static JsonElement value(JsonReader in,int depth) throws IOException {
        if(depth>6) throw new IllegalArgumentException("配方嵌套过深");
        if(in.peek()==JsonToken.BEGIN_OBJECT) {
            in.beginObject(); var obj=new JsonObject();
            while(in.hasNext()) {
                String key=in.nextName();
                if(obj.has(key)) throw new IllegalArgumentException("重复字段："+key);
                obj.add(key,value(in,depth+1));
            }
            in.endObject(); return obj;
        }
        if(in.peek()==JsonToken.BEGIN_ARRAY) {
            in.beginArray(); var list=new JsonArray();
            while(in.hasNext()) list.add(value(in,depth+1));
            in.endArray(); return list;
        }
        if(in.peek()==JsonToken.NUMBER) return new JsonPrimitive(in.nextDouble());
        if(in.peek()==JsonToken.STRING) return new JsonPrimitive(in.nextString());
        if(in.peek()==JsonToken.BOOLEAN) return new JsonPrimitive(in.nextBoolean());
        throw new IllegalArgumentException("无法读取 "+in.getPath());
    }
    static String text(JsonElement e,String path) {
        if(e==null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) throw new IllegalArgumentException(path+" 应为字符串");
        return e.getAsString();
    }
    static JsonObject fields(JsonElement e,String path,String... allowed) {
        if(!e.isJsonObject()) throw new IllegalArgumentException(path+" 应为对象");
        var obj=e.getAsJsonObject();
        for(String key:obj.keySet()) if(!Arrays.asList(allowed).contains(key)) throw new IllegalArgumentException(path+" 未知字段："+key);
        return obj;
    }
    static float number(JsonElement e,String path,double min,double max) {
        if(e==null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException(path+" 需要数字");
        double n=e.getAsDouble();
        if(!Double.isFinite(n) || n<min || n>max) throw new IllegalArgumentException(path+" 范围："+min+"～"+max);
        return (float)n;
    }
    private static Triple triple(JsonObject obj,String path,String key,int min,int max) {
        path+="."+key;
        if(!obj.has(key) || !obj.get(key).isJsonArray() || obj.getAsJsonArray(key).size()!=3) throw new IllegalArgumentException(path+" 需要三个数字");
        var a=obj.getAsJsonArray(key);
        return new Triple(number(a.get(0),path+"[0]",min,max),number(a.get(1),path+"[1]",min,max),number(a.get(2),path+"[2]",min,max));
    }
    private static Cone cone(JsonObject lamp,String path) {
        if(!lamp.has("direction") && !lamp.has("innerDegrees") && !lamp.has("outerDegrees")) return null;
        var d=triple(lamp,path,"direction",-16,16);
        float len=(float)Math.sqrt(d.x*d.x+d.y*d.y+d.z*d.z);
        if(len<1e-5f) throw new IllegalArgumentException(path+".direction 不能为零向量");
        float inner=number(lamp.get("innerDegrees"),path+".innerDegrees",0,89);
        float outer=number(lamp.get("outerDegrees"),path+".outerDegrees",1,90);
        if(outer-inner<1) throw new IllegalArgumentException(path+" 外角应比内角至少大 1 度");
        return new Cone(new Triple(d.x/len,d.y/len,d.z/len),
            (float)Math.cos(Math.toRadians(inner)),(float)Math.cos(Math.toRadians(outer)));
    }
    private static Finish finish(JsonElement src,String side,double version,MaterialNodes nodes,boolean layer) {
        if(src==null) return ORIGINAL;
        var f=version>=2?fields(src,side,"metallic","roughness","anisotropy","angleDegrees","emissionScale",
            "metalNode","roughNode","glowNode","glowColor","glass")
            :fields(src,side,"metallic","roughness","anisotropy","angleDegrees","emissionScale");
        Glass glass=null;
        if(f.has("glass")) {
            String path=side+".glass";
            if(version<4) throw new IllegalArgumentException(path+" 需要 version 4");
            var g=fields(f.get("glass"),path,"transmission","ior","thickness","tint","absorption","dispersion","transmissionNode");
            glass=new Glass(number(g.get("transmission"),path+".transmission",0,1),
                g.has("ior")?number(g.get("ior"),path+".ior",1,2.5):1.5f,
                g.has("thickness")?number(g.get("thickness"),path+".thickness",0,2):.16f,
                g.has("tint")?triple(g,path,"tint",0,1):WHITE,
                g.has("absorption")?number(g.get("absorption"),path+".absorption",0,8):0,
                g.has("dispersion")?number(g.get("dispersion"),path+".dispersion",0,0.08):0,nodes.port(g,path,"transmissionNode",false));
        }
        if(f.has("glowColor") && !f.has("glowNode")) throw new IllegalArgumentException(side+".glowColor 需要 glowNode");
        if(f.size()==0) throw new IllegalArgumentException(side+" 材质不能为空");
        return new Finish(f.has("metallic")?number(f.get("metallic"),side+".metallic",0,1):-1,
            f.has("roughness")?number(f.get("roughness"),side+".roughness",0,1):-1,
            f.has("anisotropy")?number(f.get("anisotropy"),side+".anisotropy",0,1):-1,
            f.has("angleDegrees")?number(f.get("angleDegrees"),side+".angleDegrees",-360,360):0,f.has("angleDegrees"),
            f.has("emissionScale")?number(f.get("emissionScale"),side+".emissionScale",0,8):layer?-1:1,
            nodes.port(f,side,"metalNode",false),nodes.port(f,side,"roughNode",false),nodes.port(f,side,"glowNode",false),
            f.has("glowColor")?triple(f,side,"glowColor",0,1):WHITE,glass);
    }
    ByteBuffer pack(ByteBuffer dst,int side,Matrix4fc localToView) {
        float[] values=new float[MaterialNodes.LIMIT];
        nodes.evaluate(0,values);
        return pack(dst,side,localToView,values);
    }
    ByteBuffer pack(ByteBuffer dst,int side,Matrix4fc localToView,float[] values) {
        return pack(dst,side,localToView,values,null);
    }
    ByteBuffer pack(ByteBuffer dst,int side,Matrix4fc localToView,float[] values,java.util.function.BiFunction<Integer,String,Vector3f> boneResolver) {
        return pack(dst,side,localToView,values,boneResolver,side==0?unreal:unity,true);
    }
    ByteBuffer pack(ByteBuffer dst,int side,Matrix4fc localToView,float[] values,java.util.function.BiFunction<Integer,String,Vector3f> boneResolver,Finish f,boolean enableGlass) {
        double radians=Math.toRadians(f.degrees);
        dst.clear();
        dst.putFloat(f.metal).putFloat(f.rough).putFloat(f.grain).putFloat(lamps.size());
        dst.putFloat((float)Math.cos(radians)).putFloat((float)Math.sin(radians)).putFloat(f.rotate?1:0).putFloat(f.glow);
        for(var lamp:lamps) {
            var p=lamp.position;
            var anchor=lamp.bone==null || boneResolver==null?null:boneResolver.apply(side,lamp.bone);
            var local=anchor==null?new Vector3f(p.x,p.y,p.z):anchor.add(p.x,p.y,p.z);
            var v=localToView.transformPosition(local);
            dst.putFloat(v.x).putFloat(v.y).putFloat(v.z).putFloat(lamp.radius);
        }
        while(dst.position()<32+16*MAX_LIGHTS) dst.putLong(0);
        for(var lamp:lamps) {
            var c=lamp.color;
            float power=lamp.power*(lamp.powerNode==0?1:Math.clamp(values[lamp.powerNode-1],0,1));
            dst.putFloat(c.x*power).putFloat(c.y*power).putFloat(c.z*power).putFloat(lamp.shadow?1:0);
        }
        while(dst.position()<32+32*MAX_LIGHTS) dst.putLong(0);
        for(var lamp:lamps) {
            if(lamp.cone==null) { dst.putLong(0).putLong(0); continue; }
            var d=lamp.cone.axis;
            // 方向只随预览旋转，不随相机平移。
            var axis=localToView.transformDirection(new Vector3f(d.x,d.y,d.z)).normalize();
            dst.putFloat(axis.x).putFloat(axis.y).putFloat(axis.z).putFloat(lamp.cone.innerCos);
        }
        while(dst.position()<32+48*MAX_LIGHTS) dst.putLong(0);
        for(int i=0;i<MAX_LIGHTS;i++) {
            var cone=i<lamps.size()?lamps.get(i).cone:null;
            dst.putFloat(cone==null?0:cone.outerCos);
        }
        int transmissionPort=enableGlass&&f.transmits()?f.glass.transmissionNode:0;
        int count=Math.max(transmissionPort,Math.max(f.glowNode,Math.max(f.metalNode,f.roughNode)));
        dst.putFloat(f.metalNode).putFloat(f.roughNode).putFloat(f.glowNode).putFloat(count);
        dst.putFloat(f.glowColor.x).putFloat(f.glowColor.y).putFloat(f.glowColor.z).putFloat(transmissionPort);
        nodes.pack(dst,count,values);
        if(enableGlass && f.transmits()) {
            var g=f.glass;
            dst.putFloat(g.transmission).putFloat(g.ior).putFloat(g.thickness).putFloat(g.absorption);
            dst.putFloat(g.tint.x).putFloat(g.tint.y).putFloat(g.tint.z).putFloat(g.dispersion);
        } else dst.putLong(0).putLong(0).putLong(0).putLong(0);
        return dst.flip();
    }
}
