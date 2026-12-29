package dev.rlpfox.prismweave;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import dev.rlpfox.prismweave.PrismResourceManager.Composite;
import dev.rlpfox.prismweave.PrismResourceManager.Invalid;
import static dev.rlpfox.prismweave.PrismResourceManager.MANIFEST;

/** 单文件传输只接收本模组导出的扁平目录；不把压缩包路径直接用于任意文件写入。 */
final class PrismArchive {
    private PrismArchive() {}
    static final int MAX_MIB=2*(GlbAsset.MAX_BYTES/GlbInput.MIB)+76;
    private static final int MAX_BYTES=MAX_MIB*GlbInput.MIB;
    private static final Map<String,Integer> LIMITS=limits();
    private static Map<String,Integer> limits() {
        var files=new LinkedHashMap<String,Integer>();
        files.put(MANIFEST,PrismResourceManager.MAX_MANIFEST_BYTES);
        for(String side:List.of("unreal","unity")) {
            files.put(side+".glb",GlbAsset.MAX_BYTES);
            files.put(side+"_poses.json",2*1024*1024);
            files.put(side+"_preview.csv",ParticleTake.TABLE_LIMIT);
            files.put(side+"_particle.json",ParticleTake.MATERIAL_LIMIT);
            files.put(side+"_particle.png",ParticleTake.PNG_LIMIT);
        }
        return Collections.unmodifiableMap(files);
    }
    static boolean accepts(Path file) {
        return file!=null && file.getFileName()!=null && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".prismpack");
    }
    static Path exports() { return PrismResourceManager.packs().resolveSibling("exports"); }
    static Path export(Path directory,String name,InputStream ue,InputStream unity,ActionCues cues,Map<Integer,ParticleTake> takes,
                       Map<Integer,PrismResourceManager.Snapshot> states,PrismResourceManager.TextureSource textures) throws IOException {
        Files.createDirectories(directory);
        Path scratch=Files.createTempDirectory(directory,".export-");
        Path source=null;
        Path temp=scratch.resolve("transfer.tmp");
        try {
            var entry=PrismResourceManager.save(scratch,name,ue,unity,cues,takes,states,textures);
            source=entry.manifest().getParent();
            try(var out=new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(temp,StandardOpenOption.CREATE_NEW)))) {
                out.setLevel(Deflater.BEST_SPEED);
                for(String key:LIMITS.keySet()) {
                    Path file=source.resolve(key);
                    if(Files.notExists(file)) continue;
                    out.putNextEntry(new ZipEntry(key));
                    try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)) { in.transferTo(out); }
                    out.closeEntry();
                }
            }
            String stamp=java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            Path target=directory.resolve("Prism-"+stamp+"-"+UUID.randomUUID().toString().substring(0,8)+".prismpack");
            return Files.move(temp,target);
        } finally {
            if(source!=null) discard(source);
            Files.deleteIfExists(temp);
            Files.deleteIfExists(scratch);
        }
    }
    // 文件头声明的大小不可信；读出时再逐项计数，并校验校验和。
    private static void unpack(Path file,Path stage) throws IOException {
        if(!accepts(file) || !Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) || Files.size(file)>MAX_BYTES)
            throw new Invalid("请选择不超过 "+MAX_MIB+" MiB 的 .prismpack 文件");
        try(var zip=new ZipFile(file.toFile())) {
            if(zip.size()>LIMITS.size()) throw new Invalid("组合包文件过多");
            var entries=zip.entries();
            var seen=new HashSet<String>();
            byte[] buffer=new byte[65536];
            while(entries.hasMoreElements()) {
                var entry=entries.nextElement(); String key=entry.getName();
                Integer limit=LIMITS.get(key);
                if(limit==null || !seen.add(key)) throw new Invalid("组合包含未识别路径或重复文件");
                if(entry.getSize()<=0 || entry.getSize()>limit) throw new Invalid("文件大小异常："+key);
                var crc=new CRC32(); int size=0;
                try(var in=zip.getInputStream(entry); var out=Files.newOutputStream(stage.resolve(key),StandardOpenOption.CREATE_NEW)) {
                    for(int n;(n=in.read(buffer))!=-1;) {
                        size+=n;
                        if(size>limit) throw new Invalid("解压内容超出上限："+key);
                        crc.update(buffer,0,n); out.write(buffer,0,n);
                    }
                }
                if(size!=entry.getSize() || crc.getValue()!=entry.getCrc()) throw new Invalid("文件校验失败："+key);
            }
            if(!seen.contains(MANIFEST)) throw new Invalid("单文件包缺少组合包清单");
        } catch(ZipException | EOFException damaged) { throw new Invalid("组合包损坏或未传输完整"); }
    }
    static Composite stage(Path library,Path archive) throws IOException {
        Files.createDirectories(library);
        Path stage=Files.createTempDirectory(library,".import-");
        try {
            unpack(archive,stage);
            var pack=PrismResourceManager.readComposite(stage.resolve(MANIFEST));
            if(pack.states().size()!=2 || !pack.pair().unreal().equals(pack.root().resolve("unreal.glb"))
                || !pack.pair().unity().equals(pack.root().resolve("unity.glb"))) throw new Invalid("请选择游戏导出的完整单文件包");
            return pack;
        } catch(IOException | RuntimeException error) { discard(stage); throw error; }
    }
    // 解析完整模型并验证动作后才让组合包库看到它。
    static PrismResourceManager.Pair publish(Composite pack) throws IOException {
        Path target=pack.root().resolveSibling("pair-"+System.currentTimeMillis()+"-"+UUID.randomUUID());
        Files.move(pack.root(),target);
        return new PrismResourceManager.Pair(target.resolve("unreal.glb"),target.resolve("unity.glb"));
    }
    static void discard(Path directory) {
        try {
            for(String key:LIMITS.keySet()) Files.deleteIfExists(directory.resolve(key));
            Files.deleteIfExists(directory);
        } catch(IOException error) {
            org.slf4j.LoggerFactory.getLogger("PrismMesh").warn("无法清理组合包临时目录 {}",directory,error);
        }
    }
}
