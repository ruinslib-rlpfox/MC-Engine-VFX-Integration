package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.io.IOException;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.util.*;

/** 粒子材质：旧参数和字节码布局不变，光照独立上传。 */
public final class UeMaterial {
    public enum Blend { ADDITIVE, TRANSLUCENT, MASKED }
    public enum Lighting { LEGACY, UNLIT, LIT }
    private final Lighting lighting;
    private final float[] emission;
    /** 表面投光独立于材质受光。半径单位为格，强度在线性空间计算。 */
    public record BlockLight(float radius, float strength) {
        public BlockLight {
            if (!(radius >= 0 && radius <= 6 && strength >= 0 && strength <= 4))
                throw new IllegalArgumentException("投光半径应为 0～6 格，强度应为 0～4");
        }
        public boolean enabled() { return radius > 0 && strength > 0; }
    }
    private final BlockLight blockLight;
    public BlockLight blockLight() { return blockLight; }
    void writeBlockLight(ByteBuffer target) {
        target.putFloat(blockLight.radius()).putFloat(blockLight.strength()).putFloat(values[3]*values[5]).putFloat(lighting.ordinal());
        for (int i=0;i<3;i++) target.putFloat((lighting==Lighting.LIT ? emission[i] : values[i])*values[4]);
        target.putFloat(0);
    }
    static UeMaterial lantern() {
        var obj = new JsonObject();
        obj.addProperty("LightingMode", "unlit");
        obj.addProperty("BlockLightRadius", 2.75);
        obj.addProperty("BlockLightStrength", 1.45);
        return new UeMaterial(obj);
    }
    public Lighting lighting() { return lighting; }
    private final float[] spriteMotion;
    static final int LIGHT_BYTES = 64;
    void writeLighting(ByteBuffer target) {
        target.putFloat(lighting.ordinal()).putFloat(graph.baseColorRegister()).putLong(0);
        for (float v : emission) target.putFloat(v);
        for (float v : spriteMotion) target.putFloat(v);
    }
    static UeMaterial grid(Lighting mode) {
        var obj = new JsonObject();
        obj.addProperty("LightingMode", mode.name());
        return new UeMaterial(obj);
    }
    public static final UeMaterial DEFAULT = new UeMaterial(new JsonObject());
    private final Blend blend;
    private final String texture;
    private final float[] values;
    private final List<String> ignored;
    private final MaterialGraph graph;
    private final String packedJson;
    String packedJson() { return packedJson; }
    public static final int GPU_BYTES = 48 + MaterialGraph.BYTES;
    public int instructionCount() { return graph.size(); }
    public void writeGpuProgram(ByteBuffer target) {
        writeUniforms(target);
        graph.write(target);
    }

    void writeGpuProgram(ByteBuffer target,FxTimeline.Track track,int frame){
        writeUniforms(target);graph.write(target,track,frame);
    }
    public Blend blend() { return blend; }
    public String texture() { return texture; }
    public List<String> ignoredParameters() { return ignored; }
    public void writeUniforms(ByteBuffer target) {
        for (float v : values) target.putFloat(v);
    }

