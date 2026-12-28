import dev.rlpfox.prismweave.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;

/** Run separately with Gson, UeMaterial and EmitterSettings on the classpath. */
public class MaterialChecks {
    interface Read { void run() throws IOException; }
    static void reject(Read test) throws IOException {
        try { test.run(); throw new AssertionError("应当拒绝无效输入"); } catch (IOException expected) {}
    }
    static UeMaterial parse(String text) throws IOException { return UeMaterial.read(new StringReader(text)); }
    public static void main(String[] args) throws IOException {
        var base = Path.of("src/main/resources/assets/prismweave");
        ParticleChecks.run(base);
        var example = Files.readString(base.resolve("materials/particle.json"));
        var m = parse(example);
        var buf = ByteBuffer.allocate(48).order(ByteOrder.nativeOrder());
        m.writeUniforms(buf);
        assert m.blend() == UeMaterial.Blend.ADDITIVE && m.ignoredParameters().isEmpty();
        assert buf.position() == 48 && buf.getFloat(0) == 0.82f && buf.getFloat(16) == 2.6f;
        assert Math.abs(buf.getFloat(32) - 0.12f) < 1e-6 && buf.getFloat(28) < 0;
        var mapped = """
            [{"Properties":{"BasePropertyOverrides":{"BlendMode":"EBlendMode::BLEND_Masked","OpacityMaskClipValue":0.42},
              "TextureParameterValues":[{"ParameterName":"Particle Texture","ParameterValue":{"ObjectPath":"/Game/Flash.0"}}],
              "TextureMap":{"/Game/Flash.0":"example:textures/fx/flash.png"},
              "ScalarParameterValues":[{"ParameterName":"Roughness","ParameterValue":0.4}]}}]
            """;
        var mask = parse(mapped);
        mask.writeUniforms(buf.clear());
        assert mask.blend() == UeMaterial.Blend.MASKED && mask.texture().equals("example:textures/fx/flash.png");
        assert buf.getFloat(28) == 0.42f && buf.getFloat(36) == 1f && mask.ignoredParameters().contains("roughness");
        assert parse(example.replace("Additive", "Translucent")).blend() == UeMaterial.Blend.TRANSLUCENT;
        reject(() -> parse(example.replace("Additive", "Opaque")));
        reject(() -> parse(example.replace("0.88", "1e100")));
        reject(() -> parse(mapped.replace("textures/fx", "textures/..")));
        reject(() -> parse("{}"));
        var config = Files.readString(base.resolve("niagara/emitter.json"));
        var settings = EmitterSettings.read(new StringReader(config));
        assert settings.capacity() == 2048 && settings.physics().fields().size() == 3;
        assert settings.physics().collision().blocks() && settings.physics().acceleration().z() == -395;
        assert NiagaraModules.convert(new StringReader(config)).equals(settings);
        reject(() -> NiagaraModules.convert(new StringReader(config.replace("640", "65537"))));
        reject(() -> NiagaraModules.convert(new StringReader(config.replace("7321", "2.5"))));
        reject(() -> NiagaraModules.convert(new StringReader(config.replace("3.2", "0"))));
        reject(() -> NiagaraModules.convert(new StringReader(config.replace("0.66", "1.01"))));
        reject(() -> NiagaraModules.convert(new StringReader(config.replace("[0,0,1]", "[0,0,0]"))));
        reject(() -> NiagaraModules.convert(new StringReader(config.replace("Solve Forces and Velocity", "Drag"))));
        reject(() -> NiagaraModules.convert(new StringReader(config.replace("Wind Force", "Custom HLSL"))));
        reject(() -> NiagaraModules.convert(new StringReader(config.replace("Sprite Rotation Rate", "Drag"))));
        String disabled = config.replace("\"Module\":\"Wind Force\"", "\"Enabled\":false,\"Module\":\"Custom\"");
        assert NiagaraModules.convert(new StringReader(disabled)).physics().fields().size() == 2;
        String legacy = """
            {"capacity":2048,"seed":1,"lifetime":2.2,"radius":23,"speed":235,"spread":73,
             "gravity":-180,"drag":0.48,"vortex":185,"size":6.5,"spin":90}
            """;
        assert EmitterSettings.read(new StringReader(legacy)).physics().equals(ParticlePhysics.DEFAULT);
        reject(() -> EmitterSettings.read(new StringReader(legacy.replace("2048", "2.5"))));
        assert m.instructionCount() == 19;
        assert mask.instructionCount() == 0;
        var program = ByteBuffer.allocate(UeMaterial.GPU_BYTES).order(ByteOrder.nativeOrder());
        m.writeGpuProgram(program);
        assert program.position() == 1088 && program.getFloat(48) == 19 && program.getFloat(52) == 19;
        var lib = Files.readString(base.resolve("materials/functions/particle_fx.json"));
        for (var bad : new String[]{lib.replace("\"phase\"]", "\"pulse\"]"),lib.replace("\"phase\"]", "\"bad\"]"),
            lib.replace("\"Sine\"", "\"Custom\""),lib.replace("\"Sine\"", "\"Add\""),lib.replace("\"Id\":\"wave\"", "\"Id\":\"phase\"")})
            reject(() -> UeMaterial.read(new StringReader(example),n -> new StringReader(bad)));
        reject(() -> parse(example.replace("particle_fx","../particle_fx")));
        reject(() -> parse(example.replace("particle_fx","particle_fx\",\"particle_fx")));
        reject(() -> UeMaterial.read(new StringReader(example.replace("particle_fx","a\",\"b")),n -> new StringReader(lib)));
        for (var row : new String[][]{{"SmoothStep","Value","0.25","0.15625"},{"Remap","Value","2","1"},
                {"Desaturation","Color","[1,0,0]","0.3"},{"RadialMask","UV","[0.75,0.5]","0.75"},
                {"Panner","UV","[0.5,0]","0.6"}}) {
            var graph = """
                {"Graph":{"Libraries":["particle_fx"],"Nodes":[{"Id":"v","Op":"Constant","Value":%s},
                {"Id":"t","Op":"Constant","Value":1},{"Id":"out","Op":"FunctionCall","Function":"MF_%s",
                "Inputs":{"%s":"v"%s}}],"Outputs":{"Opacity":"out"}}}
                """.formatted(row[2],row[0],row[1],row[0].equals("Panner") ? ",\"Time\":\"t\"" : "");
            parse(graph).writeGpuProgram(program.clear());
            assert Math.abs(program.getFloat(80)-Float.parseFloat(row[3]))<1e-6 : row[0];
        }
        var folded = parse("""
            {"ScalarParameterValues":[{"ParameterName":"Pulse","ParameterValue":0.25}],"Graph":{"Nodes":[
             {"Id":"z","Op":"Add","Inputs":["a","b"]},{"Id":"a","Op":"ScalarParameter","Name":"Pulse"},
             {"Id":"b","Op":"ScalarParameter","Name":"Pulse"},{"Id":"unused","Op":"Custom"}],
             "Outputs":{"EmissiveColor":"z","Opacity":"z"}}}
            """);
        folded.writeGpuProgram(program.clear());
        assert folded.instructionCount() == 1 && folded.ignoredParameters().isEmpty();
        assert program.getFloat(80) == 0.5f && program.getFloat(56) == 1;
        StringBuilder nodes = new StringBuilder("{\"Id\":\"0\",\"Op\":\"Time\"}");
        for (int i=1;i<=32;i++) nodes.append(",{\"Id\":\""+i+"\",\"Op\":\"Sine\",\"Inputs\":[\""+(i-1)+"\"]}");
        reject(() -> parse("{\"Graph\":{\"Nodes\":[" + nodes + "],\"Outputs\":{\"Opacity\":\"32\"}}}"));
        var nested = """
            {"Graph":{"Functions":{
              "Scale":{"Nodes":[{"Id":"a","Op":"FunctionInput","Name":"X","Default":2},
                {"Id":"b","Op":"Multiply","Inputs":["a","a"]},
                {"Id":"out","Op":"MaterialExpressionFunctionOutput","Input":"b"}],"Outputs":{"Squared":"out","Raw":"a"}},
              "Wrap":{"Nodes":[{"Id":"a","Op":"FunctionCall","Function":"Scale","Output":"Squared"}],"Outputs":{"Result":"a"}}
            },"Nodes":[{"Id":"a","Op":"FunctionCall","Function":"Wrap"},
              {"Id":"b","Op":"FunctionCall","Function":"Scale","Output":"Squared","Inputs":{"X":"a"}}],
              "Outputs":{"EmissiveColor":"b","Opacity":"a"}}}
            """;
        var fn = parse(nested);
        fn.writeGpuProgram(program.clear());
        assert fn.instructionCount()==2 && program.getFloat(80)==16 && program.getFloat(112)==4;
        reject(() -> parse(nested.replace("\"Squared\":\"out\"","\"Other\":\"out\"")));
        reject(() -> parse(nested.replace(",\"Default\":2","")));
        reject(() -> parse(nested.replace("\"X\":\"a\"","\"Wrong\":\"a\"")));
        reject(() -> parse(nested.replace("\"Scale\",\"Output\":\"Squared\"","\"Wrap\"")));
        assert settings.scripts().instructionCount()==15 && settings.events().count()==3;
        for (String bad : new String[]{config.replace("\"Count\":3","\"Count\":9"),config.replace("\"Count\":3","\"Count\":2.5"),
            config.replace("\"Op\":\"Velocity\"","\"Op\":\"Normal\""),config.replace("\"Id\":\"launch\"","\"Id\":\"initial\""),
            config.replace("\"random\",\"lift\"","\"unknown\",\"lift\""),config.replace("\"Acceleration\":\"sway\"","\"Acceleration\":\"missing\""),
            config.replace("\"Sine\"","\"Execute\""),config.replace("\"Module\":\"Collision\"","\"Enabled\":false,\"Module\":\"Collision\"")})
            reject(() -> NiagaraModules.convert(new StringReader(bad)));
        String routeText = Files.readString(base.resolve("niagara/impact_echo.json"));
        var route = EventRoute.read(new StringReader(routeText),settings);
        assert route.mask(settings)==2 && route.receiver().capacity()==2048;
        assert route.receiver().scripts().instructionCount()==7 && route.inheritVelocity()==0.8f;
        var big = routeText.replace("LE","BE").replace("0200 0000 0200","0002 0000 0002");
        assert EventRoute.read(new StringReader(big),settings).equals(route);
        for (String bad : new String[]{routeText.replace("01 02","ff 02"),routeText.replace("01 02","01 04"),
                routeText.replace("0200 00\"","0200\""),routeText.replace("0200 00\"","0200 00 ff\""),
                routeText.replace("0200 0000","0200 0100"),routeText.replace("0200 0000","0200 0400"),
                routeText.replace("0200 0000","0700 0000"),routeText.replace("0200 0000 0200 00","0200"),
                routeText.replace("[0,1,2]","[0,1,3]"),routeText.replace("Velocity.Z","Normal.Z"),
                routeText.replace("[\"Collision\"]","[\"Death\"]"),routeText.replace("0.8,","10,"),
                routeText.replace("\"Modules\":[","\"Modules\":[{\"Module\":\"Spawn Rate\",\"Inputs\":{\"SpawnRate\":1}},")})
            reject(() -> EventRoute.read(new StringReader(bad),settings));
        String tail = Files.readString(base.resolve("niagara/afterglow.json"));
        var chain = EventRoute.chain("impact_echo",settings,name -> Files.newBufferedReader(base.resolve("niagara/"+name+".json")));
        assert chain.size()==2 && chain.get(0).equals(route) && route.receiver().events().queueSize()==2;
        var last = chain.get(1);
        assert last.mask(route.receiver())==4 && last.receiver().capacity()==4096 && last.receiver().scripts().instructionCount()==7;
        reject(() -> EventRoute.chain("impact_echo",settings,n -> new StringReader(routeText.replace("afterglow","impact_echo"))));
        reject(() -> EventRoute.chain("../invalid",settings,n -> new StringReader(routeText)));
        for (String size : new String[]{"0","5","1.5"})
            reject(() -> EventRoute.read(new StringReader(routeText.replace("\"QueueSize\":2","\"QueueSize\":"+size)),settings));
        for (String bad : new String[]{tail.replace("AwICAAAAAgAA","/wA="),tail.replace("AwICAAAAAgAA","AwI="),
                tail.replace("AACgPw==","AAAA"),tail.replace("AACgPw==","AACAfw=="),tail.replace("Death","Collision")})
            reject(() -> EventRoute.read(new StringReader(bad),route.receiver()));
        var stream = ByteBuffer.wrap(java.util.HexFormat.of().parseHex("ff030200020000000200ff")).position(1).limit(10);
        var pool = ByteBuffer.allocate(8).putInt(42).putFloat(1.25f).flip().position(4);
        var bindings = com.google.gson.JsonParser.parseString("{\"2\":\"Velocity.Z\"}").getAsJsonObject();
        var outputs = com.google.gson.JsonParser.parseString("[2,2,2]").getAsJsonArray();
        var decoded = NiagaraBytecode.decodeLegacy(stream,pool,ByteOrder.BIG_ENDIAN,bindings,outputs,"Velocity");
        assert decoded.toString().contains("Multiply") && decoded.toString().contains("1.25") && stream.position()==1 && pool.position()==4;
        if (args.length > 3) {
            var gpu = ByteBuffer.allocate(EmitterSettings.GPU_BYTES).order(ByteOrder.nativeOrder());
            last.receiver().writeGpu(gpu,0,0,0,1,false,8,8,8,new int[128]);
            gpu.putFloat(72,last.mask(route.receiver())).putFloat(76,last.inheritVelocity());
            Files.write(Path.of(args[3]),gpu.array());
        }
        if (args.length > 2) {
            var gpu = ByteBuffer.allocate(EmitterSettings.GPU_BYTES).order(ByteOrder.nativeOrder());
            route.receiver().writeGpu(gpu,0,0,0,1,false,8,8,8,new int[128]);
            gpu.putFloat(72,route.mask(settings)).putFloat(76,route.inheritVelocity());
            Files.write(Path.of(args[2]),gpu.array());
        }
        if (args.length > 1) {
            var gpu = ByteBuffer.allocate(EmitterSettings.GPU_BYTES).order(ByteOrder.nativeOrder());
            settings.writeGpu(gpu,0,0,0,1,false,8,8,8,new int[128]);
            assert gpu.position()==2688 && gpu.getFloat(1088)==84 && gpu.getFloat(2640)==2;
            Files.write(Path.of(args[1]),gpu.array());
        }
        if (args.length > 0) {
            m.writeGpuProgram(program.clear());
            Files.write(Path.of(args[0]),program.array());
        }
        System.out.println("材质节点、发射器兼容性及 Niagara 模块转换检查通过");
    }
}
