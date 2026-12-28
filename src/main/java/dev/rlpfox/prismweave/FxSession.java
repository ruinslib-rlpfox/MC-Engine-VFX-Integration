package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.util.*;
import java.nio.file.Path;
import java.io.IOException;
import static dev.rlpfox.prismweave.FxWorkbench.*;

/** 一次确认才写一个历史点；未通过校验的输入和未确认的导入都不影响当前播放。 */
final class FxSession {
    private record State(FxTimeline project,int selected){}
    private final Deque<State> undo=new ArrayDeque<>(),redo=new ArrayDeque<>();
    private State state=new State(FxTimeline.single(star()),0);
    private FxTimeline saved=state.project;
    // 只保留当前播放方案，历史栈不持有编译结果。拖动卡片不改变播放参数。
    private FxNetwork network=new FxNetwork(state.project,false);
    FxNetwork network(){return network;}
    private static boolean layoutOnly(FxTimeline a,FxTimeline b){
        if(a.length()!=b.length()||a.loop()!=b.loop()||a.tracks().size()!=b.tracks().size())return false;
        for(int i=0;i<a.tracks().size();i++){
            var old=a.tracks().get(i);var next=b.tracks().get(i);
            if(old.equals(next))continue;
            var g=old.patch();
            if(g.positions().equals(next.patch().positions()))return false;
            var moved=new FxPatch(g.wires(),next.patch().positions(),g.amounts(),g.source(),g.event());
            if(!old.patch(moved).equals(next))return false;
        }
        return true;
    }
    int revision;
    FxTimeline project(){return state.project;}
    int index(){return state.selected;}
    FxTimeline.Track track(){return project().tracks().get(index());}
    Document doc(){return track().doc();}
    void select(int i){project().tracks().get(i);state=new State(project(),i);}
    boolean dirty(){return !project().equals(saved);}
    void markOpened(){saved=project();}
    void save(Path path)throws IOException {FxProjectIO.save(path,project(),false);markOpened();}
    void commit(Document next){replace(track().document(next));}
    void replace(FxTimeline.Track t){commit(project().replace(index(),t),index());}
    void append(FxTimeline.Track t){commit(project().add(t),project().tracks().size());}
    void commit(FxTimeline next,int selected){
        next.tracks().get(selected);
        if(project().equals(next)){select(selected);return;}
        if(!layoutOnly(project(),next))network=new FxNetwork(next,false);
        undo.push(state);if(undo.size()>100)undo.removeLast();redo.clear();state=new State(next,selected);revision++;
    }
    boolean history(boolean forward){
        var from=forward?redo:undo;if(from.isEmpty())return false;
        var next=from.getFirst().project;
        if(!layoutOnly(project(),next))network=new FxNetwork(next,false);
        (forward?undo:redo).push(state);state=from.pop();revision++;return true;
    }
    static JsonElement get(JsonObject root,String path){
        JsonElement obj=root;
        for(String k:path.split("/")){
            if(obj==null)return null;
            obj=obj.isJsonArray()?obj.getAsJsonArray().get(Integer.parseInt(k)):obj.getAsJsonObject().get(k);
        }
        return obj;
    }
    static void put(JsonObject root,String path,JsonElement value){
        int last=path.lastIndexOf('/');var parent=last<0?root:get(root,path.substring(0,last));String key=path.substring(last+1);
        if(parent.isJsonArray())parent.getAsJsonArray().set(Integer.parseInt(key),value.deepCopy());
        else if(value==null)parent.getAsJsonObject().remove(key);
        else parent.getAsJsonObject().add(key,value.deepCopy());
    }
    record Conflict(String path,JsonElement original,JsonElement local,JsonElement incoming) {}
    record Merge(Document draft,List<Conflict> conflicts){
        void choose(Conflict c,boolean useNew){
            put(draft.values(),c.path(),useNew?c.incoming():c.local());
            if(useNew&&c.incoming()!=null)draft.muted().remove(c.path());
        }
    }
    // 只在作者主动确认同一来源后合并。向量逐分量比较，模块增删按整项比较。
    Merge merge(Document incoming){
        Document current=doc();
        if(!current.source().engine().equals(incoming.source().engine()))throw new IllegalArgumentException("来源引擎不同，请作为新副本导入");
        var changes=new ArrayList<Conflict>();
        var merged=new Document(incoming.source(),current.values().deepCopy(),current.muted().deepCopy());
        var keys=new LinkedHashSet<>(current.source().base().keySet());keys.addAll(current.values().keySet());keys.addAll(incoming.source().base().keySet());
        for(String key:keys) compare(key,current.source().base().get(key),current.values().get(key),incoming.source().base().get(key),merged,changes);
        return new Merge(merged,List.copyOf(changes));
    }
    private static void compare(String path,JsonElement a,JsonElement b,JsonElement c,Document d,List<Conflict> changes){
        if(Objects.equals(a,c)||Objects.equals(b,c))return;
        if(Objects.equals(a,b)&&!d.muted().has(path)){put(d.values(),path,c);return;}
        if(a!=null&&b!=null&&c!=null){
            if(a.isJsonArray()){
                for(int i=0;i<a.getAsJsonArray().size();i++)compare(path+"/"+i,a.getAsJsonArray().get(i),b.getAsJsonArray().get(i),c.getAsJsonArray().get(i),d,changes);
                return;
            }
            if(a.isJsonObject()){
                for(String k:a.getAsJsonObject().keySet())compare(path+"/"+k,a.getAsJsonObject().get(k),b.getAsJsonObject().get(k),c.getAsJsonObject().get(k),d,changes);
                return;
            }
        }
        changes.add(new Conflict(path,a,b,c));
    }
}
