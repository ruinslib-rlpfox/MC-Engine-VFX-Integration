package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static dev.rlpfox.prismweave.FxWorkbench.*;
import static dev.rlpfox.prismweave.FxTimeline.*;

/** 一次导入只产生一个候选，整份校验后才让编辑器替换工程。 */
final class FxProjectIO {
    static final int LIMIT_BYTES=4*1024*1024;
    static final String FORMAT="Prism.FxSequence/1";
    record Import(FxTimeline project,Document emitter,FxMaterial material){}
    static Import read(Path path)throws IOException{
        String name=path.getFileName().toString();
        if(!name.toLowerCase(Locale.ROOT).endsWith(".json"))throw new IOException("请拖入导出的 JSON；原生材质请先用工具包转换");
        try(var in=Files.newInputStream(path)){
            var o=parse(in,LIMIT_BYTES);
            if(FORMAT.equals(str(o,"format")))return new Import(decode(o),null,null);
            if(Files.size(path)>LIMIT*4)throw new IOException("单轨或材质文件不能超过 256 KiB");
            if(FxMaterial.accepts(o))return new Import(null,null,FxMaterial.read(name,o));
            if(!"Prism.FxDraft/1".equals(str(o,"format"))&&Files.size(path)>LIMIT)throw new IOException("发射规则不能超过 64 KiB");
            return new Import(null,FxWorkbench.decode(name,o),null);
        }
    }
    static JsonArray list(JsonObject o,String k,int limit){
        if(!o.has(k)||!o.get(k).isJsonArray()||o.getAsJsonArray(k).size()>limit)throw new IllegalArgumentException(k+" 必须是最多 "+limit+" 项的列表");return o.getAsJsonArray(k);
    }
    private static JsonPrimitive num(JsonObject o,String k){
        if(!o.has(k)||!o.get(k).isJsonPrimitive()||!o.getAsJsonPrimitive(k).isNumber())throw new IllegalArgumentException("缺少数字："+k);return o.getAsJsonPrimitive(k);
    }
    static int integer(JsonObject o,String k){return num(o,k).getAsBigDecimal().intValueExact();}
    static boolean flag(JsonObject o,String k){
        if(!o.has(k)||!o.get(k).isJsonPrimitive()||!o.getAsJsonPrimitive(k).isBoolean())throw new IllegalArgumentException(k+" 应为开关");return o.get(k).getAsBoolean();
    }
    static FxTimeline decode(JsonObject o)throws IOException{
        only(o,"format","fps","length","loop","tracks");
        if(!FORMAT.equals(str(o,"format"))||integer(o,"fps")!=HZ)throw new IOException("需要 60 帧每秒的棱光时间轴");
        var tracks=new ArrayList<Track>();
        for(var v:list(o,"tracks",MAX_TRACKS))try{
            var t=v.getAsJsonObject();only(t,"name","emitter","start","duration","mute","solo","keys","material","patch");
            var keys=new ArrayList<Key>();
            for(var item:list(t,"keys",MAX_KEYS)){
                var k=item.getAsJsonObject();only(k,"channel","frame","value","ease");
                keys.add(new Key(Channel.valueOf(text(k,"channel")),integer(k,"frame"),num(k,"value").getAsFloat(),Ease.valueOf(text(k,"ease"))));
            }
            String name=text(t,"name");var doc=FxWorkbench.decode(name,obj(t,"emitter"));
            var mat=t.has("material")?FxMaterial.read(name,obj(t,"material")):null;
            tracks.add(new Track(name,doc,integer(t,"start"),integer(t,"duration"),flag(t,"mute"),flag(t,"solo"),keys,mat,t.has("patch")?FxPatch.read(obj(t,"patch")):FxPatch.DEFAULT));
        }catch(RuntimeException|IOException e){throw new IOException("轨道 "+(tracks.size()+1)+"："+e.getMessage(),e);}
        var result=new FxTimeline(integer(o,"length"),flag(o,"loop"),tracks);result.peak(false);return result;
    }
    static JsonObject encode(FxTimeline p,boolean portable){
        var root=new JsonObject();root.addProperty("format",FORMAT);root.addProperty("fps",HZ);root.addProperty("length",p.length());root.addProperty("loop",p.loop());
        var a=new JsonArray();root.add("tracks",a);
        for(var track:p.tracks()){
            var t=new JsonObject();a.add(t);t.addProperty("name",track.name());t.addProperty("start",track.start());t.addProperty("duration",track.duration());
            t.addProperty("mute",track.mute());t.addProperty("solo",track.solo());t.add("emitter",portable?track.doc().values():FxWorkbench.encode(track.doc()));
            if(track.material()!=null)t.add("material",track.material().encode());
            if(!track.patch().equals(FxPatch.DEFAULT))t.add("patch",track.patch().encode());
            var keys=new JsonArray();t.add("keys",keys);
            for(var key:track.keys()){
                var k=new JsonObject();keys.add(k);k.addProperty("channel",key.channel().name());k.addProperty("frame",key.frame());k.addProperty("value",key.value());k.addProperty("ease",key.ease().name());
            }
        }
        return root;
    }
    static void save(Path path,FxTimeline p,boolean portable)throws IOException{
        p.peak(false);var root=encode(p,portable);var dir=path.toAbsolutePath().getParent();Files.createDirectories(dir);
        var temp=Files.createTempFile(dir,"sequence-",".json");
        try{
            Files.writeString(temp,root+"\n");var copy=read(temp).project();
            if(copy==null||!encode(copy,portable).equals(root))throw new IOException("时间轴写入校验失败，原文件未变");
            try{Files.move(temp,path,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}
            catch(AtomicMoveNotSupportedException ex){Files.move(temp,path,StandardCopyOption.REPLACE_EXISTING);}
        }finally{Files.deleteIfExists(temp);}
    }
}
