package dev.rlpfox.prismweave;

import com.google.gson.*;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** 每个动作的局部增量轨。界面写入时复制改动的那条轨，绘制只读取快照。 */
final class PoseKeys {
    enum Ease {
        LINEAR("线性"), SMOOTH("缓入出"), IN("缓入"), OUT("缓出"), HOLD("保持"), BEZIER("贝塞尔");
        final String label;
        Ease(String label) { this.label=label; }
        float map(float t) {
            return switch(this) {
                case LINEAR -> t;
                case SMOOTH -> t*t*(3-2*t);
                case IN -> t*t;
                case OUT -> t*(2-t);
                case HOLD -> t>=1?1:0;
                case BEZIER -> Handles.DEFAULT.map(t);
            };
        }
    }
    // 控制点以百分比保存。先按横坐标反求曲线参数，不能直接把播放时间当成参数。
    record Handles(int x1,int y1,int x2,int y2) {
        static final Handles DEFAULT=new Handles(32,8,68,92);
        Handles {
            if(x1<0 || x1>x2 || x2>100 || y1<0 || y1>100 || y2<0 || y2>100)
                throw new IllegalArgumentException("贝塞尔控制点超出范围");
        }
        private static float cubic(float u,int a,int b) {
            float v=1-u;
            return u*(.03f*v*(v*a+u*b)+u*u);
        }
        float map(float t) {
            if(t<=0 || t>=1) return Math.clamp(t,0,1);
            float lo=0,hi=1;
            for(int i=0;i<20;i++) {
                float u=(lo+hi)*.5f;
                if(cubic(u,x1,x2)<t) lo=u; else hi=u;
            }
            return cubic((lo+hi)*.5f,y1,y2);
        }
    }
    record Offset(int x,int y,int z,int dx,int dy,int dz,Ease ease,Handles handles) {
        Offset(int x,int y,int z,int dx,int dy,int dz) { this(x,y,z,dx,dy,dz,Ease.LINEAR); }
        Offset(int x,int y,int z,int dx,int dy,int dz,Ease ease) { this(x,y,z,dx,dy,dz,ease,Handles.DEFAULT); }
        Offset style(Ease mode) { return new Offset(x,y,z,dx,dy,dz,mode,handles); }
        Offset bend(Handles h) { return new Offset(x,y,z,dx,dy,dz,Ease.BEZIER,h); }
        float map(float t) { return ease==Ease.BEZIER?handles.map(t):ease.map(t); }
        int value(int axis) { return switch(axis) { case 0->x; case 1->y; case 2->z; case 3->dx; case 4->dy; default->dz; }; }
        static final Offset ZERO=new Offset(0,0,0,0,0,0);
        int[] values() { return new int[]{x,y,z,dx,dy,dz}; }
        Offset change(int axis,int amount) {
            var a=values(); int max=axis<3?180:200;
            a[axis]=Math.clamp(a[axis]+amount,-max,max);
            return new Offset(a[0],a[1],a[2],a[3],a[4],a[5],ease,handles);
        }
        Quaternionf rotation() { return new Quaternionf().rotationXYZ((float)Math.toRadians(x),(float)Math.toRadians(y),(float)Math.toRadians(z)); }
        Vector3f position() { return new Vector3f(dx,dy,dz).mul(.01f); }
    }
    record Target(String clip,int node) {}
    private record Span(Offset a,Offset b,float t) {
        Offset rounded() {
            var v=a.values(); var w=b.values();
            for(int i=0;i<6;i++) v[i]+=Math.round((w[i]-v[i])*t);
            return new Offset(v[0],v[1],v[2],v[3],v[4],v[5],a.ease,a.handles);
        }
    }
    private static Span sample(NavigableMap<Integer,Offset> keys,double frame,int end) {
        // 时间和帧互转可能产生不足一百万分之一帧的误差，保持曲线在键处必须准时跳变。
        if(Math.abs(frame-Math.rint(frame))<1e-6) frame=Math.rint(frame);
        var a=keys.floorEntry((int)Math.floor(frame)); var b=keys.ceilingEntry((int)Math.ceil(frame));
        int left=a==null?0:a.getKey(),right=b==null?end:b.getKey();
        var start=a==null?Offset.ZERO:a.getValue();
        return new Span(start,b==null?Offset.ZERO:b.getValue(),
            left==right?0:start.map((float)((frame-left)/(right-left))));
    }
    static float plot(NavigableMap<Integer,Offset> keys,double frame,int end,int axis) {
        var s=sample(keys,frame,end);
        return s.a.value(axis)+(s.b.value(axis)-s.a.value(axis))*s.t;
    }
    PoseKeys snapshot() {
        var copy=new PoseKeys(); copy.tracks=tracks; copy.layers=layers; copy.count=count; return copy;
    }
    private volatile Map<Target,NavigableMap<Integer,Offset>> tracks=Map.of();
    private int count;
    private static final int LIMIT=4096;
    // 未变的轨道共用不可变曲线。一个鼠标手势或一组骨骼编辑只提交一个历史节点。
    record Layer(String source,Set<Integer> mask,int percent) {
        Layer {
            mask=Set.copyOf(mask);
            if(mask.isEmpty() || percent<0 || percent>100) throw new IllegalArgumentException("分层参数不正确");
        }
    }
    static final int SLOTS=3;
    private volatile Map<Target,Layer> layers=Map.of();
    Layer layer(String clip,int index) { return layers.get(new Target(clip,index)); }
    boolean layered(String clip) {
        for(int i=0;i<SLOTS;i++) { var l=layer(clip,i); if(l!=null && l.percent>0) return true; }
        return false;
    }
    String setLayer(String clip,int index,Layer layer) {
        if(index<0 || index>=SLOTS || layer!=null && clip.equals(layer.source)) return "无效动作层";
        if(Objects.equals(layer(clip,index),layer)) return "分层未变化";
        var key=new Target(clip,index); var next=new HashMap<>(layers);
        if(layer==null) next.remove(key); else next.put(key,layer);
        commit(tracks,count,null); layers=Map.copyOf(next);
        return layer==null?"已移除层 · 记得保存":"分层已更新 · 记得保存";
    }
    private record State(Map<Target,NavigableMap<Integer,Offset>> tracks,int count,Map<Target,Layer> layers) {}
    // 剪贴板只属于当前模型；单条可换骨骼，多条保持原骨骼对应关系。
    private record Copied(int bone,int offset,Offset value) {}
    private List<Copied> clipboard=List.of();
    String copy(ModelMotion.Cursor c,Collection<Integer> nodes,boolean whole) {
        var items=new ArrayList<Copied>(); int first=Integer.MAX_VALUE;
        for(int node:nodes) for(var entry:keys(c.name(),node).entrySet()) {
            int f=entry.getKey(); if(!whole && f!=c.frame()) continue;
            items.add(new Copied(node,f,entry.getValue())); first=Math.min(first,f);
        }
        if(items.isEmpty()) { clipboard=List.of(); return "选中轨道没有可复制的键"; }
        int start=first;
        clipboard=items.stream().map(k->new Copied(k.bone,k.offset-start,k.value)).toList();
        return "已复制 "+items.size()+" 键";
    }
    String paste(ModelMotion.Cursor c,Collection<Integer> nodes) {
        if(clipboard.isEmpty()) return "请先在本模型复制关键帧";
        if(nodes.isEmpty()) return "请先勾选轨道";
        boolean single=clipboard.stream().allMatch(k->k.bone==clipboard.getFirst().bone);
        var next=new HashMap<>(tracks); int size=count,changed=0;
        var changes=new HashMap<Target,TreeMap<Integer,Offset>>();
        for(var k:clipboard) {
            int f=c.frame()+k.offset;
            if(f>c.intervals()) return "超出动作长度，未粘贴";
            if(!single && !nodes.contains(k.bone)) return "多轨粘贴请勾选原骨骼";
            for(int bone:single?nodes:List.of(k.bone)) {
                var target=new Target(c.name(),bone);
                var curve=changes.computeIfAbsent(target,t->new TreeMap<>(keys(t.clip,t.node)));
                var old=curve.put(f,k.value);
                if(old==null && ++size>LIMIT) return "超过 4096 键，未粘贴";
                if(!k.value.equals(old)) changed++;
            }
        }
        if(changed==0) return "目标键已相同";
        changes.forEach((k,v)->next.put(k,Collections.unmodifiableNavigableMap(v)));
        commit(Map.copyOf(next),size,null); return "已粘贴 "+changed+" 键 · 可撤销";
    }
    private final Deque<State> undo=new ArrayDeque<>(),redo=new ArrayDeque<>();
    private Object lastGesture;
    private void commit(Map<Target,NavigableMap<Integer,Offset>> next,int size,Object gesture) {
        if(gesture==null || gesture!=lastGesture) {
            if(undo.size()==64) undo.removeFirst();
            undo.addLast(new State(tracks,count,layers));
        }
        redo.clear(); lastGesture=gesture; tracks=next; count=size;
    }
    boolean history(boolean forward) {
        var from=forward?redo:undo; var to=forward?undo:redo;
        if(from.isEmpty()) return false;
        var prior=from.removeLast(); to.addLast(new State(tracks,count,layers));
        tracks=prior.tracks; count=prior.count; layers=prior.layers; lastGesture=null; return true;
    }
    enum Group { INSERT, DELETE, MOVE, CHANGE }
    String group(ModelMotion.Cursor c,Collection<Integer> nodes,Group operation,int axis,int delta) {
        if(nodes.isEmpty()) return "请先勾选骨骼轨道";
        int frame=c.frame(),dest=frame+delta;
        if(operation==Group.MOVE && (dest<0 || dest>c.intervals())) return "不能移出动作范围";
        var next=snapshot(); int changed=0;
        for(int node:new LinkedHashSet<>(nodes)) {
            var curve=keys(c.name(),node); var old=curve.get(frame);
            if(operation==Group.DELETE || operation==Group.MOVE) {
                if(old==null) continue;
                if(operation==Group.MOVE && curve.containsKey(dest)) return "目标帧已有键，整组未移动";
                next.put(c.name(),node,frame,null);
                if(operation==Group.MOVE) next.put(c.name(),node,dest,old);
            } else {
                var value=at(c,node);
                if(operation==Group.CHANGE) value=value.change(axis,delta);
                if(value.equals(old)) continue;
                if(!next.put(c.name(),node,frame,value)) return "超过 4096 键，整组未修改";
            }
            changed++;
        }
        if(changed==0) return "当前帧没有可改的键";
        commit(next.tracks,next.count,null);
        return "已修改 "+changed+" 轨 · 记得保存";
    }
    boolean active(String clip) { return tracks.keySet().stream().anyMatch(k->k.clip.equals(clip)); }
    NavigableMap<Integer,Offset> keys(String clip,int node) {
        return tracks.getOrDefault(new Target(clip,node),Collections.emptyNavigableMap());
    }
    Offset at(ModelMotion.Cursor c,int node) { return sample(keys(c.name(),node),c.frame(),c.intervals()).rounded(); }
    boolean put(String clip,int node,int frame,Offset value) {
        return put(clip,node,frame,value,null);
    }
    boolean put(String clip,int node,int frame,Offset value,Object gesture) {
        if(Objects.equals(keys(clip,node).get(frame),value)) return true;
        var target=new Target(clip,node); var curve=new TreeMap<>(keys(clip,node));
        if(value==null) curve.remove(frame);
        else {
            if(count>=LIMIT && !curve.containsKey(frame)) return false;
            curve.put(frame,value);
        }
        int size=count+curve.size()-keys(clip,node).size();
        var copy=new HashMap<>(tracks);
        if(curve.isEmpty()) copy.remove(target); else copy.put(target,Collections.unmodifiableNavigableMap(curve));
        commit(Map.copyOf(copy),size,gesture); return true;
    }
    void apply(String clip,int node,double frame,int end,Quaternionf rotation,Vector3f translation) {
        var curve=keys(clip,node); if(curve.isEmpty()) return;
        var s=sample(curve,frame,end);
        // 用户的欧拉角按各轴连续变化，允许有意设置大于半圈的转动。
        float unit=(float)(Math.PI/180);
        rotation.rotateXYZ((s.a.x+(s.b.x-s.a.x)*s.t)*unit,(s.a.y+(s.b.y-s.a.y)*s.t)*unit,(s.a.z+(s.b.z-s.a.z)*s.t)*unit);
        translation.add(s.a.position().lerp(s.b.position(),s.t));
    }
    void save(Path file,String identity) throws IOException {
        var doc=new JsonObject(); doc.addProperty("model",identity);
        var data=new JsonArray(); doc.add("keys",data);
        tracks.forEach((k,curve)->curve.forEach((frame,value)->{
            var row=new JsonArray(); row.add(k.clip); row.add(k.node); row.add(frame);
            for(int v:value.values()) row.add(v);
            if(value.ease!=Ease.LINEAR) row.add(value.ease.name());
            if(value.ease==Ease.BEZIER) {
                var h=value.handles;
                row.add(h.x1); row.add(h.y1); row.add(h.x2); row.add(h.y2);
            }
            data.add(row);
        }));
        var stack=new JsonArray(); doc.add("layers",stack);
        layers.forEach((target,l)->{
            var row=new JsonArray(); row.add(target.clip); row.add(target.node); row.add(l.source); row.add(l.percent);
            l.mask.stream().sorted().forEach(id->row.add(id)); stack.add(row);
        });
        byte[] bytes=doc.toString().getBytes(StandardCharsets.UTF_8);
        if(bytes.length>2097152) throw new IOException("关键帧文件过大");
        Files.createDirectories(file.getParent());
        var tmp=Files.createTempFile(file.getParent(),"poses-",".tmp");
        try {
            Files.write(tmp,bytes);
            try { Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch(AtomicMoveNotSupportedException ex) { Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(tmp); }
    }
    void load(Path file,String identity,Map<String,SkinAsset.Clip> clips,List<Integer> bones) throws IOException {
        if(!Files.exists(file)) return;
        byte[] bytes;
        try(var input=Files.newInputStream(file)) { bytes=input.readNBytes(2097153); }
        if(bytes.length>2097152) throw new IOException("关键帧文件过大");
        restore(new String(bytes,StandardCharsets.UTF_8),identity,clips,bones,false);
    }
    void restore(String text,String identity,Map<String,SkinAsset.Clip> clips,List<Integer> bones,boolean strict) throws IOException {
        var doc=JsonParser.parseString(text).getAsJsonObject();
        if(!identity.equals(doc.get("model").getAsString())) {
            if(strict) throw new IOException("关键帧不属于包内模型");
            return;
        }
        var data=doc.getAsJsonArray("keys");
        if(data.size()>LIMIT) throw new IOException("关键帧超过 4096 个");
        var fresh=new PoseKeys();
        for(var e:data) {
            var row=e.getAsJsonArray(); String name=row.get(0).getAsString(); var clip=clips.get(name);
            int node=row.get(1).getAsBigDecimal().intValueExact(), frame=row.get(2).getAsBigDecimal().intValueExact();
            if((row.size()!=9 && row.size()!=10 && row.size()!=14) || clip==null || !bones.contains(node) || frame<0 || frame>clip.intervals()) throw new IOException("关键帧与骨架不符");
            Offset v=Offset.ZERO;
            for(int i=0;i<6;i++) {
                int n=row.get(i+3).getAsBigDecimal().intValueExact(); v=v.change(i,n);
                if(v.values()[i]!=n) throw new IOException("关键帧超出可编辑范围");
            }
            if(row.size()>=10) v=v.style(Ease.valueOf(row.get(9).getAsString()));
            if((v.ease==Ease.BEZIER)!=(row.size()==14)) throw new IOException("曲线控制点数量不符");
            if(row.size()==14) v=v.bend(new Handles(row.get(10).getAsBigDecimal().intValueExact(),row.get(11).getAsBigDecimal().intValueExact(),
                row.get(12).getAsBigDecimal().intValueExact(),row.get(13).getAsBigDecimal().intValueExact()));
            if(strict && fresh.keys(name,node).containsKey(frame)) throw new IOException("包内关键帧重复");
            fresh.put(name,node,frame,v);
        }
        var stack=new HashMap<Target,Layer>();
        if(doc.has("layers")) for(var e:doc.getAsJsonArray("layers")) {
            var row=e.getAsJsonArray(); String clip=row.get(0).getAsString(),source=row.get(2).getAsString();
            int index=row.get(1).getAsBigDecimal().intValueExact();
            if(!clips.containsKey(clip) || !clips.containsKey(source) || clip.equals(source) || index<0 || index>=SLOTS || row.size()>4+bones.size()) throw new IOException("动作层无效");
            var mask=new HashSet<Integer>();
            for(int i=4;i<row.size();i++) mask.add(row.get(i).getAsBigDecimal().intValueExact());
            if(!bones.containsAll(mask) || stack.put(new Target(clip,index),new Layer(source,mask,row.get(3).getAsBigDecimal().intValueExact()))!=null) throw new IOException("分层骨骼不符或重复");
        }
        layers=Map.copyOf(stack); clipboard=List.of();
        tracks=fresh.tracks; count=fresh.count; undo.clear(); redo.clear(); lastGesture=null;
    }
}
