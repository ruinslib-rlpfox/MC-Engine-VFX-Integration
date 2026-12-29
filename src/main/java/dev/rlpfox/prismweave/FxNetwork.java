package dev.rlpfox.prismweave;

import java.util.*;
import static dev.rlpfox.prismweave.FxTimeline.*;
import static dev.rlpfox.prismweave.FxPatch.Node.*;

/** 先构造有向无环的事件森林，再按源到接收器的顺序分配槽。独奏仍需模拟不可见的上游。 */
final class FxNetwork {
    record Run(int id,Track track,EmitterSettings config,int parent,int start,int end,boolean visible,boolean publishes){
        boolean linked(){return parent>=0||publishes;}
        boolean covers(int frame){return frame>=start&&frame<end;}
        int mask(){return parent<0?0:1<<track.patch().event().ordinal();}
    }
    final List<Run> runs;
    final Peak peak;
    private final UeMaterial[] linkedMaterials;
    UeMaterial material(Run run,UeMaterial fallback){
        var compiled=linkedMaterials[run.id];var t=run.track;
        return compiled!=null?compiled:t.patch().material(t.material(),fallback);
    }
    // 拖线时只检查拓扑和片段，不分配粒子槽，也不编译材质。改一条边可能使下游超过四跳。
    static void routes(List<Track> tracks,int[] depth,int[] root){
        int n=tracks.size();
        for(int i=0;i<n;i++){
            int seen=0,j=i;
            while(true){
                if(j>=n||(seen&(1<<j))!=0)throw new IllegalArgumentException("第 "+(i+1)+" 轨的事件来源不存在或连成了环");
                seen|=1<<j;
                int parent=tracks.get(j).patch().source();if(parent<0)break;
                if(++depth[i]>EventRoute.MAX_HOPS)throw new IllegalArgumentException("事件最多传递四跳");j=parent;
            }
            root[i]=j;
            var t=tracks.get(i);int src=t.patch().source();
            if(src>=0){var s=tracks.get(src);
                if(t.end()<=s.start()||s.end()<=t.start())throw new IllegalArgumentException("事件两端的片段必须有重叠："+s.name()+" → "+t.name());
                if(t.patch().event()==ParticleEvents.Trigger.Collision&&!s.doc().values().has("collision"))throw new IllegalArgumentException("请先在来源轨「"+s.name()+"」启用碰撞");
            }
        }
    }
    FxNetwork(FxTimeline p,boolean original){
        var tracks=p.tracks();int n=tracks.size();int[] depth=new int[n],root=new int[n],end=new int[n];
        routes(tracks,depth,root);linkedMaterials=new UeMaterial[n];
        boolean[] allowed=new boolean[n],needed=new boolean[n];var order=new ArrayList<Integer>();
        for(int i=0;i<n;i++){
            var t=tracks.get(i);t.doc().check();order.add(i);
            if(!t.patch().chain().isEmpty()){
                var compiled=t.patch().material(t.material(),UeMaterial.DEFAULT);
                // 未绑定时的星雨材质来自资源包，仍在播放时按实际资源拼接。
                if(t.material()!=null)linkedMaterials[i]=compiled;
            }
        }
        order.sort(Comparator.comparingInt(i->depth[i]));
        for(int i:order){
            var t=tracks.get(i);int src=t.patch().source();
            allowed[i]=!t.mute()&&(src<0?t.patch().has(SPAWN):allowed[src]);
            if(allowed[i]&&p.enabled(t)){
                for(int j=i;j>=0;j=tracks.get(j).patch().source())needed[j]=true;
                end[root[i]]=Math.max(end[root[i]],t.end());
            }
        }
        var list=new ArrayList<Run>();var configs=new EmitterSettings[n];
        for(int i:order)if(needed[i]){
            var t=tracks.get(i);var patch=t.patch();int src=patch.source();var e=patch.emitter(t,original);var b=e.events();
            var triggers=EnumSet.noneOf(ParticleEvents.Trigger.class);triggers.addAll(b.triggers());boolean sends=false;
            for(int j=0;j<n;j++)if(needed[j]&&tracks.get(j).patch().source()==i){triggers.add(tracks.get(j).patch().event());sends=true;}
            if(sends)b=new ParticleEvents(triggers,b.count(),b.lifetime(),b.minSpeed(),b.speed(),b.spread(),b.gravity(),b.size(),b.color(),triggers.size(),b.count()==0);
            int slots=src<0?e.capacity():configs[src].capacity()*configs[src].events().queueSize();
            if(slots>65536)throw new IllegalArgumentException("事件接收轨「"+t.name()+"」超过 65536 槽，请降低上游速率");
            var config=new EmitterSettings(slots,e.seed(),e.lifetime(),e.radius(),e.speed(),e.spread(),e.gravity(),e.drag(),e.vortex(),e.size(),e.spin(),e.physics(),e.scripts(),b,e.mesh(),src<0?e.rate():0);
            ParticleSimulation.cost(config,List.of()).validate();configs[i]=config;
            list.add(new Run(i,t,config,src,tracks.get(root[i]).start(),end[root[i]],p.enabled(t),sends));
        }
        runs=List.copyOf(list);Peak high=new Peak(0,0,0,0);
        for(var r:runs){var sum=ParticleResourceScheduler.Demand.ZERO;
            for(var q:runs)if(q.covers(r.start))sum=sum.plus(ParticleSimulation.demand(q.config));
            if(!sum.fits())throw new IllegalArgumentException("第 "+r.start+" 帧并发量超限，请错开轨道或降低速率");
            high=new Peak(Math.max(high.tracks(),sum.emitters()),Math.max(high.slots(),sum.slots()),Math.max(high.sprites(),sum.sprites()),Math.max(high.bytes(),sum.bytes()));
        }
        peak=high;
    }
}
