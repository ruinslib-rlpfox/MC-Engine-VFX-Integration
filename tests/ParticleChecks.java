package dev.rlpfox.prismweave;

import java.io.*;
import java.nio.*;
import java.nio.file.*;

public final class ParticleChecks {
    public static void run(Path base) throws IOException {
        PrismAssets.Source source = name -> Files.newBufferedReader(base.resolve(name));
        var old=PrismAssets.load("prism/effects/emitter.json",source);
        assert old.routes().size()==2 && old.cost().slots()==8192;
        assert old.cost().cells()==8192 && old.cost().stateBytes()==983040 : old.cost();
        var tail=ParticleSimulation.layout(old.routes().get(1).receiver());
        assert tail.events()==null && tail.bytes()==4096*64;
        var wide=ParticleSimulation.layout(old.routes().get(0).receiver());
        assert wide.staged() && wide.motion().cells()==2048 && wide.events().cells()==4096;
        assert ParticleSimulation.Grid.of(257).cells()==512;
        assert ParticleSimulation.Grid.of(65536*4).height()==1024;
        assert PrismAssets.load("prism/effects/manta.json",source).emitter().mesh().skinned();
        String manifest="prism/effects/star_rain.json";
        var stars=PrismAssets.load(manifest,source);
        assert stars.material().blend()==UeMaterial.Blend.TRANSLUCENT;
        assert stars.emitter().rate()==32.5f && stars.emitter().capacity()==41;
        assert stars.cost().sprites()==287 && stars.cost().stateBytes()==5248;
        var text=Files.readString(base.resolve("prism/particles/star_rain.json"));
        for (var space:new String[]{"minecraft","unity","unreal"}) {
            String data=text.replace("minecraft",space).replace("[0, 3.8, 0]","[1, 2, 3]").replace("32.5","0.25");
            var config=PrismAssets.load(manifest,p -> p.contains("/particles/") ? new StringReader(data) : source.open(p)).emitter();
            var b=ByteBuffer.allocate(EmitterSettings.GPU_BYTES);
            config.writeGpu(b,0,0,0,1,false,8,8,8,new int[128]);
            assert config.capacity()==1 && b.getFloat(156)==4f;
            if (space.equals("unreal")) {
                assert b.getFloat(80)==.02f && b.getFloat(84)==.03f && b.getFloat(88)==-.01f;
            } else assert b.getFloat(80)==1 && b.getFloat(84)==2 && b.getFloat(88)==(space.equals("unity")?-3:3);
        }
        for (var bad:new String[]{text.replace("minecraft","unknown"),text.replace("32.5","1e90"),text.replace("32.5","0"),
                text.replace("32.5","65536"),text.replace("412","2.5"),text.replace("color","colour")}) {
            try {
                PrismAssets.load(manifest,p -> p.contains("/particles/") ? new StringReader(bad) : source.open(p));
                throw new AssertionError("没有拒绝损坏的数据");
            } catch (IOException expected) { assert expected.getMessage().contains("star_rain"); }
        }
        try {
            PrismAssets.load("../bad.json",p -> { throw new AssertionError("不应打开非法路径"); });
            throw new AssertionError();
        } catch (IOException expected) {}
        var heavy=new ParticleResourceScheduler.Demand(3,100000,500000,50L<<20);
        var plan=ParticleResourceScheduler.plan(java.util.List.of(
            new ParticleResourceScheduler.Ticket<>("near","near",100,false,heavy),
            new ParticleResourceScheduler.Ticket<>("live","live",110,true,heavy),
            new ParticleResourceScheduler.Ticket<>("tiny","tiny",400,false,ParticleSimulation.demand(stars.emitter()))));
        assert plan.admitted().equals(java.util.Set.of("live","tiny"));
        assert plan.used().fits() && plan.used().slots()==100041 && plan.used().emitters()==4;
        assert !new ParticleResourceScheduler.Demand(1,1,1,(96L<<20)+1).fits();
        assert !new ParticleResourceScheduler.Demand(1,1,5500001,1).fits();
        assert !new ParticleResourceScheduler.Demand(97,1,1,1).fits();
        ParticleResourceScheduler.begin(3,plan);
        assert ParticleResourceScheduler.stats().waitingTrees()==1;
        assert ParticleResourceScheduler.model(6000000) && ParticleResourceScheduler.model(6000000);
        assert !ParticleResourceScheduler.model(3);
        var gov=new ParticleResourceScheduler.Governor();
        long now=1000000000L;
        assert gov.sample(now,60)==100;
        for(int i=0;i<100;i++) assert gov.sample(now+=16666667,60)==100;
        assert gov.sample(now+=150000000,60)==100;
        int budget=100;
        for(int i=0;i<240;i++) budget=gov.sample(now+=33000000,60);
        assert budget==40;
        var reduced=ParticleResourceScheduler.plan(java.util.List.of(
            new ParticleResourceScheduler.Ticket<>("near","near",1,false,heavy),
            new ParticleResourceScheduler.Ticket<>("far","far",100,false,ParticleSimulation.demand(stars.emitter()))),budget);
        assert reduced.admitted().equals(java.util.Set.of("near"));
        for(int i=0;i<800;i++) budget=gov.sample(now+=16666667,60);
        assert budget==100;
        for(int i=0;i<100;i++) budget=gov.sample(now+=33000000,60);
        assert budget<100 && gov.sample(now+=1000000000L,60)==100;
        assert gov.sample(now+=33000000,0)==100;
        for(int i=0;i<=200;i++) {
            int n=ParticleSimulation.warmSlots(old.emitter(),i);
            assert n%256==0 && n<=2048 && n>=Math.min(2048,1+(int)(i*640.0/60));
        }
        assert ParticleSimulation.warmSlots(old.emitter(),0)==256;
        assert ParticleSimulation.warmSlots(old.emitter(),192)==2048;
        var clock=new ParticleSimulation.Clock();
        for (int fps:new int[]{24,30,60,90,144,240}) {
            assert clock.advance(0,true).reset();
            int steps=0;
            for (int i=1;i<=fps*10;i++) steps+=clock.advance((double)i/fps,false).steps();
            assert steps==600 : steps;
        }
        assert clock.advance(10.25,false).steps()==8;
        assert clock.advance(10.25,false).steps()==0;
        assert clock.advance(10.25+1d/60,false).steps()==8;
        assert clock.advance(11.25+1d/60,false).steps()==8 && clock.dropped()==36;
        assert clock.advance(0,false).reset() && clock.advance(3,false).reset();
        // 250 毫秒积压 15 步，只做 4 步，下帧回到正常速度，不追赶旧帧。
        assert clock.preview(0,true,4).reset();
        assert clock.preview(.25,false,4).steps()==4 && clock.dropped()==11;
        assert clock.preview(.25+1d/60,false,4).steps()==1 && clock.dropped()==11;
        assert clock.preview(.5,false,1).steps()==1 && clock.dropped()==24;
        var settings=new PrismSettings(new java.util.Properties());
        settings.set(PrismSettings.Key.PARTICLE_FPS,90);
        settings.set(PrismSettings.Key.PARTICLE_MEMORY,384);
        for(var preset:PrismSettings.Profile.values()) {
            settings.profile(preset);
            assert preset.matches(settings.snapshot());
            assert settings.get(PrismSettings.Key.QUALITY)==0 && settings.get(PrismSettings.Key.PARTICLE_FPS)==90;
            assert settings.get(PrismSettings.Key.PARTICLE_MEMORY)==384;
        }
        ParticleResourceScheduler.limits(512,2);
        assert ParticleResourceScheduler.clipLimit()==512 && ParticleResourceScheduler.stepLimit()==2;
        var safety=ParticleResourceScheduler.guard;
        safety.frame(1,true); safety.frame(100000001,true); safety.frame(200000001,true);
        assert safety.limited() && ParticleResourceScheduler.clipLimit()==512 && ParticleResourceScheduler.stepLimit()==1;
        ParticleResourceScheduler.limits(8192,4);
        assert ParticleResourceScheduler.clipLimit()==1024;
        safety.idle();
        assert ParticleResourceScheduler.clipLimit()==8192 && ParticleResourceScheduler.stepLimit()==4;
        var folder=Files.createTempDirectory("prism-pair");
        try {
            for(var dir:new Path[]{folder,Path.of("tools")}) {
                var ue=ParticleTake.load(dir,"unreal_preview",null,null);
                var unity=ParticleTake.load(dir,"unity_preview",null,null);
                assert ue.local()==!dir.equals(folder) && unity.local()==ue.local();
                assert ue.clip().sourceSpace().equals("UE") && unity.clip().sourceSpace().equals("Unity");
                assert ue.clip().duration()==unity.clip().duration();
                assert ue.material().blend()==UeMaterial.Blend.ADDITIVE;
                assert unity.material().blend()==UeMaterial.Blend.TRANSLUCENT;
                var b=ByteBuffer.allocate(48);
                unity.material().writeUniforms(b);
                assert b.getFloat(0)==.55f && b.getFloat(16)==2 && b.getFloat(20)==.92f;
            }
            var csv=folder.resolve("unity_preview.csv");
            Files.copy(Path.of("tools/unreal_preview.csv"),csv);
            try { ParticleTake.load(folder,"unity_preview",null,UeMaterial.DEFAULT); throw new AssertionError(); }
            catch(IOException ex) { assert ex.getMessage().contains("来源不匹配"); }
            Files.copy(Path.of("tools/unity_preview.csv"),csv,StandardCopyOption.REPLACE_EXISTING);
            assert ParticleTake.load(folder,"unity_preview",null,UeMaterial.DEFAULT).material()==UeMaterial.DEFAULT;
            Files.writeString(folder.resolve("unity_preview.json"),Files.readString(Path.of("tools/unity_preview.json")).replace("0.92","2.0"));
            try { ParticleTake.load(folder,"unity_preview",null,UeMaterial.DEFAULT); throw new AssertionError(); }
            catch(IOException ex) { assert ex.getMessage().contains("unity_preview.json"); }
        } finally {
            Files.deleteIfExists(folder.resolve("unity_preview.csv"));
            Files.deleteIfExists(folder.resolve("unity_preview.json"));
            Files.delete(folder);
        }
        System.out.println("粒子独立档位、上限与降载、内置和本地双引擎轨迹与材质检查通过");
        var guard=new ParticleResourceScheduler.PreviewGuard();
        assert !guard.frame(now,true);
        assert !guard.frame(now+=300_000_000L,true) && !guard.limited();
        assert !guard.frame(now+=100_000_000L,true) && guard.limited();
        for(int i=0;i<125;i++) assert !guard.frame(now+=16_000_000L,true);
        assert !guard.limited();
        for(int i=0;i<3;i++) assert !guard.frame(now+=200_000_000L,true);
        assert !guard.frame(now+=10_000_000_000L,false) && !guard.limited();
        assert !guard.frame(now+=200_000_000L,true);
        for(int i=0;i<3;i++) assert !guard.frame(now+=200_000_000L,true);
        assert guard.frame(now+=200_000_000L,true);
        assert guard.cooling(now+4_999_999_999L) && !guard.cooling(now+5_000_000_000L);
        assert !guard.frame(now+=5_000_000_000L,true);
        for(int i=0;i<23;i++) assert !guard.frame(now+=80_000_000L,true);
        assert guard.frame(now+=80_000_000L,true);
        System.out.println("预览补步上限、丢弃积压、降载恢复、暂停隔离、连续掉帧保护和冷却检查通过");
        System.out.println("统一资产、三套坐标、资源预算、低频发射和时钟测试通过");
    }
}
