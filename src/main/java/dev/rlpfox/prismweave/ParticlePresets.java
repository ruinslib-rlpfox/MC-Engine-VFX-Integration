package dev.rlpfox.prismweave;

import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import static dev.rlpfox.prismweave.PrismWeave.id;

/** 解析只在资源准备阶段执行。按键取得同一代只读数据，不在游戏线程打开资源包。 */
final class ParticlePresets extends SimplePreparableReloadListener<ParticlePresets.Data> {
    record Data(Map<String,PrismAssets.Effect> effects, NiagaraClip clip, UeMaterial material, Map<Integer,ParticleTake> linked) {}
    private static volatile Data current=new Data(Map.of(),null,null,Map.of());
    static Data current() { return current; }
    static void register(AddClientReloadListenersEvent event) {
        event.addListener(id("particle_presets"),new ParticlePresets());
    }
    private static void validate(ResourceManager manager,UeMaterial material) throws IOException {
        if (!material.ignoredParameters().isEmpty()) LoggerFactory.getLogger("PrismGraph").warn("未映射的材质参数：{}", material.ignoredParameters());
        if (material.texture()!=null && manager.getResource(Identifier.parse(material.texture())).isEmpty())
            throw new IOException("找不到粒子贴图："+material.texture());
    }
    @Override protected Data prepare(ResourceManager manager,ProfilerFiller profiler) {
        var effects=new HashMap<String,PrismAssets.Effect>();
        for(String name:new String[]{"emitter","star_rain","manta"}) {
            try {
                var effect=PrismAssets.load("prism/effects/"+name+".json",path->manager.openAsReader(id(path)));
                validate(manager,effect.material());
                effects.put(name,effect);
            } catch(IOException | RuntimeException ex) {
                LoggerFactory.getLogger("PrismGraph").warn("粒子预设读取失败：{}",name,ex);
            }
        }
        UeMaterial material=null;
        try(var reader=manager.openAsReader(id("materials/particle.json"))) {
            var parsed=UeMaterial.read(reader,name->manager.openAsReader(id("materials/functions/"+name+".json")));
            validate(manager,parsed);
            material=parsed;
        } catch(IOException | RuntimeException ex) {
            LoggerFactory.getLogger("PrismGraph").warn("快照材质读取失败",ex);
        }
        NiagaraClip clip=null;
        try(var reader=manager.openAsReader(id("niagara/preview.csv"))) {
            clip=NiagaraClip.read(reader);
        } catch(IOException | RuntimeException ex) {
            LoggerFactory.getLogger("PrismGraph").warn("资源包快照读取失败，仍可使用本地粒子表",ex);
        }
        var linked=new HashMap<Integer,ParticleTake>();
        var folder=net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get().resolve("prismweave");
        for(int side=0;side<2;side++) {
            String key=side==0?"unreal_preview":"unity_preview";
            try {
                var take=ParticleTake.load(folder,key,null,material);
                validate(manager,take.material());
                linked.put(side,take);
            } catch(IOException | RuntimeException ex) {
                LoggerFactory.getLogger("PrismGraph").warn("模型联动粒子不可用：{}",key,ex);
            }
        }
        return new Data(Map.copyOf(effects),clip,material,Map.copyOf(linked));
    }
    @Override protected void apply(Data fresh,ResourceManager manager,ProfilerFiller profiler) { current=fresh; }
}
