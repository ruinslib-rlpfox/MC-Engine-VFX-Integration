package dev.rlpfox.prismweave;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.loading.FMLPaths;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** 文件读写留在后台；只有客户端线程能发起双槽切换。 */
final class PrismResourceManager {
    static final int MAX_MANIFEST_BYTES = 1_048_576;
    static final String MANIFEST = "prismweave-pack.json";
    private static final ExecutorService IO = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("prism-resource-", 0).factory());
    private static final AtomicLong TRANSACTION = new AtomicLong();
    private PrismResourceManager() {}

    record Pair(Path unreal, Path unity) {}
    record Composite(Path root, Pair pair, String name, ActionCues cues,Map<Integer,ParticleTake> particles,Map<Integer,ModelState> states) {}
    record ModelState(String config,String poses) {}
    record Snapshot(String config,String identity,PoseKeys edits) {}
    @FunctionalInterface interface TextureSource { InputStream open(String path) throws IOException; }
    private static Path texture(Path root,int side) { return root.resolve(stem(side)+"_particle.png"); }
    private static Path poses(Path root,int side) { return root.resolve(stem(side)+"_poses.json"); }
    private static Map<Integer,ModelState> states(Path root,JsonObject doc,boolean decode) throws IOException {
        var result=new HashMap<Integer,ModelState>();
        if(!doc.has("particleSides") || !doc.has("modelSettings")) throw new Invalid("第 2 版组合包缺少依赖清单");
        for(int side=0;side<2;side++) {
            var settings=doc.getAsJsonObject("modelSettings").getAsJsonObject(stem(side));
            if(settings==null || settings.toString().getBytes(StandardCharsets.UTF_8).length>65536) throw new Invalid("模型设置缺失或过大");
            GlbAsset.MaterialOptions.parse(settings,GlbAsset.MaterialOptions.DEFAULT);
            Path file=poses(root,side);
            checkFile(file,2097152);
            if(decode) try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)) {
                var bytes=in.readNBytes(2097153);
                if(bytes.length>2097152) throw new Invalid("关键帧文件过大");
                String text=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                var edit=JsonParser.parseString(text).getAsJsonObject();
                if(!edit.has("keys") || !edit.has("layers") || string(edit,"model").isEmpty()) throw new Invalid("关键帧文件不完整");
                result.put(side,new ModelState(settings.toString(),text));
            }
        }
        return Map.copyOf(result);
    }
    private static String stem(int side) { return side==0?"unreal":"unity"; }
    private static Path table(Path root,int side) { return root.resolve(stem(side)+"_preview.csv"); }
    private static Path material(Path root,int side) { return root.resolve(stem(side)+"_particle.json"); }
    private static void checkFile(Path path,int max) throws IOException {
        if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || Files.size(path)==0 || Files.size(path)>max)
            throw new Invalid("文件缺失、使用链接或大小异常："+path.getFileName());
    }
    private static Map<Integer,ParticleTake> readParticles(Path root,JsonObject doc,ActionCues cues,boolean decode) throws IOException {
        if(!doc.has("particleSides")) return Map.of(); // 旧包使用本机粒子预设。
        if(!doc.get("particleSides").isJsonArray()) throw new Invalid("粒子清单格式错误");
        var sides=new HashSet<Integer>();
        var takes=new HashMap<Integer,ParticleTake>();
        for(var key:doc.getAsJsonArray("particleSides")) {
            if(!key.isJsonPrimitive() || !key.getAsJsonPrimitive().isString()) throw new Invalid("粒子来源格式错误");
            int side=switch(key.getAsString()) {
                case "unreal" -> 0; case "unity" -> 1;
                default -> throw new Invalid("粒子来源不正确");
            };
            if(!sides.add(side)) throw new Invalid("粒子来源重复");
            var csv=table(root,side); var json=material(root,side);
            checkFile(csv,ParticleTake.TABLE_LIMIT); checkFile(json,ParticleTake.MATERIAL_LIMIT);
            boolean portable=doc.get("version").getAsInt()==2;
            String textureName=portable?string(doc.getAsJsonObject("particleTextures"),stem(side)):"";
            if(!textureName.isEmpty()) checkFile(texture(root,side),ParticleTake.PNG_LIMIT);
            if(decode) try {
                var take=ParticleTake.unpack(csv,json,side);
                if(portable && !textureName.equals(Objects.toString(take.material().texture(),""))) throw new Invalid(stem(side)+" 粒子贴图清单与材质不符");
                if(!textureName.isEmpty()) try(var in=Files.newInputStream(texture(root,side),LinkOption.NOFOLLOW_LINKS)) {
                    take=take.withTexture(in);
                }
                takes.put(side,take);
            } catch(Invalid invalid) { throw invalid; }
            catch(IOException | RuntimeException error) { throw new Invalid(stem(side)+" 粒子表、材质或贴图无效"); }
        }
        for(int side=0;side<2;side++) if(cues.enabled(side) && !sides.contains(side))
            throw new Invalid(stem(side)+" 缺少已启用的粒子");
        return Map.copyOf(takes);
    }
    record Entry(Path manifest, String name, String problem) {}
    record Catalog(List<Entry> entries, boolean limited) {}
    static final class Invalid extends IOException {
        Invalid(String reason) { super(reason); }
    }
    static Path packs() { return FMLPaths.CONFIGDIR.get().resolve("prismweave/packs"); }
    static boolean isComposite(Path path) {
        if (path == null || path.getFileName() == null) return false;
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.equals(MANIFEST) || name.endsWith(".prismpack.json");
    }

    static Composite readComposite(Path manifest) throws IOException { return readComposite(manifest,true); }
    private static Composite readComposite(Path manifest,boolean decode) throws IOException {
        if (!isComposite(manifest) || !Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS))
            throw new Invalid("请拖入 prismweave-pack.json 组合素材包");
        Path root = manifest.toAbsolutePath().getParent().toRealPath();
        byte[] raw;
        try (var input = Files.newInputStream(manifest, LinkOption.NOFOLLOW_LINKS)) {
            raw = input.readNBytes(MAX_MANIFEST_BYTES + 1);
        }
        if (raw.length > MAX_MANIFEST_BYTES) throw new Invalid("组合包清单超过 1 MiB");
        JsonObject doc;
        try {
            doc = JsonParser.parseString(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString()).getAsJsonObject();
        } catch (RuntimeException | java.nio.charset.CharacterCodingException error) {
            throw new Invalid("组合包清单不是有效的 UTF-8 JSON");
        }
        var version = doc.get("version");
        if (!"prismweave.composite".equals(string(doc, "format")) || version == null || !version.isJsonPrimitive()
            || !version.getAsJsonPrimitive().isNumber() || !Set.of("1","2").contains(version.getAsString()))
            throw new Invalid("仅支持 prismweave.composite 第 1、2 版");
        if (!doc.has("engines") || !doc.get("engines").isJsonObject()) throw new Invalid("组合包缺少 engines 对象");
        var engines = doc.getAsJsonObject("engines");
        Path unreal = child(root, engines, "unreal", "UE");
        Path unity = child(root, engines, "unity", "Unity");
        if (Files.isSameFile(unreal, unity)) throw new Invalid("UE 和 Unity 不能指向同一个文件");
        String name = string(doc, "name");
        if (name.isBlank() && root.getFileName()!=null) name = root.getFileName().toString();
        try {
            var cues=ActionCues.parse(doc);
            Map<Integer,ModelState> models=version.getAsInt()==2?states(root,doc,decode):Map.of();
            return new Composite(root,new Pair(unreal,unity),cleanName(name),cues,readParticles(root,doc,cues,decode),models);
        }
        catch(RuntimeException error) { throw new Invalid("组合包动作联动配置无效，请检查 actionCues"); }
    }

    private static String string(JsonObject object, String key) {
        var value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }

    private static Path child(Path root, JsonObject engines, String key, String label) throws IOException {
        String value = string(engines, key);
        if (value.isBlank()) throw new Invalid("缺少 " + label + " 模型路径");
        try {
            Path relative = Path.of(value);
            if (relative.getRoot()!=null || relative.getNameCount()>8 || value.contains("\\") || value.contains(":")
                || !value.toLowerCase(Locale.ROOT).endsWith(".glb")) throw new Invalid(label+" 需要包内的 .glb 相对路径");
            Path path = root;
            for (Path part : relative) {
                path = path.resolve(part);
                if (part.toString().equals("..") || Files.isSymbolicLink(path)) throw new Invalid(label+" 模型路径不能跨目录或使用链接");
            }
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new Invalid(label+" 模型不存在");
            path = path.toRealPath();
            if (!path.startsWith(root)) throw new Invalid(label+" 模型不在包内");
            long size = Files.size(path);
            if (!BatchShelf.valid(path, size)) throw new Invalid(label+" 模型大小须在 28 B～512 MiB");
            try (var in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                var head = ByteBuffer.wrap(in.readNBytes(20)).order(ByteOrder.LITTLE_ENDIAN);
                if (head.remaining()!=20 || head.getInt()!=0x46546c67 || head.getInt()!=2 || head.getInt()!=size)
                    throw new Invalid(label+" GLB 文件头、版本或长度错误");
                int json = head.getInt();
                if (json<=0 || json>Math.min(GlbInput.JSON_LIMIT,size-28) || head.getInt()!=0x4e4f534a)
                    throw new Invalid(label+" GLB 描述区无效或过大");
            }
            return path;
        } catch (Invalid invalid) { throw invalid; }
        catch (IOException | InvalidPathException error) { throw new Invalid(label+" 路径无效或无法读取"); }
    }

    private static String cleanName(String value) {
        String clean = value.replaceAll("[\\p{Cntrl}§]", " ").strip();
        return clean.isEmpty() ? "组合素材包" : clean.substring(0, clean.offsetByCodePoints(0, Math.min(80, clean.codePointCount(0,clean.length()))));
    }

    // 只复制当前已解析的原始字节，不重新打开拖入路径，也不把用户输入用作文件名。
    static Entry save(Path root, String name, InputStream ue, InputStream unity) throws IOException {
        return save(root,name,ue,unity,ActionCues.EMPTY);
    }
    static Entry save(Path root, String name, InputStream ue, InputStream unity,ActionCues cues) throws IOException {
        return save(root,name,ue,unity,cues,null);
    }
    static Entry save(Path root,String name,InputStream ue,InputStream unity,ActionCues cues,Map<Integer,ParticleTake> particles) throws IOException {
        return save(root,name,ue,unity,cues,particles,null,null);
    }
    static Entry save(Path root,String name,InputStream ue,InputStream unity,ActionCues cues,Map<Integer,ParticleTake> particles,
                      Map<Integer,Snapshot> snapshots,TextureSource textures) throws IOException {
        Files.createDirectories(root);
        Path stage = Files.createTempDirectory(root, ".saving-");
        Path target = root.resolve("pair-" + System.currentTimeMillis() + "-" + UUID.randomUUID());
        try {
            Files.copy(ue, stage.resolve("unreal.glb"));
            Files.copy(unity, stage.resolve("unity.glb"));
            var engines = new JsonObject();
            engines.addProperty("unreal", "unreal.glb"); engines.addProperty("unity", "unity.glb");
            var doc = new JsonObject();
            boolean portable=snapshots!=null;
            doc.addProperty("format", "prismweave.composite"); doc.addProperty("version", portable?2:1);
            var textureNames=new JsonObject();
            if(portable) {
                var settings=new JsonObject();
                for(int side=0;side<2;side++) {
                    var snapshot=snapshots.get(side);
                    if(snapshot==null) throw new Invalid(stem(side)+" 缺少模型设置");
                    settings.add(stem(side),JsonParser.parseString(snapshot.config()));
                    snapshot.edits().save(poses(stage,side),snapshot.identity());
                }
                doc.add("modelSettings",settings);
                doc.add("particleTextures",textureNames);
            }
            doc.addProperty("name", cleanName(name)); doc.add("engines", engines);
            if(!cues.equals(ActionCues.EMPTY)) doc.add("actionCues",cues.json());
            if(particles!=null) {
                var sides=new com.google.gson.JsonArray();
                for(int side=0;side<2;side++) if(cues.enabled(side)) {
                    var take=particles.get(side);
                    if(take==null || take.tableText()==null) throw new Invalid(stem(side)+" 没有可保存的粒子");
                    Files.writeString(table(stage,side),take.tableText(),StandardOpenOption.CREATE_NEW);
                    Files.writeString(material(stage,side),take.material().packedJson(),StandardOpenOption.CREATE_NEW);
                    String path=take.material().texture();
                    if(portable && path!=null) {
                        byte[] png;
                        if(take.spriteMap()!=null) png=take.spriteMap().png();
                        else try(var in=textures.open(path)) {
                            png=in.readNBytes(ParticleTake.PNG_LIMIT+1);
                        } catch(IOException | RuntimeException error) { throw new Invalid(stem(side)+" 无法读取粒子贴图："+path); }
                        if(png.length>ParticleTake.PNG_LIMIT) throw new Invalid("粒子贴图超过 16 MiB");
                        Files.write(texture(stage,side),png,StandardOpenOption.CREATE_NEW);
                        textureNames.addProperty(stem(side),path);
                    }
                    sides.add(stem(side));
                }
                doc.add("particleSides",sides);
            }
            Files.writeString(stage.resolve(MANIFEST), doc.toString(), StandardOpenOption.CREATE_NEW);
            var checked = readComposite(stage.resolve(MANIFEST));
            try { Files.move(stage, target, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(stage, target); }
            return new Entry(target.resolve(MANIFEST), checked.name(), "");
        } catch (IOException | RuntimeException error) {
            try {
                for (String file : List.of(MANIFEST,"unity.glb","unreal.glb")) Files.deleteIfExists(stage.resolve(file));
                for(int side=0;side<2;side++) {
                    Files.deleteIfExists(table(stage,side)); Files.deleteIfExists(material(stage,side));
                    Files.deleteIfExists(texture(stage,side)); Files.deleteIfExists(poses(stage,side));
                }
                Files.deleteIfExists(stage);
            } catch (IOException cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
    }

    static Catalog scan(Path root) throws IOException {
        if (Files.notExists(root)) return new Catalog(List.of(), false);
        List<Path> files;
        try (var dirs = Files.list(root)) {
            files = dirs.filter(p -> !p.getFileName().toString().startsWith(".") && Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS))
                .map(p -> p.resolve(MANIFEST)).filter(p -> Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))
                .sorted(Comparator.reverseOrder()).limit(257).toList();
        }
        var entries = new ArrayList<Entry>();
        for (var file : files) {
            if (entries.size()==256) break;
            try { entries.add(new Entry(file,readComposite(file,false).name(),"")); }
            catch (IOException | RuntimeException error) {
                entries.add(new Entry(file,cleanName(file.getParent().getFileName().toString()),reason(error)));
            }
        }
        return new Catalog(List.copyOf(entries),files.size()>256);
    }

    static String reason(Throwable error) {
        return error instanceof Invalid ? error.getMessage() : "请检查组合包和读取权限";
    }
    static void submitComposite(Minecraft minecraft, Path manifest, Consumer<String> notice) {
        long token = TRANSACTION.incrementAndGet();
        if (GlbPreview.busy()) { notice.accept("正在重载，请稍候"); return; }
        boolean archive=PrismArchive.accepts(manifest);
        notice.accept(archive?"正在解包并检查依赖…":"正在检查两侧模型…");
        CompletableFuture.supplyAsync(() -> {
            try {
                if(archive) return PrismArchive.stage(packs(),manifest);
                var pack=readComposite(manifest);
                for(var take:pack.particles.values()) {
                    String texture=take.material().texture();
                    if(texture!=null && take.spriteMap()==null && minecraft.getResourceManager().getResource(net.minecraft.resources.Identifier.parse(texture)).isEmpty())
                        throw new Invalid("请先安装粒子贴图资源包："+texture);
                }
                return pack;
            }
            catch (IOException | RuntimeException error) { throw new java.util.concurrent.CompletionException(error); }
        }, IO).whenComplete((composite, error) -> minecraft.execute(() -> {
            if (token != TRANSACTION.get() || GlbPreview.busy()) {
                if(archive && composite!=null) IO.execute(()->PrismArchive.discard(composite.root()));
                return;
            }
            if (error != null) { notice.accept("组合包未加载："+reason(error.getCause())); return; }
            GlbPreview.replacePair(minecraft, composite, archive, notice);
        }));
    }
    static void cancelPending() { TRANSACTION.incrementAndGet(); }
}
