package dev.rlpfox.prismweave;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/** 文件名只包含内容指纹和安全显示名，不依赖原文件位置或外部清单。仅在后台线程读写。 */
final class ModelLibrary {
    private static final Pattern FILE=Pattern.compile("([0-9a-f]{64})__([\\p{L}\\p{N}\\p{M}_ .-]{1,48})\\.glb");
    private final Path root;
    ModelLibrary(Path root) { this.root=root; }
    private Path folder(int side) throws IOException {
        var dir=root.resolve(side==0?"unreal":"unity");
        if(Files.isSymbolicLink(root) || Files.isSymbolicLink(dir)) throw new IOException("素材目录不能是链接");
        Files.createDirectories(dir); return dir;
    }
    static String title(String name) {
        var match=FILE.matcher(name);
        if(match.matches()) return match.group(2);
        String clean=name.replaceFirst("(?i)\\.glb$","").replaceAll("[^\\p{L}\\p{N}\\p{M}_ .-]","_").strip();
        return clean.isEmpty()?"模型":clean.substring(0,clean.offsetByCodePoints(0,Math.min(48,clean.codePointCount(0,clean.length()))));
    }
    BatchShelf.Batch read(int side) throws IOException {
        var entries=new ArrayList<BatchShelf.Entry>();
        try(var files=Files.newDirectoryStream(folder(side),"*.glb")) {
            for(var file:files) {
                var m=FILE.matcher(file.getFileName().toString());
                if(!m.matches() || !Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) continue;
                long bytes=Files.size(file);
                if(!BatchShelf.valid(file,bytes)) continue;
                if(entries.size()>=4096) throw new IOException("单侧素材超过 4096 份");
                entries.add(new BatchShelf.Entry(m.group(2),file,"素材库 · "+m.group(1).substring(0,8)+" · "+Math.ceilDiv(bytes,1024)+" KiB",bytes));
            }
        }
        entries.sort(Comparator.comparing(BatchShelf.Entry::name,String.CASE_INSENSITIVE_ORDER).thenComparing(BatchShelf.Entry::path));
        return new BatchShelf.Batch(side,List.copyOf(entries),entries.size(),0);
    }
    static final List<String> CATEGORIES=List.of("未分类","角色","道具","建筑","载具","场景","其他");
    record Tag(int category,boolean favorite) {
        static final Tag NONE=new Tag(0,false);
        String label() { return (favorite?"★ ":"")+CATEGORIES.get(category); }
    }
    private static String key(BatchShelf.Entry entry) { return entry.path().getFileName().toString().substring(0,64); }
    record Tags(Map<String,Tag> data) {
        Tag get(BatchShelf.Entry entry) { return data.getOrDefault(key(entry),Tag.NONE); }
    }
    Tags tags(int side) throws IOException {
        var file=folder(side).resolve("categories.json");
        var map=new HashMap<String,Tag>();
        if(Files.notExists(file,LinkOption.NOFOLLOW_LINKS)) return new Tags(Map.of());
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) throw new IOException("分类文件异常");
        try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)) {
            var bytes=in.readNBytes(1048577); if(bytes.length>1048576) throw new IOException("分类文件过大");
            var doc=com.google.gson.JsonParser.parseString(new String(bytes,java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            for(var e:doc.entrySet()) {
                int v=e.getValue().getAsBigDecimal().intValueExact();
                if(!e.getKey().matches("[a-f0-9]{64}") || v<0 || v>=2*CATEGORIES.size()) throw new IOException("分类数据异常");
                map.put(e.getKey(),new Tag(v/2,v%2==1));
            }
        }
        return new Tags(Map.copyOf(map));
    }
    Tags tag(int side,BatchShelf.Entry entry,Tag tag) throws IOException {
        var dir=folder(side);
        if(!dir.equals(entry.path().getParent()) || !BatchShelf.valid(entry.path(),entry.bytes())) throw new IOException("素材已变化");
        var data=new TreeMap<>(tags(side).data);
        if(tag.equals(Tag.NONE)) data.remove(key(entry)); else data.put(key(entry),tag);
        var doc=new com.google.gson.JsonObject();
        data.forEach((k,v)->doc.addProperty(k,v.category*2+(v.favorite?1:0)));
        var tmp=Files.createTempFile(dir,"tags-",".tmp"); var file=dir.resolve("categories.json");
        try {
            Files.writeString(tmp,doc.toString());
            if(Files.size(tmp)>1048576) throw new IOException("分类文件过大");
            try { Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch(AtomicMoveNotSupportedException ex) { Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(tmp); }
        return new Tags(Map.copyOf(data));
    }
    // 逻辑文件夹：不改变 GLB 的实际路径、分类、缩略图缓存和关键帧身份。
    record Folders(List<String> names,Map<String,String> members) {
        static final Folders EMPTY=new Folders(List.of(),Map.of());
        String of(BatchShelf.Entry e) { return members.getOrDefault(key(e),""); }
        private static void checkName(String name) throws IOException {
            if(!name.matches("[\\p{L}\\p{N}\\p{M}_ -]{1,20}") || name.isBlank() || !name.equals(name.strip()) || name.equals("全部") || name.equals("根目录"))
                throw new IOException("名称限 1–20 个文字、数字、空格、横线或下划线");
        }
        Folders change(String old,String name) throws IOException {
            if(!old.isEmpty() && !names.contains(old)) throw new IOException("文件夹不存在");
            var list=new ArrayList<>(names); var data=new TreeMap<>(members);
            if(name.isEmpty()) {
                if(old.isEmpty() || data.containsValue(old)) throw new IOException("只能删除空文件夹，请先移出素材");
                list.remove(old);
            } else {
                checkName(name);
                if(list.contains(name)) throw new IOException("已有同名文件夹");
                if(old.isEmpty()) {
                    if(list.size()>=60) throw new IOException("每侧最多 60 个文件夹");
                    list.add(name);
                } else {
                    list.set(list.indexOf(old),name);
                    data.replaceAll((k,v)->v.equals(old)?name:v);
                }
            }
            return new Folders(List.copyOf(list),Map.copyOf(data));
        }
        Folders move(Collection<String> hashes,String name) throws IOException {
            if(!name.isEmpty() && !names.contains(name)) throw new IOException("目标文件夹不存在");
            var data=new TreeMap<>(members);
            for(String hash:hashes) {
                if(!hash.matches("[a-f0-9]{64}")) throw new IOException("素材编号异常");
                if(name.isEmpty()) data.remove(hash); else data.put(hash,name);
            }
            return new Folders(names,Map.copyOf(data));
        }
    }
    Folders folders(int side) throws IOException {
        var file=folder(side).resolve("folders.json");
        if(Files.notExists(file,LinkOption.NOFOLLOW_LINKS)) return Folders.EMPTY;
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) throw new IOException("文件夹索引异常");
        try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes=in.readNBytes(1048577);
            if(bytes.length>1048576) throw new IOException("文件夹索引过大");
            var json=com.google.gson.JsonParser.parseString(new String(bytes,java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            var result=Folders.EMPTY;
            for(var item:json.entrySet()) {
                result=result.change("",item.getKey());
                var hashes=new ArrayList<String>();
                for(var h:item.getValue().getAsJsonArray()) hashes.add(h.getAsString());
                result=result.move(hashes,item.getKey());
            }
            return result;
        }
    }
    Folders saveFolders(int side,Folders next) throws IOException {
        var dir=folder(side); var file=dir.resolve("folders.json");
        var json=new com.google.gson.JsonObject();
        for(var name:next.names) json.add(name,new com.google.gson.JsonArray());
        next.members.forEach((hash,name)->json.getAsJsonArray(name).add(hash));
        var tmp=Files.createTempFile(dir,"folders-",".tmp");
        try {
            Files.writeString(tmp,json.toString());
            if(Files.size(tmp)>1048576) throw new IOException("文件夹索引过大");
            try { Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch(AtomicMoveNotSupportedException ex) { Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(tmp); }
        return next;
    }
    Folders move(int side,BatchShelf.Entry entry,String name) throws IOException {
        if(!folder(side).equals(entry.path().getParent()) || !BatchShelf.valid(entry.path(),entry.bytes())) throw new IOException("素材已变化");
        return saveFolders(side,folders(side).move(List.of(key(entry)),name));
    }
    Result drop(int side,List<Path> paths,String target) throws IOException {
        var entries=new ArrayList<BatchShelf.Entry>();
        for(var path:paths) {
            long size=0;
            if(path.getFileName()!=null && path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".glb") && Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)) size=Files.size(path);
            entries.add(new BatchShelf.Entry(title(path.getFileName()==null?"":path.getFileName().toString()),path,"",size));
        }
        var added=new ArrayList<String>();
        var result=store(side,null,entries,added);
        if(!target.isEmpty() && !added.isEmpty()) saveFolders(side,folders(side).move(added,target));
        return result;
    }
    record Source(String name,GlbAsset asset) {}
    record Result(int saved,int duplicate,int skipped) {
        String label() { return "入库 "+saved+" · 重复 "+duplicate+" · 跳过 "+skipped; }
    }
    Result store(int side,Source current,List<BatchShelf.Entry> batch) throws IOException {
        return store(side,current,batch,new ArrayList<>());
    }
    private Result store(int side,Source current,List<BatchShelf.Entry> batch,List<String> added) throws IOException {
        Path dir=folder(side);
        var known=new HashSet<String>();
        var existing=read(side);
        for(var e:existing.entries()) known.add(e.path().getFileName().toString().substring(0,64));
        int saved=0,duplicate=0,skipped=0;
        long budget=512L*1024*1024;
        for(int i=0;i<(current==null?batch.size():1);i++) {
            String name; GlbAsset model;
            if(current!=null) { name=current.name; model=current.asset; }
            else {
                var e=batch.get(i);
                try {
                    if(!e.usable() || e.bytes()>budget || !BatchShelf.valid(e.path(),e.bytes())) { skipped++; continue; }
                    budget-=e.bytes(); name=e.name();
                    try(var in=Files.newInputStream(e.path(),LinkOption.NOFOLLOW_LINKS)) {
                        model=GlbAsset.prepare(in,GlbAsset.MaterialOptions.DEFAULT);
                    }
                } catch(IOException | RuntimeException bad) { skipped++; continue; }
            }
            var hash=model.identity();
            if(known.contains(hash)) { duplicate++; continue; }
            if(existing.available()+saved>=4096) { skipped++; continue; }
            var dest=dir.resolve(hash+"__"+title(name)+".glb");
            var tmp=Files.createTempFile(dir,"import-",".tmp");
            try {
                try(var in=model.original(); var out=Files.newOutputStream(tmp)) { in.transferTo(out); }
                Files.move(tmp,dest);
                known.add(hash); added.add(hash); saved++;
            } finally { Files.deleteIfExists(tmp); }
        }
        return new Result(saved,duplicate,skipped);
    }
}
