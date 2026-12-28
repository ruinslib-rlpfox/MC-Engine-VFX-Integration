package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.util.*;
import static dev.rlpfox.prismweave.FxWorkbench.*;
import static dev.rlpfox.prismweave.FxProjectIO.integer;

/** 一条轨道一张小图；输入端最多一根线。事件源用工程内的轨号，换序时一起重映射。 */
record FxPatch(Map<Node,Node> wires,Map<Node,Point> positions,Map<Node,Float> amounts,int source,ParticleEvents.Trigger event) {
    enum Node {
        SPAWN("生成",0,0), SPEED("速度",0,0), NOISE("扰动",3,32), COLOR("颜色",0,0), MATERIAL("材质",0,0),
        FLOW("流动",1,8), RIM("边缘光",2,16), DISSOLVE("溶解",1,2), GLASS("玻璃",.75f,1), OUT("发射器",0,0), EVENT("事件",.35f,8);
        final String title;final float initial,max;
        Node(String title,float initial,float max){this.title=title;this.initial=initial;this.max=max;}
        boolean filter(){return ordinal()>=FLOW.ordinal()&&ordinal()<=GLASS.ordinal();}
        boolean surface(){return this==MATERIAL||filter();}
    }
    record Point(int x,int y){Point{if(Math.abs((long)x)>4096||Math.abs((long)y)>4096)throw new IllegalArgumentException("节点超出画布边界");}}
    static final FxPatch DEFAULT=new FxPatch(Map.of(Node.SPAWN,Node.SPAWN,Node.SPEED,Node.SPEED,Node.COLOR,Node.COLOR,Node.MATERIAL,Node.MATERIAL),Map.of(),Map.of(),-1,ParticleEvents.Trigger.Death);
    FxPatch {
        wires=Map.copyOf(wires);positions=Map.copyOf(positions);amounts=Map.copyOf(amounts);
        if(source< -1||source>=FxTimeline.MAX_TRACKS||event==null)throw new IllegalArgumentException("事件来源无效");
        amounts.forEach((n,v)->{if(n.max==0||!(v>=(n==Node.EVENT?-8:0)&&v<=n.max))throw new IllegalArgumentException(n.title+" 范围 "+(n==Node.EVENT?"-8":"0")+" 到 "+n.max);});
        for(var entry:wires.entrySet()){
            Node pin=entry.getKey(),from=entry.getValue();
            if(pin.surface()?!from.surface():pin!=from||pin==Node.OUT||pin==Node.EVENT)throw new IllegalArgumentException("只能连接相同类型的端口");
            if(pin.filter())for(int i=0;from!=null&&from.filter();i++,from=wires.get(from))if(i>=4)throw new IllegalArgumentException("材质连线不能形成循环");
        }
    }
    float amount(Node n){return amounts.getOrDefault(n,n.initial);}
    boolean has(Node n){return wires.containsKey(n);}
    FxPatch amount(Node n,float v){var m=new HashMap<>(amounts);m.put(n,v);return new FxPatch(wires,positions,m,source,event);}
    FxPatch move(Node n,Point pos){var m=new HashMap<>(positions);m.put(n,pos);return new FxPatch(wires,m,amounts,source,event);}
    FxPatch arrange(){return new FxPatch(wires,Map.of(),amounts,source,event);}
    FxPatch wire(Node input,Node output){var m=new HashMap<>(wires);if(output==null)m.remove(input);else m.put(input,output);return new FxPatch(m,positions,amounts,source,event);}
    FxPatch listen(int track,ParticleEvents.Trigger trigger){return new FxPatch(wires,positions,amounts,track,trigger);}
    List<Node> chain(){
        var list=new ArrayList<Node>();
        for(Node n=wires.get(Node.MATERIAL);n!=null;n=wires.get(n)){
            if(n==Node.MATERIAL)return list;
            list.addFirst(n);
        }
        return List.of();
    }
    boolean bound(){Node n=wires.get(Node.MATERIAL);while(n!=null&&n.filter())n=wires.get(n);return n==Node.MATERIAL;}
    EmitterSettings emitter(FxTimeline.Track track,boolean original){
        var v=original?track.doc().source().base():track.doc().values();
        if(!has(Node.SPEED)||!has(Node.COLOR)){
            v=v.deepCopy();
            if(!has(Node.SPEED)){v.add("velocity",array(0,0,0));v.add("acceleration",array(0,0,0));v.addProperty("spread",0);v.addProperty("drag",0);}
            if(!has(Node.COLOR)){v.add("startColor",array(1,1,1,1));v.add("endColor",array(1,1,1,1));}
        }
        return compile(v);
    }
    // 把可视材质串接到已有图输出之后，沿用原图的贴图、参数、函数库和计时器。
    UeMaterial material(FxMaterial material,UeMaterial fallback){
        if(!bound())return FxMaterial.glow().compile();
        var base=material==null?fallback:material.compile();var filters=chain();if(filters.isEmpty())return base;
        var o=JsonParser.parseString(base.packedJson()).getAsJsonObject();
        if(!o.has("Graph"))o.add("Graph",JsonParser.parseString("{\"Nodes\":[],\"Outputs\":{}}"));
        var graph=obj(o,"Graph");var nodes=graph.getAsJsonArray("Nodes");var out=obj(graph,"Outputs");
        class Builder {
            String add(String op,String... args){var node=new JsonObject();String id="@fx/"+nodes.size();node.addProperty("Id",id);node.addProperty("Op",op);var a=new JsonArray();for(String s:args)a.add(s);node.add("Inputs",a);nodes.add(node);return id;}
            String pin(String key,String op){return out.has(key)?text(out,key):add(op);}
        }
        var b=new Builder();String last=b.add("Surface",b.pin("EmissiveColor","DefaultLight"),b.pin("Opacity","DefaultAlpha"));
        for(var n:filters){String k=b.add("Constant");nodes.get(nodes.size()-1).getAsJsonObject().addProperty("Value",amount(n));
            last=b.add(switch(n){case FLOW->"Flow";case DISSOLVE->"Dissolve";case GLASS->"Glass";default->"RimGlow";},last,k);
            if(n==Node.GLASS)o.addProperty("BlendMode","translucent");
        }
        out.addProperty("EmissiveColor",last);out.addProperty("Opacity",b.add("A",last));
        try{return UeMaterial.read(new java.io.StringReader(o.toString()));}catch(java.io.IOException e){throw new IllegalArgumentException(e.getMessage(),e);}
    }
    JsonObject encode(){
        var o=new JsonObject();var w=new JsonObject();var p=new JsonObject();var a=new JsonObject();
        wires.forEach((k,v)->w.addProperty(k.name(),v.name()));amounts.forEach((k,v)->a.addProperty(k.name(),v));
        positions.forEach((k,v)->{var xy=new JsonObject();xy.addProperty("x",v.x);xy.addProperty("y",v.y);p.add(k.name(),xy);});
        o.add("wires",w);o.add("positions",p);o.add("amounts",a);o.addProperty("source",source);o.addProperty("event",event.name());return o;
    }
    static FxPatch read(JsonObject o){
        only(o,"wires","positions","amounts","source","event");var w=new EnumMap<Node,Node>(Node.class);var p=new EnumMap<Node,Point>(Node.class);var a=new EnumMap<Node,Float>(Node.class);
        var links=obj(o,"wires");for(var k:links.keySet())w.put(Node.valueOf(k),Node.valueOf(text(links,k)));
        for(var e:obj(o,"positions").entrySet()){var xy=e.getValue().getAsJsonObject();only(xy,"x","y");p.put(Node.valueOf(e.getKey()),new Point(integer(xy,"x"),integer(xy,"y")));}
        for(var e:obj(o,"amounts").entrySet()){var v=e.getValue().getAsJsonPrimitive();if(!v.isNumber())throw new IllegalArgumentException("节点强度需要数字");a.put(Node.valueOf(e.getKey()),v.getAsFloat());}
        return new FxPatch(w,p,a,integer(o,"source"),ParticleEvents.Trigger.valueOf(text(o,"event")));
    }
}
