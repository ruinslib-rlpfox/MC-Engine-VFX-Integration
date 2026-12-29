package dev.rlpfox.prismweave;

import java.util.*;
import java.nio.ByteBuffer;
import static dev.rlpfox.prismweave.FxWorkbench.*;

/** 帧区间为左闭右开，关键帧时间相对片段头部。只动画局部空间与外观，不改变模拟槽布局。 */
record FxTimeline(int length,boolean loop,List<Track> tracks) {
    static final int HZ=ParticleSimulation.HZ, MAX_LENGTH=120*HZ, MAX_TRACKS=16,MAX_KEYS=256;
    enum Channel {
        SIZE("尺寸",0,8,1),GAIN("亮度",0,16,1),ALPHA("透明度",0,1,1),
        X("向东",-32,32,0),Y("向上",-32,32,0),Z("向南",-32,32,0),
        RED("红",0,8,1),GREEN("绿",0,8,1),BLUE("蓝",0,8,1),
        FLOW("流动相位",0,4,1),RIM("边缘亮度",0,4,1),DISSOLVE("溶解倍率",0,4,1),GLASS("玻璃混合",0,4,1);
        final String title; final int min,max,base;
        Channel(String title,int min,int max,int base){this.title=title;this.min=min;this.max=max;this.base=base;}
    }
    enum Ease {
        HOLD("保持"),LINEAR("线性"),SMOOTH("缓入缓出");
        final String title;Ease(String title){this.title=title;}
        float apply(float t){return switch(this){case HOLD->0;case LINEAR->t;case SMOOTH->t*t*(3-2*t);};}
    }
    record Key(Channel channel,int frame,float value,Ease ease){
        Key {
            if(frame<0||frame>=MAX_LENGTH||!(value>=channel.min&&value<=channel.max))throw new IllegalArgumentException(channel.title+" 的值须在 "+channel.min+" 到 "+channel.max+" 之间，且帧号须有效");
            Objects.requireNonNull(ease);
        }
    }
    record Pose(float x,float y,float z,float size,float gain,float alpha,float red,float green,float blue){
        private static void scale(ByteBuffer b,int offset,float multiplier){b.putFloat(offset,b.getFloat(offset)*multiplier);}
        private void color(ByteBuffer b,int i){scale(b,i,gain*red);scale(b,i+4,gain*green);scale(b,i+8,gain*blue);scale(b,i+12,alpha);}
        void apply(ByteBuffer b){
            // 与 EmitterSettings.writeGpu 共用布局；火花和主粒子一起变色、缩放、淡出。
            scale(b,64,size);color(b,112);color(b,128);scale(b,EmitterSettings.GPU_BYTES-20,size);color(b,EmitterSettings.GPU_BYTES-16);
        }
    }
    record Track(String name,Document doc,int start,int duration,boolean mute,boolean solo,List<Key> keys,FxMaterial material,FxPatch patch){
        Track(String name,Document doc,int start,int duration,boolean mute,boolean solo,List<Key> keys,FxMaterial material){this(name,doc,start,duration,mute,solo,keys,material,FxPatch.DEFAULT);}
        Track patch(FxPatch next){return new Track(name,doc,start,duration,mute,solo,keys,material,next);}
        Track {
            if(name.isBlank()||name.length()>40||name.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("轨道名须为 1 到 40 个字符");
            if(start<0||start>=MAX_LENGTH||duration<1||duration>MAX_LENGTH-start)throw new IllegalArgumentException("片段须在 0 到 120 秒内，至少一帧");
            if(keys.size()>MAX_KEYS)throw new IllegalArgumentException("每轨最多 256 个关键帧");
            keys=keys.stream().sorted(Comparator.comparing(Key::channel).thenComparingInt(Key::frame)).toList();
            Key prev=null;
            for(var k:keys){
                if(k.frame>=duration)throw new IllegalArgumentException("片段末尾还有关键帧，请先移动或删除");
                if(prev!=null&&prev.channel==k.channel&&prev.frame==k.frame)throw new IllegalArgumentException("同一通道同一帧不能重复");
                prev=k;
            }
        }
        static Track of(Document d,int duration){String s=d.source().name();return new Track(s.substring(0,Math.min(40,s.length())),d,0,duration,false,false,List.of(),null);}
        int end(){return start+duration;}
        boolean covers(int frame){return frame>=start&&frame<end();}
        Track span(int at,int len){return new Track(name,doc,at,len,mute,solo,keys,material,patch);}
        Track flags(boolean muted,boolean isolated){return new Track(name,doc,start,duration,muted,isolated,keys,material,patch);}
        Track named(String s){return new Track(s,doc,start,duration,mute,solo,keys,material,patch);}
        Track document(Document d){return new Track(name,d,start,duration,mute,solo,keys,material,patch);}
        Track bind(FxMaterial m){return new Track(name,doc,start,duration,mute,solo,keys,m,patch);}
        Track key(Channel ch,int frame,Key next){
            var list=new ArrayList<>(keys);list.removeIf(k->k.channel==ch&&k.frame==frame);
            if(next!=null)list.add(next);
            return new Track(name,doc,start,duration,mute,solo,list,material,patch);
        }
        // 关键帧按通道、帧号排序。定位首个不小于目标的键，曲线采样只需看相邻两项。
        private int lowerBound(Channel ch,int frame){
            int lo=0,hi=keys.size();
            while(lo<hi){
                int mid=(lo+hi)>>>1;var k=keys.get(mid);
                if(k.channel.ordinal()<ch.ordinal()||k.channel==ch&&k.frame<frame)lo=mid+1;
                else hi=mid;
            }
            return lo;
        }
        Key at(Channel ch,int frame){
            int i=lowerBound(ch,frame);if(i==keys.size())return null;
            var k=keys.get(i);return k.channel==ch&&k.frame==frame?k:null;
        }
        float sample(Channel ch,int frame){
            int i=lowerBound(ch,frame);
            Key right=i<keys.size()?keys.get(i):null,left=i>0?keys.get(i-1):null;
            if(right==null||right.channel!=ch)return left!=null&&left.channel==ch?left.value:ch.base;
            if(right.frame==frame||left==null||left.channel!=ch)return right.value;
            float t=(float)(frame-left.frame)/(right.frame-left.frame);
            return left.value+(right.value-left.value)*left.ease.apply(t);
        }
        Pose pose(int frame){
            return new Pose(sample(Channel.X,frame),sample(Channel.Y,frame),sample(Channel.Z,frame),sample(Channel.SIZE,frame),sample(Channel.GAIN,frame),sample(Channel.ALPHA,frame),sample(Channel.RED,frame),sample(Channel.GREEN,frame),sample(Channel.BLUE,frame));
        }
    }
    FxTimeline {
        tracks=List.copyOf(tracks);
        if(length<1||length>MAX_LENGTH)throw new IllegalArgumentException("总长须在 1 帧到 120 秒之间");
        if(tracks.isEmpty()||tracks.size()>MAX_TRACKS)throw new IllegalArgumentException("每个工程可有 1 到 16 条轨道");
        for(var t:tracks)if(t.end()>length)throw new IllegalArgumentException("片段超出总长："+t.name+"，请先增加总长或缩短片段");
    }
    static FxTimeline single(Document d){return new FxTimeline(6*HZ,true,List.of(Track.of(d,6*HZ)));}
    boolean enabled(Track t){return !t.mute&&(t.solo||tracks.stream().noneMatch(a->a.solo&&!a.mute));}
    FxTimeline replace(int i,Track t){var a=new ArrayList<>(tracks);a.set(i,t);return new FxTimeline(length,loop,a);}
    FxTimeline add(Track t){var a=new ArrayList<>(tracks);a.add(t);return new FxTimeline(length,loop,a);}
    FxTimeline remove(int i){return move(i,-1);}
    FxTimeline move(int i,int j){
        var ids=new ArrayList<Integer>();for(int k=0;k<tracks.size();k++)ids.add(k);
        int old=ids.remove(i);if(j>=0)ids.add(j,old);
        var reordered=new ArrayList<Track>();
        for(int id:ids){var t=tracks.get(id);var g=t.patch();int src=ids.indexOf(g.source());
            if(src<0&&g.source()>=0)g=g.wire(FxPatch.Node.SPAWN,null);
            reordered.add(t.patch(g.listen(src,g.event())));
        }
        return new FxTimeline(length,loop,reordered);
    }
    FxTimeline duration(int len){return new FxTimeline(len,loop,tracks);}
    FxTimeline flipLoop(){return new FxTimeline(length,!loop,tracks);}
    // 只累加真实相交的片段；取每个分量各自的峰值，串行片段不互相挤占预算。
    record Peak(int tracks,int slots,int sprites,long bytes){}
    Peak peak(boolean original){return new FxNetwork(this,original).peak;}
    static FxTimeline demo(){
        var a=Track.of(star(),240).named("星雨 · 主光").key(Channel.GAIN,0,new Key(Channel.GAIN,0,0,Ease.SMOOTH))
            .key(Channel.GAIN,30,new Key(Channel.GAIN,30,1.6f,Ease.LINEAR)).key(Channel.GAIN,180,new Key(Channel.GAIN,180,1,Ease.SMOOTH)).key(Channel.GAIN,239,new Key(Channel.GAIN,239,0,Ease.HOLD));
        var d=blank().values();d.addProperty("rate",64);d.addProperty("radius",.35);d.addProperty("size",.14);d.addProperty("lifetime",.85);
        d.add("startColor",array(.16f,1.2f,2.8f,1));d.add("endColor",array(.4f,.12f,1,0));
        var b=Track.of(convert("蓝焰",d),150).span(36,150).key(Channel.X,0,new Key(Channel.X,0,-.8f,Ease.SMOOTH))
            .key(Channel.X,149,new Key(Channel.X,149,.8f,Ease.SMOOTH)).key(Channel.ALPHA,110,new Key(Channel.ALPHA,110,1,Ease.SMOOTH)).key(Channel.ALPHA,149,new Key(Channel.ALPHA,149,0,Ease.LINEAR));
        var c=b.named("回声").span(78,150).key(Channel.X,0,new Key(Channel.X,0,.8f,Ease.SMOOTH)).key(Channel.X,149,new Key(Channel.X,149,-.8f,Ease.SMOOTH))
            .key(Channel.RED,0,new Key(Channel.RED,0,6,Ease.LINEAR)).key(Channel.GREEN,0,new Key(Channel.GREEN,0,.2f,Ease.LINEAR));
        return new FxTimeline(240,true,List.of(a,b,c));
    }
}
