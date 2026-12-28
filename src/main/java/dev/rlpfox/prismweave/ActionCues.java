package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.util.*;

/** 每个槽按实际播放的动作名索引；不可变快照也可直接交给后台保存。 */
record ActionCues(Map<String,Cue> unreal, Map<String,Cue> unity) {
    static final ActionCues EMPTY = new ActionCues(Map.of(),Map.of());
    ActionCues { unreal=Map.copyOf(unreal); unity=Map.copyOf(unity); }
    enum Finish {
        ORIGINAL("原材质"), ICE("冰蓝流光"), EMBER("熔金流光"), STEEL("抛光金属");
        final String label;
        Finish(String label) { this.label=label; }
    }
    enum Window {
        FULL("全段",0,1), FIRST("前半段",0,.5), CENTER("中间一半",.25,.75), LAST("后半段",.5,1);
        final String label;
        final double start,end;
        Window(String label,double start,double end) { this.label=label; this.start=start; this.end=end; }
        double progress(double phase) { return phase<start || phase>end ? -1 : (phase-start)/(end-start); }
    }
    static final int MAX_ANCHORS=4;
    enum Effect {
        ORIGINAL("原轨迹"), FROST("冰环"), SPARK("焰雨"), VORTEX("紫星螺旋");
        final String label;
        Effect(String label) { this.label=label; }
    }
    enum Size {
        NORMAL("标准",1), LARGE("放大",1.5f), SMALL("缩小",.6f);
        final String label;
        final float scale;
        Size(String label,float scale) { this.label=label; this.scale=scale; }
    }
    record PointFx(boolean on,Effect effect,Size size,Window window) {
        static final PointFx DEFAULT=new PointFx(true,Effect.ORIGINAL,Size.NORMAL,Window.FULL);
        double progress(double segment) { return on?window.progress(segment):-1; }
        PointFx change(String command) {
            return switch(command) {
                case "pointOn" -> new PointFx(!on,effect,size,window);
                case "pointEffect" -> new PointFx(on,Effect.values()[(effect.ordinal()+1)%Effect.values().length],size,window);
                case "pointSize" -> new PointFx(on,effect,Size.values()[(size.ordinal()+1)%Size.values().length],window);
                case "pointWindow" -> new PointFx(on,effect,size,Window.values()[(window.ordinal()+1)%Window.values().length]);
                default -> throw new IllegalArgumentException("未知挂点设置");
            };
        }
    }
    record Cue(Finish finish,boolean particles,List<Integer> anchors,Window window,List<PointFx> effects) {
        Cue {
            anchors=List.copyOf(anchors);
            effects=List.copyOf(effects);
            if(effects.size()!=anchors.size()) throw new IllegalArgumentException("挂点与特效数量不一致");
            if(anchors.isEmpty() || anchors.size()>MAX_ANCHORS || new HashSet<>(anchors).size()!=anchors.size() || anchors.stream().anyMatch(id->id< -1))
                throw new IllegalArgumentException("每段需有 1～4 个不同挂点");
        }
        Cue(Finish finish,boolean particles,int bone,Window window) { this(finish,particles,List.of(bone),window); }
        int bone() { return anchors.getFirst(); }
        Cue(Finish finish,boolean particles,List<Integer> anchors,Window window) {
            this(finish,particles,anchors,window,Collections.nCopies(anchors.size(),PointFx.DEFAULT));
        }
        int activePoints(double progress) {
            int count=0;
            for(var fx:effects) if(fx.progress(progress)>=0) count++;
            return count;
        }
        private Cue advance(List<Integer> bones,boolean add,int index) {
            if(add && anchors.size()>=MAX_ANCHORS) throw new IllegalArgumentException("本段已满 4 个挂点");
            var next=new ArrayList<>(anchors);
            var settings=new ArrayList<>(effects);
            int start=bones.indexOf(anchors.get(index));
            for(int step=1;step<=bones.size()+1;step++) {
                int idx=(start+step)%(bones.size()+1);
                int id=idx==bones.size()?-1:bones.get(idx);
                if(anchors.contains(id)) continue;
                if(add) { next.add(id); settings.add(PointFx.DEFAULT); }
                else next.set(index,id);
                return new Cue(finish,true,next,window,settings);
            }
            throw new IllegalArgumentException("所有挂点均已使用");
        }
        static final Cue DEFAULT=new Cue(Finish.ORIGINAL,false,-1,Window.FULL);
        int style(double phase,float weight) {
            double t=window.progress(phase);
            if(t<0 || finish==Finish.ORIGINAL || weight<=0) return 0;
            double pulse=finish==Finish.STEEL?1:.35+.65*Math.sin(Math.PI*t);
            return finish.ordinal()+4*(int)Math.round(31*weight*pulse);
        }
        Cue change(String command,List<Integer> bones) {
            return change(command,bones,anchors.size()-1);
        }
        Cue change(String command,List<Integer> bones,int index) {
            return switch(command) {
                case "cueFinish" -> new Cue(Finish.values()[(finish.ordinal()+1)%Finish.values().length],particles,anchors,window,effects);
                case "cueParticles" -> new Cue(finish,!particles,anchors,window,effects);
                case "cueBone","cueAdd" -> advance(bones,command.equals("cueAdd"),index);
                case "pointOn","pointEffect","pointSize","pointWindow" -> {
                    var next=new ArrayList<>(effects);
                    next.set(index,next.get(index).change(command));
                    yield new Cue(finish,particles,anchors,window,next);
                }
                case "cueRemove" -> {
                    if(anchors.size()==1) throw new IllegalArgumentException("仅剩一个挂点，可关闭联动粒子");
                    yield new Cue(finish,particles,anchors.subList(0,anchors.size()-1),window,effects.subList(0,effects.size()-1));
                }
                case "cueWindow" -> new Cue(finish,particles,anchors,Window.values()[(window.ordinal()+1)%Window.values().length],effects);
                case "cueClear" -> DEFAULT;
                default -> throw new IllegalArgumentException("未知联动设置");
            };
        }
    }
    Map<String,Cue> side(int index) { return index==0?unreal:unity; }
    Cue get(int index,String name) { return side(index).getOrDefault(name,Cue.DEFAULT); }
    ActionCues with(int index,String name,Cue cue) {
        var map=new HashMap<>(side(index));
        if(cue.equals(Cue.DEFAULT)) map.remove(name); else map.put(name,cue);
        return index==0?new ActionCues(map,unity):new ActionCues(unreal,map);
    }
    // 同名动作在两个模型中的顺序可能相反，不能用动作序号猜挂点。
    ActionCues fill(int side,Collection<String> names,List<Integer> bones,java.util.function.IntFunction<String> boneName) {
        var known=new HashMap<String,Integer>();
        for(int id:bones) known.putIfAbsent(boneName.apply(id).toLowerCase(Locale.ROOT),id);
        var result=new HashMap<>(side(side));
        for(String name:names) {
            if(result.containsKey(name)) continue;
            String key=name.toLowerCase(Locale.ROOT).replaceFirst("^@peer/","");
            String target=switch(key) {
                case "swim" -> "tail";
                case "glide" -> side==0?"lefttip":"righttip";
                default -> "body";
            };
            int bone=known.getOrDefault(target,known.getOrDefault("body",bones.isEmpty()?-1:bones.getFirst()));
            result.put(name,new Cue(Finish.ORIGINAL,true,bone,Window.FULL));
        }
        return side==0?new ActionCues(result,unity):new ActionCues(unreal,result);
    }
    boolean enabled(int side) { return side(side).values().stream().anyMatch(Cue::particles); }
    record Sample(boolean secondary,double progress,float weight) {
        double seconds(NiagaraClip clip) { return progress*clip.duration(); }
    }
    // 同一侧只提交一份粒子，混合时沿用较强的动作；单侧特效随权重淡入淡出。
    static Sample sample(Cue primary,double phase,Cue other,double previous,float mix) {
        double a=primary.particles && mix<1?primary.window.progress(phase):-1;
        double b=other.particles && mix>0?other.window.progress(previous):-1;
        if(a>=0 && primary.activePoints(a)==0) a=-1;
        if(b>=0 && other.activePoints(b)==0) b=-1;
        if(a<0 && b<0) return null;
        boolean second=b>=0 && (a<0 || mix>.5f);
        return new Sample(second,second?b:a,(a>=0?1-mix:0)+(b>=0?mix:0));
    }
    void validate(int index,Set<String> clips,List<Integer> bones) {
        side(index).forEach((name,cue)->{
            if(!clips.contains(name)) throw new IllegalArgumentException("联动动作不存在："+name);
            for(int id:cue.anchors) if(id!=-1 && !bones.contains(id)) throw new IllegalArgumentException("联动骨骼不存在："+id);
        });
    }
    JsonObject json() {
        var out=new JsonObject();
        for(int i=0;i<2;i++) {
            var entries=new JsonArray();
            new TreeMap<>(side(i)).forEach((name,cue)->{
                var entry=new JsonObject();
                entry.addProperty("clip",name); entry.addProperty("finish",cue.finish.name());
                entry.addProperty("particles",cue.particles); entry.addProperty("bone",cue.bone());
                if(cue.anchors.size()>1) {
                    var extras=new JsonArray(); cue.anchors.stream().skip(1).forEach(extras::add);
                    entry.add("extraBones",extras);
                }
                if(cue.effects.stream().anyMatch(fx->!fx.equals(PointFx.DEFAULT))) {
                    var points=new JsonArray();
                    for(var fx:cue.effects) {
                        var point=new JsonObject();
                        point.addProperty("on",fx.on); point.addProperty("effect",fx.effect.name());
                        point.addProperty("size",fx.size.name()); point.addProperty("window",fx.window.name());
                        points.add(point);
                    }
                    entry.add("pointEffects",points);
                }
                entry.addProperty("window",cue.window.name()); entries.add(entry);
            });
            out.add(i==0?"unreal":"unity",entries);
        }
        return out;
    }
    static ActionCues parse(JsonObject doc) {
        if(!doc.has("actionCues")) return EMPTY;
        var cues=doc.getAsJsonObject("actionCues");
        return new ActionCues(read(cues,"unreal"),read(cues,"unity"));
    }
    private static Map<String,Cue> read(JsonObject object,String key) {
        var list=object.getAsJsonArray(key);
        if(list.size()>256) throw new IllegalArgumentException("联动动作过多");
        var result=new HashMap<String,Cue>();
        for(var item:list) {
            var o=item.getAsJsonObject();
            String name=o.get("clip").getAsString();
            var enabled=o.getAsJsonPrimitive("particles"); var bone=o.getAsJsonPrimitive("bone");
            if(!o.getAsJsonPrimitive("clip").isString() || name.isBlank() || name.length()>384 || !enabled.isBoolean() || !bone.isNumber())
                throw new IllegalArgumentException("联动参数无效");
            int id=Integer.parseInt(bone.getAsString());
            var anchors=new ArrayList<Integer>(); anchors.add(id);
            if(o.has("extraBones")) {
                var extra=o.getAsJsonArray("extraBones");
                if(extra.size()>=MAX_ANCHORS) throw new IllegalArgumentException("挂点过多");
                for(var value:extra) {
                    if(!value.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException("挂点编号必须为整数");
                    anchors.add(Integer.parseInt(value.getAsString()));
                }
            }
            var effects=new ArrayList<PointFx>();
            if(o.has("pointEffects")) {
                var points=o.getAsJsonArray("pointEffects");
                if(points.size()!=anchors.size()) throw new IllegalArgumentException("挂点与特效数量不一致");
                for(var itemFx:points) {
                    var point=itemFx.getAsJsonObject();
                    if(!point.getAsJsonPrimitive("on").isBoolean()) throw new IllegalArgumentException("挂点开关无效");
                    effects.add(new PointFx(point.get("on").getAsBoolean(),Effect.valueOf(point.getAsJsonPrimitive("effect").getAsString()),
                        Size.valueOf(point.getAsJsonPrimitive("size").getAsString()),Window.valueOf(point.getAsJsonPrimitive("window").getAsString())));
                }
            } else effects.addAll(Collections.nCopies(anchors.size(),PointFx.DEFAULT));
            var cue=new Cue(Finish.valueOf(o.get("finish").getAsString()),enabled.getAsBoolean(),anchors,Window.valueOf(o.get("window").getAsString()),effects);
            if(id< -1 || result.putIfAbsent(name,cue)!=null) throw new IllegalArgumentException("骨骼编号无效或动作重复");
        }
        return result;
    }
}
