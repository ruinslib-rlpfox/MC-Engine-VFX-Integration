package dev.rlpfox.prismweave;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** 一个回放槽的本地数据。只在准备任务中读盘，材质与轨迹一起交给播放端。 */
record ParticleTake(NiagaraClip clip,UeMaterial material,boolean local,String tableText,SpriteMap spriteMap) {
    ParticleTake(NiagaraClip clip,UeMaterial material,boolean local,String tableText) { this(clip,material,local,tableText,null); }
    static final int PNG_LIMIT=16*1024*1024;
    record SpriteMap(byte[] png,GlbAsset.Image image) {}
    ParticleTake withTexture(InputStream source) throws IOException {
        byte[] bytes=source.readNBytes(PNG_LIMIT+1);
        if(bytes.length>PNG_LIMIT || bytes.length<24 || java.nio.ByteBuffer.wrap(bytes).getLong()!=0x89504e470d0a1a0aL)
            throw new IOException("需要不超过 16 MiB 的 PNG 粒子贴图");
        try(var in=new javax.imageio.stream.MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var reader=javax.imageio.ImageIO.getImageReadersByFormatName("png").next();
            try {
                reader.setInput(in,true,true);
                int w=reader.getWidth(0),h=reader.getHeight(0);
                if(w<1 || h<1 || w>4096 || h>4096) throw new IOException("粒子贴图边长超过 4096");
                var image=reader.read(0);
                var pixels=java.nio.ByteBuffer.allocateDirect(w*h*4);
                for(int y=0;y<h;y++) for(int x=0;x<w;x++) {
                    int argb=image.getRGB(x,y);
                    pixels.putInt(Integer.rotateLeft(argb,8));
                }
                var map=new SpriteMap(bytes,new GlbAsset.Image(w,h,pixels.flip().asReadOnlyBuffer()));
                return new ParticleTake(clip,material,local,tableText,map);
            } finally { reader.dispose(); }
        }
    }
    static final int TABLE_LIMIT=16*1024*1024, MATERIAL_LIMIT=1024*1024;
    private static String readTable(InputStream in) throws IOException {
        byte[] bytes=in.readNBytes(TABLE_LIMIT+1);
        if(bytes.length>TABLE_LIMIT) throw new IOException("粒子表超过 16 MiB");
        return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
    }
    // 组合包固定携带两份文件；缺失时不能偷偷使用本机同名文件或内置样例。
    static ParticleTake unpack(Path table,Path sidecar,int side) throws IOException {
        String text,json;
        try(var in=Files.newInputStream(table,java.nio.file.LinkOption.NOFOLLOW_LINKS)) { text=readTable(in); }
        try(var in=Files.newInputStream(sidecar,java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes=in.readNBytes(MATERIAL_LIMIT+1);
            if(bytes.length>MATERIAL_LIMIT) throw new IOException("粒子材质超过 1 MiB");
            json=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        }
        var clip=NiagaraClip.read(new StringReader(text));
        if(!clip.sourceSpace().equals(side==0?"UE":"Unity")) throw new IOException("粒子来源不匹配");
        var material=UeMaterial.read(new StringReader(json),name->{ throw new IOException("包内材质须内嵌函数库"); });
        return new ParticleTake(clip,material,false,text);
    }
    static ParticleTake load(Path folder,String slot,NiagaraClip fallback,UeMaterial shared) throws IOException {
        Path table=folder.resolve(slot+".csv");
        boolean local=Files.exists(table);
        NiagaraClip clip=fallback;
        String text=null;
        try {
            if(local) {
                if(!Files.isRegularFile(table) || Files.size(table)>16L*1024*1024) throw new IOException("需要不超过 16 MiB 的粒子表");
                try(var in=Files.newInputStream(table)) { text=readTable(in); }
            } else if(!slot.equals("preview")) {
                var in=ParticleTake.class.getResourceAsStream("/prismweave-import/"+slot+".csv");
                if(in==null) throw new IOException("没有找到内置样例");
                try(in) { text=readTable(in); }
            }
            if(text!=null) clip=NiagaraClip.read(new StringReader(text));
            if(clip==null) throw new IOException("资源包粒子表不可用");
            if(!slot.equals("preview") && !slot.equals(clip.sourceSpace().equals("Unity")?"unity_preview":"unreal_preview"))
                throw new IOException("来源不匹配，请核对首行引擎标记");
        } catch(IOException ex) { throw new IOException(table.getFileName()+"："+ex.getMessage(),ex); }
        Path sidecar=folder.resolve(slot+".json");
        UeMaterial material=shared;
        if(local?Files.exists(sidecar):!slot.equals("preview")) {
            try {
                String json;
                if(local) {
                    if(!Files.isRegularFile(sidecar) || Files.size(sidecar)>262144) throw new IOException("材质文件不能超过 256 KiB");
                    json=Files.readString(sidecar);
                } else try(var in=ParticleTake.class.getResourceAsStream("/prismweave-import/"+slot+".json")) {
                    if(in==null) throw new IOException("找不到样例材质");
                    json=new String(in.readAllBytes(),StandardCharsets.UTF_8);
                }
                var root=JsonParser.parseString(json);
                if(root.isJsonObject()&&FxMaterial.FORMAT.equals(FxWorkbench.str(root.getAsJsonObject(),"format"))){
                    var strict=FxWorkbench.parse(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)),262144);
                    material=FxMaterial.read(sidecar.getFileName().toString(),strict).compile();
                }else{
                    if(clip.sourceSpace().equals("Unity"))json=unityMaterial(json);
                    material=UeMaterial.read(new StringReader(json));
                }
                if(!material.ignoredParameters().isEmpty()) throw new IOException("未识别的参数："+material.ignoredParameters());
            } catch(IOException | RuntimeException ex) { throw new IOException(sidecar.getFileName()+"："+ex.getMessage(),ex); }
        }
        if(material==null) throw new IOException("缺少粒子材质，请检查资源包");
        return new ParticleTake(clip,material,local,slot.equals("preview")?null:text);
    }
    // Unity 导出的是线性浮点颜色和混合语义，不将 .mat 或 Shader Graph 当作可执行材质。
    static String unityMaterial(String text) throws IOException {
        var src=JsonParser.parseString(text).getAsJsonObject();
        if(!src.keySet().equals(Set.of("format","blend","color","intensity","opacity","falloff")) ||
           !"Prism.UnityParticle/1".equals(src.get("format").getAsString())) throw new IOException("需要 Prism.UnityParticle/1 材质");
        var tint=src.getAsJsonArray("color");
        if(tint.size()!=4) throw new IOException("color 需要 RGBA 四个分量");
        var dst=new JsonObject();
        dst.addProperty("LightingMode","unlit");
        dst.addProperty("BlendMode",switch(src.get("blend").getAsString()) {
            case "alpha" -> "translucent";
            case "additive" -> "additive";
            case "cutout" -> "masked";
            default -> throw new IOException("blend 只支持 alpha、additive 或 cutout");
        });
        var rgba=new JsonObject();
        for(int i=0;i<4;i++) rgba.add("RGBA".substring(i,i+1),tint.get(i));
        var color=new JsonObject();
        color.addProperty("ParameterName","TintColor"); color.add("ParameterValue",rgba);
        var vectors=new com.google.gson.JsonArray(); vectors.add(color);
        dst.add("VectorParameterValues",vectors);
        var scalars=new com.google.gson.JsonArray();
        for(String name:new String[]{"intensity","opacity","falloff"}) {
            var p=new JsonObject(); p.addProperty("ParameterName",name); p.add("ParameterValue",src.get(name)); scalars.add(p);
        }
        dst.add("ScalarParameterValues",scalars);
        return dst.toString();
    }
}
