package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.io.*;
import java.util.*;
import static dev.rlpfox.prismweave.FxWorkbench.*;

/** 保存已经链接的材质，重开工程不再依赖引擎工程或函数库。图片仍由资源包管理。 */
record FxMaterial(String engine,String name,String program,List<String> notes) {
    static final String FORMAT="Prism.FxMaterial/1";
    record Control(String label,String name,float fallback){}
    static final List<Control> CONTROLS=List.of(new Control("发光强度","EmissiveIntensity",1),new Control("不透明度","Opacity",1),
        new Control("边缘衰减","Falloff",4),new Control("软交界 厘米","DepthFadeDistance",0),new Control("投光半径","BlockLightRadius",0),
        new Control("投光强度","BlockLightStrength",1),new Control("横向平铺","UTiling",1),new Control("纵向平铺","VTiling",1),
        new Control("横向滚动","UScroll",0),new Control("纵向滚动","VScroll",0),new Control("横向偏移","UOffset",0),new Control("纵向偏移","VOffset",0),
        new Control("图集列数","SheetColumns",1),new Control("图集行数","SheetRows",1),new Control("帧数","SheetFrames",1),new Control("每秒帧数","SheetFPS",0));
    static FxMaterial glow(){return new FxMaterial("棱光","柔光", "{\"LightingMode\":\"unlit\",\"BlendMode\":\"additive\"}",List.of());}
    private static JsonObject parameter(JsonObject obj,Control control){
        if(!obj.has("ScalarParameterValues"))return null;
        for(var entry:obj.getAsJsonArray("ScalarParameterValues")){
            var p=entry.getAsJsonObject();String key=UeMaterial.key(p.has("ParameterInfo")?text(obj(p,"ParameterInfo"),"Name"):text(p,"ParameterName"));
            if(key.equals(UeMaterial.key(control.name))||control==CONTROLS.getFirst()&&(key.equals("emissivestrength")||key.equals("intensity")))return p;
        }
        return null;
    }
    float value(int index){
        var c=CONTROLS.get(index);var o=JsonParser.parseString(program).getAsJsonObject();
        if(c.name.startsWith("BlockLight"))return o.has(c.name)?o.get(c.name).getAsFloat():c.fallback;
        var p=parameter(o,c);
        if(p==null&&c.name.equals("SheetFrames"))return value(12)*value(13);
        return p==null?c.fallback:p.get("ParameterValue").getAsFloat();
    }
    FxMaterial edit(int index,float v)throws IOException{
        if(!Float.isFinite(v))throw new IOException("输入值不是有限数字");
        var c=CONTROLS.get(index);var file=encode();var o=obj(file,"material");
        if(index>=6&&compile().texture()==null)throw new IOException("请先导入带主贴图的材质");
        if(c.name.startsWith("BlockLight"))o.addProperty(c.name,v);
        else{
            var p=parameter(o,c);
            if(p==null){
                if(!o.has("ScalarParameterValues"))o.add("ScalarParameterValues",new JsonArray());
                p=new JsonObject();p.addProperty("ParameterName",c.name);o.getAsJsonArray("ScalarParameterValues").add(p);
            }
            p.addProperty("ParameterValue",v);
        }
        return read(name,file);
    }
    static boolean accepts(JsonObject o){
        return Set.of(FORMAT,"Prism.UnityParticle/1").contains(str(o,"format")) || o.has("Properties") || o.has("LightingMode") || o.has("Graph") || o.has("VectorParameterValues") || o.has("ScalarParameterValues") || o.has("TextureParameterValues");
    }
    static FxMaterial read(String name,JsonObject input) throws IOException {
        String engine="UE";var notes=new ArrayList<String>();var props=input;
        if(FORMAT.equals(str(input,"format"))){
            only(input,"format","engine","name","material","notes");
            engine=text(input,"engine");name=text(input,"name");props=obj(input,"material");
            if(!Set.of("UE","Unity","棱光").contains(engine))throw new IOException("未知材质来源");
            if(input.has("notes"))for(var n:input.getAsJsonArray("notes")){
                if(notes.size()>=32||!n.isJsonPrimitive()||!n.getAsJsonPrimitive().isString()||n.getAsString().length()>256)throw new IOException("材质备注格式错误");
                notes.add(n.getAsString());
            }
        }else if("Prism.UnityParticle/1".equals(str(input,"format"))){
            engine="Unity";props=JsonParser.parseString(ParticleTake.unityMaterial(input.toString())).getAsJsonObject();
        }else if(input.has("Properties"))props=obj(input,"Properties");
        only(props,"BlendMode","LightingMode","BasePropertyOverrides","BlockLightRadius","BlockLightStrength","OpacityMaskClipValue","ScalarParameterValues","VectorParameterValues","TextureParameterValues","TextureMap","Graph");
        var runtime=UeMaterial.read(new StringReader(props.toString()));
        if(!runtime.ignoredParameters().isEmpty())throw new IOException("有未映射的材质参数，请先用转换工具处理："+runtime.ignoredParameters());
        if(name.isBlank()||name.length()>256||runtime.packedJson().length()>131072)throw new IOException("材质名或展开后的材质过大");
        return new FxMaterial(engine,name,runtime.packedJson(),List.copyOf(notes));
    }
    UeMaterial compile(){
        try{return UeMaterial.read(new StringReader(program));}
        catch(IOException e){throw new IllegalArgumentException("材质无法加载："+name,e);}
    }
    JsonObject encode(){
        var o=new JsonObject();o.addProperty("format",FORMAT);o.addProperty("engine",engine);o.addProperty("name",name);
        o.add("material",JsonParser.parseString(program));var a=new JsonArray();notes.forEach(a::add);o.add("notes",a);return o;
    }
    List<String> report(){
        var m=compile();var lines=new ArrayList<String>();
        lines.add(engine+" / "+name);
        lines.add(switch(m.blend()){case ADDITIVE->"叠加";case TRANSLUCENT->"半透明";case MASKED->"遮罩";}+" · "+switch(m.lighting()){case LIT->"受光";case UNLIT->"自发光";case LEGACY->"兼容";}+" · 节点指令 "+m.instructionCount());
        lines.add(m.texture()==null?"软圆粒子 · 无外部贴图":m.texture());lines.addAll(notes);return lines;
    }
}
