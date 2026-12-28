package dev.rlpfox.prismweave;

import com.google.gson.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** 清单仅提供候选文件，不改写源目录，也不把 source 字段当成本机路径。 */
final class BatchShelf {
    record Entry(String name,Path path,String note,long bytes) {
        boolean usable() { return path!=null; }
        String key() { return name.toLowerCase(Locale.ROOT).replaceAll("[_-]",""); }
    }
    record Batch(int side,List<Entry> entries,int available,int pending) {}
    private Batch batch;
    private int index;
    private boolean errors;
    private static String text(JsonObject row,String key,String fallback) {
        if(!row.has(key) || !row.get(key).isJsonPrimitive()) return fallback;
        String s=row.get(key).getAsString().replaceAll("[\\p{Cntrl}§]"," ");
        return s.substring(0,Math.min(180,s.length()));
    }
    static boolean valid(Path path,long size) throws IOException {
        return Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) && size>=28 && size<=GlbAsset.MAX_BYTES && Files.size(path)==size;
    }
    // 只把自行生成的短提示交给界面，系统路径、解析器异常留在日志。
    static final class InvalidManifest extends IOException {
        InvalidManifest(String message) { super(message); }
    }
    private static int number(JsonObject obj,String key,int max) throws InvalidManifest {
        var n=obj.get(key);
        if(n!=null && n.isJsonPrimitive() && n.getAsJsonPrimitive().isNumber()) {
            String value=n.getAsString();
            if(value.matches("0|[1-9][0-9]{0,9}") && Long.parseLong(value)<=max) return Integer.parseInt(value);
        }
        throw new InvalidManifest(key+" 必须是 0～"+max+" 的整数");
    }
    private static boolean flag(JsonObject row,String key) throws InvalidManifest {
        var v=row.get(key);
        if(v==null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isBoolean())
            throw new InvalidManifest(key+" 必须是 true 或 false");
        return v.getAsBoolean();
    }
    private static void verifyCounts(JsonObject doc,JsonArray rows,int total) throws InvalidManifest {
        int success=0;
        for(int i=0;i<rows.size();i++) {
            if(!rows.get(i).isJsonObject()) throw new InvalidManifest("第 "+(i+1)+" 项不是对象");
            try { if(flag(rows.get(i).getAsJsonObject(),"ok")) success++; }
            catch(InvalidManifest ex) { throw new InvalidManifest("第 "+(i+1)+" 项："+ex.getMessage()); }
        }
        if(number(doc,"success",4096)!=success || number(doc,"failed",4096)!=rows.size()-success)
            throw new InvalidManifest("成功或失败数量与明细不符");
        if(flag(doc,"cancelled")!=(total>rows.size())) throw new InvalidManifest("取消标记与未执行数量不符");
    }
    private static boolean header(Path path,long size) throws IOException {
        try(var input=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) {
            var head=java.nio.ByteBuffer.wrap(input.readNBytes(12)).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            return head.remaining()==12 && head.getInt()==0x46546c67 && head.getInt()==2 && head.getInt()==size;
        }
    }
    static Batch read(Path file) throws IOException {
        if(Files.isDirectory(file)) file=file.resolve("manifest.json");
        if(!file.getFileName().toString().equalsIgnoreCase("manifest.json") || !Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))
            throw new InvalidManifest("请拖入批次目录或 manifest.json");
        var root=file.toAbsolutePath().getParent().toRealPath();
        byte[] bytes;
        try(var in=Files.newInputStream(file)) { bytes=in.readNBytes(2097153); }
        if(bytes.length>2097152) throw new InvalidManifest("清单超过 2 MiB，请拆分批次");
        JsonObject doc;
        try {
            String json=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            doc=JsonParser.parseString(json).getAsJsonObject();
        } catch(java.nio.charset.CharacterCodingException | RuntimeException ex) {
            throw new InvalidManifest("请检查 UTF-8 编码和 JSON 结构");
        }
        boolean versioned=doc.has("format") || doc.has("version");
        if(versioned && (!"prismweave.models".equals(text(doc,"format","")) || number(doc,"version",Integer.MAX_VALUE)!=1))
            throw new InvalidManifest("仅支持 prismweave.models 第 1 版");
        int side=switch(text(doc,"engine","")) {
            case "unreal" -> 0; case "unity" -> 1; default -> throw new InvalidManifest("engine 应为 unreal 或 unity");
        };
        if(!doc.has("items") || !doc.get("items").isJsonArray()) throw new InvalidManifest("缺少 items 数组");
        var rows=doc.getAsJsonArray("items");
        int total=number(doc,"total",versioned?4096:Integer.MAX_VALUE);
        if(rows.size()>4096 || total<rows.size()) throw new InvalidManifest("清单条目数无效或超过 4096");
        if(versioned) verifyCounts(doc,rows,total);
        int ok=0;
        var list=new ArrayList<Entry>();
        for(var item:rows) {
            String name="条目 "+(list.size()+1);
            try {
                var row=item.getAsJsonObject(); name=text(row,"source",name);
                name=name.substring(name.lastIndexOf('/')+1);
                if(!row.get("ok").getAsBoolean()) {
                    list.add(new Entry(name,null,text(row,"error","导出失败"),0)); continue;
                }
                String leaf=row.get("file").getAsString();
                if(!leaf.matches("(?iu)[\\p{L}\\p{N}\\p{M}_-]{1,120}\\.glb")) throw new IOException();
                var path=root.resolve(leaf);
                long size=number(row,"bytes",GlbAsset.MAX_BYTES);
                name=leaf.substring(0,leaf.length()-4).replaceFirst("^[0-9]{4,}_","");
                if(!valid(path,size)) throw new IOException();
                if(!header(path,size)) {
                    list.add(new Entry(name,null,"GLB 文件头、版本或声明长度错误",0)); continue;
                }
                list.add(new Entry(name,path,text(row,"summary",leaf),size)); ok++;
            } catch(IOException | RuntimeException invalid) {
                list.add(new Entry(name,null,"清单异常、文件缺失或大小不符",0));
            }
        }
        return new Batch(side,List.copyOf(list),ok,total-list.size());
    }
    void install(Batch next) {
        batch=next; errors=next.available==0; index=-1; step(1);
    }
    List<Entry> entries() { return batch==null?List.of():batch.entries; }
    void clear() { batch=null; index=-1; errors=false; }
    Entry selected() { return batch==null || index<0?null:batch.entries.get(index); }
    int position() { return Math.max(0,index); }
    void select(int pos) {
        if(pos>=0 && pos<entries().size()) { index=pos; errors=!selected().usable(); }
    }
    String label() {
        if(batch==null) return "拖入清单";
        var e=selected();
        return e==null?"没有条目":(index+1)+"/"+batch.entries.size()+" "+(errors?"异常 ":"")+e.name;
    }
    String stats() {
        if(batch==null) return "尚未导入";
        return "可选 "+batch.available+" 异常 "+(batch.entries.size()-batch.available)+" 未执行 "+batch.pending;
    }
    String step(int delta) {
        if(batch==null) return "先拖入清单或批次文件夹";
        int n=batch.entries.size();
        for(int i=0;i<n;i++) {
            index=Math.floorMod(index+delta,n);
            var e=selected(); if(e.usable()!=errors) return e.note;
        }
        return "没有可选条目";
    }
    String toggle() {
        if(batch==null || batch.entries.isEmpty()) return "没有条目";
        if(!errors && batch.available==batch.entries.size()) return "没有异常项";
        if(errors && batch.available==0) return "没有可加载的模型";
        errors=!errors; index=-1; return step(1);
    }
    String match(BatchShelf other) {
        var source=selected();
        if(source==null || !source.usable() || other.batch==null || source.key().isEmpty()) return "请先选好来源并导入另一侧清单";
        int found=-1;
        for(int i=0;i<other.batch.entries.size();i++) {
            var e=other.batch.entries.get(i);
            if(!e.usable() || !e.key().equals(source.key())) continue;
            if(found>=0) return "另一侧有重名项，请手动选择";
            found=i;
        }
        if(found<0) return "另一侧没有同名模型";
        other.index=found; other.errors=false; return "已配对："+source.name;
    }
}