    @FunctionalInterface public interface Libraries {
        Reader open(String name) throws IOException;
    }
    public static UeMaterial read(Reader source) throws IOException {
        return read(source, name -> {
            var in = UeMaterial.class.getResourceAsStream("/assets/prismweave/materials/functions/" + name + ".json");
            if (in == null) throw new IOException("找不到内置函数库：" + name);
            return new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8);
        });
    }
    public static UeMaterial read(Reader source, Libraries libraries) throws IOException {
        try {
            JsonElement root = JsonParser.parseReader(source);
            if (root.isJsonArray()) {
                if (root.getAsJsonArray().size() != 1) throw new IllegalArgumentException("每次只能导入一个材质实例");
                root = root.getAsJsonArray().get(0);
            }
            JsonObject obj = root.getAsJsonObject();
            if (obj.has("Properties")) obj = obj.getAsJsonObject("Properties");
            if (!obj.has("BlockLightRadius") && !obj.has("LightingMode") && !obj.has("Graph") && !obj.has("ScalarParameterValues") && !obj.has("VectorParameterValues") && !obj.has("TextureParameterValues"))
                throw new IllegalArgumentException("缺少材质实例参数表");
            if (obj.has("Graph")) link(obj.getAsJsonObject("Graph"),libraries);
            return new UeMaterial(obj);
        } catch (RuntimeException e) {
            throw new IOException("UE 材质格式错误：" + e.getMessage(), e);
        }
    }

    private static void link(JsonObject graph, Libraries libraries) throws IOException {
        if (!graph.has("Libraries")) return;
        var imports = graph.getAsJsonArray("Libraries");
        if (imports.size() > 8) throw new IOException("每张图最多引用 8 个函数库");
        var seen = new HashSet<String>();
        var functions = graph.has("Functions") ? graph.getAsJsonObject("Functions") : new JsonObject();
        for (var entry : imports) {
            if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString()) throw new IOException("函数库名应为字符串");
            String name = entry.getAsString();
            if (!name.matches("[a-z0-9_-]{1,64}") || !seen.add(name)) throw new IOException("非法或重复函数库：" + name);
            try (var reader = libraries.open(name)) {
                var lib = JsonParser.parseReader(reader).getAsJsonObject();
                if (!lib.keySet().equals(Set.of("Format","Functions")) || !"Prism.Functions/1".equals(lib.get("Format").getAsString()))
                    throw new IllegalArgumentException("需要 Prism.Functions/1 和 Functions");
                var defs = lib.getAsJsonObject("Functions");
                for (String key : defs.keySet()) {
                    if (functions.has(key)) throw new IllegalArgumentException("函数重名：" + key);
                    if (functions.size() >= 32) throw new IllegalArgumentException("合并后最多 32 个函数");
                    functions.add(key,defs.get(key));
                }
            } catch (IOException | RuntimeException ex) {
                throw new IOException("材质函数库 " + name + "：" + ex.getMessage(),ex);
            }
        }
        graph.add("Functions",functions);
    }

    static String key(String name) {
        return name.toLowerCase(Locale.ROOT).replace(" ", "").replace("_", "");
    }
    private static Map<String, JsonElement> parameters(JsonObject obj, String type) {
        var result = new LinkedHashMap<String, JsonElement>();
        String field = type + "ParameterValues";
        if (obj.has(field)) for (JsonElement element : obj.getAsJsonArray(field)) {
            var p = element.getAsJsonObject();
            String name = p.has("ParameterInfo") ? p.getAsJsonObject("ParameterInfo").get("Name").getAsString() : p.get("ParameterName").getAsString();
            var value = Objects.requireNonNull(p.get("ParameterValue"), name);
            if (result.putIfAbsent(key(name), value) != null) throw new IllegalArgumentException("参数重名：" + name);
        }
        return result;
    }
    private static float number(JsonElement input, String name, float fallback, float min, float max) {
        if (input == null) return fallback;
        float v = input.getAsFloat();
        if (!Float.isFinite(v) || v < min || v > max) throw new IllegalArgumentException(name + " 应在 " + min + " 到 " + max + " 之间");
        return v;
    }
    private static float scalar(Map<String, JsonElement> params, String name, float fallback, float min, float max) {
        return number(params.remove(key(name)), name, fallback, min, max);
    }
    private static JsonElement take(Map<String, JsonElement> map, String... aliases) {
        for (String alias : aliases) if (map.containsKey(alias)) return map.remove(alias);
        return null;
    }
    private UeMaterial(JsonObject obj) {
        var overrides = obj.has("BasePropertyOverrides") ? obj.getAsJsonObject("BasePropertyOverrides") : obj;
        var mode = obj.has("BlendMode") ? obj.get("BlendMode") : overrides.get("BlendMode");
        String label = mode == null ? "additive" : mode.getAsString().toLowerCase(Locale.ROOT).replace("eblendmode::", "").replace("blend_", "");
        blend = switch (label) {
            case "additive" -> Blend.ADDITIVE;
            case "translucent" -> Blend.TRANSLUCENT;
            case "masked" -> Blend.MASKED;
            default -> throw new IllegalArgumentException("不支持的混合模式：" + label);
        };
        var s = parameters(obj, "Scalar");
        var v = parameters(obj, "Vector");
        var t = parameters(obj, "Texture");
        var graphScalars = new LinkedHashMap<>(s);
        var graphVectors = new LinkedHashMap<>(v);
        String modeName = obj.has("LightingMode") ? obj.get("LightingMode").getAsString() : "legacy";
        lighting = switch (modeName.toLowerCase(Locale.ROOT)) {
            case "legacy" -> Lighting.LEGACY;
            case "unlit" -> Lighting.UNLIT;
            case "lit" -> Lighting.LIT;
            default -> throw new IllegalArgumentException("未知粒子光照模式：" + modeName);
        };
        blockLight = new BlockLight(number(obj.get("BlockLightRadius"),"BlockLightRadius",0,0,6),
            number(obj.get("BlockLightStrength"),"BlockLightStrength",1,0,4));
        // 受光模式以原粒子色为默认底色，不再把它同时当成白色自发光。
        JsonElement glow = lighting == Lighting.LIT ? take(v, "emissivecolor") : null;
        var rgb = glow == null ? new JsonObject() : glow.getAsJsonObject();
        if (glow != null && !(rgb.has("R") && rgb.has("G") && rgb.has("B"))) throw new IllegalArgumentException("自发光缺少 R/G/B");
        emission = new float[]{number(rgb.get("R"),"R",0,0,64), number(rgb.get("G"),"G",0,0,64), number(rgb.get("B"),"B",0,0,64), 0};
        JsonElement color = lighting == Lighting.LIT ? take(v, "basecolor", "tintcolor", "color")
            : take(v, "emissivecolor", "tintcolor", "basecolor", "color");
        var rgba = color == null ? new JsonObject() : color.getAsJsonObject();
        if (color != null && !(rgba.has("R") && rgba.has("G") && rgba.has("B"))) throw new IllegalArgumentException("颜色缺少 R/G/B");
        var tex = take(t, "particletexture", "emissivetexture", "basecolortexture", "texture");
        if (tex != null) {
            String path = tex.isJsonObject() ? tex.getAsJsonObject().get("ObjectPath").getAsString() : tex.getAsString();
            if (obj.has("TextureMap") && obj.getAsJsonObject("TextureMap").has(path)) path = obj.getAsJsonObject("TextureMap").get(path).getAsString();
            if (!path.matches("[a-z0-9_.-]+:textures/[a-z0-9_./-]+\\.png") || path.contains("..") || path.contains("//"))
                throw new IllegalArgumentException("请在 TextureMap 中将 " + path + " 映射到 命名空间:textures/路径.png");
            texture = path;
        } else texture = null;
        float clip = number(overrides.get("OpacityMaskClipValue"), "OpacityMaskClipValue", 0.333f, 0, 1);
        float intensity = number(take(s, "emissiveintensity", "emissivestrength", "intensity"), "EmissiveIntensity", 1, 0, 256);
        values = new float[]{
            number(rgba.get("R"), "R", 1, 0, 64), number(rgba.get("G"), "G", 1, 0, 64),
            number(rgba.get("B"), "B", 1, 0, 64), number(rgba.get("A"), "A", 1, 0, 1),
            intensity, scalar(s, "Opacity", 1, 0, 1), scalar(s, "Falloff", 4, 0.01f, 64),
            blend == Blend.MASKED ? scalar(s, "OpacityMaskClipValue", clip, 0, 1) : -1,
            scalar(s, "DepthFadeDistance", 0, 0, 10000) * 0.01f, texture == null ? 0 : 1,
            scalar(s, "UTiling", 1, 0.01f, 128), scalar(s, "VTiling", 1, 0.01f, 128)
        };
        float cols=scalar(s,"SheetColumns",1,1,64),rows=scalar(s,"SheetRows",1,1,64);
        float frames=scalar(s,"SheetFrames",cols*rows,1,cols*rows);
        if(cols!=(int)cols||rows!=(int)rows||frames!=(int)frames)throw new IllegalArgumentException("序列图行、列和帧数必须为整数");
        spriteMotion=new float[]{scalar(s,"UOffset",0,-128,128),scalar(s,"VOffset",0,-128,128),
            scalar(s,"UScroll",0,-64,64),scalar(s,"VScroll",0,-64,64),cols,rows,frames,scalar(s,"SheetFPS",0,0,240)};
        if(texture==null&&(cols*rows>1||spriteMotion[0]!=0||spriteMotion[1]!=0||spriteMotion[2]!=0||spriteMotion[3]!=0))
            throw new IllegalArgumentException("偏移、滚动和序列帧需要粒子贴图");
        graph = new MaterialGraph(obj.getAsJsonObject("Graph"), graphScalars, graphVectors, texture != null);
        if (graph.baseColorRegister() != 0 && lighting != Lighting.LIT)
            throw new IllegalArgumentException("材质图的 BaseColor 输出需要 LightingMode 为 lit");
        s.keySet().retainAll(graphScalars.keySet());
        v.keySet().retainAll(graphVectors.keySet());
        var unused = new ArrayList<String>();
        unused.addAll(s.keySet()); unused.addAll(v.keySet()); unused.addAll(t.keySet());
        ignored = List.copyOf(unused);
        // 函数库已在解析阶段展开；组合包恢复时不再依赖另一台电脑的同名库。
        if (obj.has("Graph")) obj.getAsJsonObject("Graph").remove("Libraries");
        if (!obj.has("LightingMode")) obj.addProperty("LightingMode",modeName);
        packedJson = obj.toString();
    }
}
