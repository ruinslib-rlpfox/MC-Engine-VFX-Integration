package dev.rlpfox.prismweave;

import com.google.gson.*;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.imageio.ImageIO;

/** 只读取自包含的 glTF 2.0 二进制文件。解析、解码、动画采样全部在资源准备阶段完成。 */
final class GlbAsset {
    static final int MAX_BYTES=GlbInput.LIMIT;
    record Image(int width,int height,ByteBuffer pixels) {}
    record MaterialKey(int index,String name,boolean uv,boolean unlit,float transmission,float ior) {}
    record Part(int first,int count,int lod,ByteBuffer parameters,Image base,Image metal,Image glow,Image normal,Image ao,Image coat,Image coatRough,Image coatNormal,Image specular,Image specularColor,Image sheen,Image sheenRough,Image grain,MaterialKey key) {}
    record MaterialOptions(String packing,boolean flipNormalY) {
        static final MaterialOptions DEFAULT=new MaterialOptions("gltf",false);
        MaterialOptions { check(Set.of("gltf","orm","unity","hdrp").contains(packing),"贴图排列应为 gltf、orm、unity 或 hdrp"); }
        static MaterialOptions parse(JsonObject o,MaterialOptions fallback) {
            return new MaterialOptions(o.has("prismPacking")?o.get("prismPacking").getAsString():fallback.packing,
                o.has("prismFlipNormalY")?o.get("prismFlipNormalY").getAsBoolean():fallback.flipNormalY);
        }
    }
    private MaterialOptions options=MaterialOptions.DEFAULT;
    record Geometry(int near,int middle,int far) {
        int level(int tier) { return tier>=2 && far>0?2:tier>=1 && middle>0?1:0; }
        int cost(int tier) { return switch(level(tier)) { case 2 -> far; case 1 -> middle; default -> near; }; }
    }
    record Bounds(float[] radii,float[] low,float[] high) {}
    record Model(SkinAsset skin,List<Part> parts,int imageBytes,float previewScale,Vector3f center,Bounds bounds,Geometry geometry) {
        float radius(float frame) {
            int i=(int)frame;
            return Math.max(bounds.radii[i],bounds.radii[i+1]);
        }
    }
    // 蒙皮、帧间插值和动作融合均为非负加权平均。逐关节包围盒的最大半径可覆盖所有中间姿态。
    private static Bounds bounds(SkinAsset skin) {
        var v=skin.vertices().duplicate().order(ByteOrder.nativeOrder());
        var p=skin.poses().duplicate().order(ByteOrder.nativeOrder());
        int bones=skin.width()/3;
        var lo=new float[bones*3]; var hi=new float[bones*3];
        Arrays.fill(lo,Float.POSITIVE_INFINITY); Arrays.fill(hi,Float.NEGATIVE_INFINITY);
        for(int i=0;i<v.limit();i+=SkinAsset.STRIDE) for(int k=0;k<4;k++) {
            if(v.getFloat(i+52+4*k)<=0) continue;
            int base=3*(int)v.getFloat(i+36+4*k);
            for(int c=0;c<3;c++) {
                float x=v.getFloat(i+c*4); lo[base+c]=Math.min(lo[base+c],x); hi[base+c]=Math.max(hi[base+c],x);
            }
        }
        var out=new float[skin.height()];
        for(int f=0;f<out.length;f++) {
            double max=0;
            for(int j=0;j<bones;j++) {
                if(!Float.isFinite(lo[j*3])) continue;
                double length=0;
                for(int r=0;r<3;r++) {
                    int a=((f*bones+j)*3+r)*16;
                    double min=p.getFloat(a+12),maxAxis=min;
                    for(int c=0;c<3;c++) {
                        double x=p.getFloat(a+c*4), l=x*lo[j*3+c],h=x*hi[j*3+c];
                        min+=Math.min(l,h); maxAxis+=Math.max(l,h);
                    }
                    length+=Math.max(min*min,maxAxis*maxAxis);
                }
                max=Math.max(max,length);
            }
            out[f]=(float)(Math.sqrt(max)*1.005+.005);
        }
        return new Bounds(out,lo,hi);
    }
    private final JsonObject root;
    private final ByteBuffer bin;
    private final Map<Integer,Image> images=new HashMap<>();
    private int imageBytes;
    private static void check(boolean value,String message) { if(!value) throw new IllegalArgumentException(message); }
    private static int integer(JsonObject o,String key,int fallback) {
        return o.has(key)?o.get(key).getAsBigDecimal().intValueExact():fallback;
    }
    private static float finite(float f) { check(Float.isFinite(f) && Math.abs(f)<=1e7f,"GLB 数值超出范围"); return f; }
    private static float scalar(JsonObject o,String key,float fallback) {
        return o.has(key)?finite(o.get(key).getAsFloat()):fallback;
    }
    private static float unit(float f) { check(f>=0 && f<=1,"颜色或材质系数超出 0 到 1"); return f; }
    private static JsonObject object(JsonObject o,String key) { return o.has(key)?o.getAsJsonObject(key):new JsonObject(); }
    private static JsonArray array(JsonObject o,String key) { return o.has(key)?o.getAsJsonArray(key):new JsonArray(); }
    private JsonObject at(String key,int i) {
        var list=array(root,key);
        check(i>=0 && i<list.size(),key+" 索引越界："+i);
        return list.get(i).getAsJsonObject();
    }
    private static float[] vector(JsonObject o,String key,float... fallback) {
        if(o.has(key)) {
            var a=o.getAsJsonArray(key);
            check(a.size()==fallback.length,key+" 分量数量错误");
            for(int i=0;i<a.size();i++) fallback[i]=finite(a.get(i).getAsFloat());
        }
        return fallback;
    }
    private static ByteBuffer buffer(int bytes) { return GlbInput.direct(bytes); }
    static Model read(InputStream stream) throws IOException {
        return prepare(stream,MaterialOptions.DEFAULT).build();
    }
    static GlbAsset prepare(InputStream stream,MaterialOptions options) throws IOException {
        return prepare(stream,options,-1,GlbInput.SILENT);
    }
    static GlbAsset prepare(InputStream stream,MaterialOptions options,long size,GlbInput.Progress progress) throws IOException {
        var data=GlbInput.read(stream,size,progress);
        progress.update(31,"解析模型");
        var asset=new GlbAsset(data);
        asset.options=options;
        return asset;
    }
    private GlbAsset(ByteBuffer data) {
        check(data.remaining()>=28 && data.getInt()==0x46546c67 && data.getInt()==2 && data.getInt()==data.limit(),"需要完整的 GLB 2.0 文件");
        int n=data.getInt();
        check(data.getInt()==0x4e4f534a && n>0 && n<=Math.min(GlbInput.JSON_LIMIT,data.remaining()-8),"GLB 描述区无效或超过 "+GlbInput.JSON_LIMIT/GlbInput.MIB+" MiB");
        root=JsonParser.parseString(new String(data.array(),data.position(),n,StandardCharsets.UTF_8)).getAsJsonObject();
        data.position(data.position()+n);
        int bytes=data.getInt();
        check(data.getInt()==0x004e4942 && bytes==data.remaining(),"需要内嵌二进制数据");
        var b=at("buffers",0);
        check(!b.has("uri") && array(root,"buffers").size()==1 && integer(b,"byteLength",-1)<=bytes,"不读取外置文件");
        bin=data.slice().limit(integer(b,"byteLength",-1)).order(ByteOrder.LITTLE_ENDIAN);
        for(var e:array(root,"extensionsRequired")) check(Set.of("KHR_materials_emissive_strength","KHR_materials_unlit","KHR_texture_transform","KHR_materials_ior","KHR_materials_clearcoat","KHR_materials_specular","KHR_materials_sheen","KHR_materials_anisotropy","KHR_materials_transmission").contains(e.getAsString()),"暂不支持必需扩展："+e.getAsString());
    }
    private ByteBuffer view(JsonObject v) {
        int start=integer(v,"byteOffset",0),length=integer(v,"byteLength",-1);
        check(integer(v,"buffer",-1)==0 && start>=0 && length>0 && start<=bin.limit()-length,"GLB 数据段越界");
        return bin.slice(start,length).order(ByteOrder.LITTLE_ENDIAN);
    }
    private record Access(ByteBuffer data,int count,int offset,int step,int size,int type,int dim,boolean normalized) {
        float get(int i,int c) {
            check(i>=0 && i<count && c>=0 && c<dim,"GLB 分量越界");
            int p=offset+i*step+c*size;
            return switch(type) {
                case 5121 -> (data.get(p)&255)/(normalized?255f:1f);
                case 5123 -> (data.getShort(p)&65535)/(normalized?65535f:1f);
                case 5125 -> Integer.toUnsignedLong(data.getInt(p));
                default -> finite(data.getFloat(p));
            };
        }
        int idx(int i,int c,int limit) {
            check(!normalized && type!=5126,"需要整数索引");
            int value=(int)get(i,c); check(value>=0 && value<limit,"网格或关节索引越界"); return value;
        }
        Vector3f xyz(int i) { return new Vector3f(get(i,0),get(i,1),get(i,2)); }
        Quaternionf quat(int i) { return rotation(get(i,0),get(i,1),get(i,2),get(i,3)); }
    }
    private Access access(JsonObject parent,String key,int expected) {
        var a=at("accessors",integer(parent,key,-1));
        check(!a.has("sparse"),"暂不支持稀疏数据，请导出完整通道");
        var v=at("bufferViews",integer(a,"bufferView",-1));
        var data=view(v);
        int type=integer(a,"componentType",-1),size=switch(type) {
            case 5121 -> 1; case 5123 -> 2; case 5125,5126 -> 4;
            default -> throw new IllegalArgumentException("不支持的分量类型 "+type);
        };
        int dim=switch(a.get("type").getAsString()) {
            case "SCALAR" -> 1; case "VEC2" -> 2; case "VEC3" -> 3; case "VEC4" -> 4; case "MAT4" -> 16; default -> 0;
        };
        int count=integer(a,"count",0),off=integer(a,"byteOffset",0),step=integer(v,"byteStride",size*dim);
        check(count<=GlbInput.ELEMENTS,key+" 数据超过 300 万个元素");
        check((expected==0?dim==3 || dim==4:expected==dim) && count>0 && off>=0 && step>=size*dim && step<=252 && off+(long)(count-1)*step+size*dim<=data.limit(),key+" 数据尺寸或步长无效");
        return new Access(data,count,off,step,size,type,dim,a.has("normalized") && a.get("normalized").getAsBoolean());
    }
    private Image texture(JsonObject o,String name) throws IOException {
        if(!o.has(name)) return null;
        var info=object(o,name);
        var transform=object(object(info,"extensions"),"KHR_texture_transform");
        check(integer(transform,"texCoord",integer(info,"texCoord",0))==0,"目前仅支持首套 UV");
        int id=integer(at("textures",integer(info,"index",-1)),"source",-1);
        if(images.containsKey(id)) return images.get(id);
        var src=at("images",id);
        check(!src.has("uri") && Set.of("image/png","image/jpeg").contains(src.get("mimeType").getAsString()),"只支持内嵌 PNG 或 JPEG");
        var slice=view(at("bufferViews",integer(src,"bufferView",-1)));
        try(var input=new GlbInput.ImageStream(slice)) {
            var readers=ImageIO.getImageReaders(input);
            check(readers.hasNext(),"无法解码贴图");
            var reader=readers.next();
            try {
                reader.setInput(input,true,true);
                int w=reader.getWidth(0),h=reader.getHeight(0);
                check(w>0 && h>0 && w<=GlbInput.EDGE && h<=GlbInput.EDGE,"贴图边长超过 8192 像素");
                int bytes=w*h*4;
                check(bytes<=GlbInput.TEXTURES-imageBytes,"单模型贴图解码后合计超过 512 MiB");
                imageBytes+=bytes;
                GlbInput.heap(2L*bytes+4L*GlbInput.MIB);
                var pixels=buffer(bytes); var image=reader.read(0);
                int[] row=new int[w];
                for(int y=0;y<h;y++) {
                    image.getRGB(0,y,w,1,row,0,w);
                    for(int rgb:row) pixels.put((byte)(rgb>>16)).put((byte)(rgb>>8)).put((byte)rgb).put((byte)(rgb>>24));
                }
                var result=new Image(w,h,pixels.flip().asReadOnlyBuffer()); images.put(id,result); return result;
            } finally { reader.dispose(); }
        }
    }
    // 每张贴图独立的二维仿射变换，按列存放，避免在像素阶段计算三角函数。
    private static void mapping(ByteBuffer out,JsonObject info) {
        var tr=object(object(info,"extensions"),"KHR_texture_transform");
        var scale=vector(tr,"scale",1,1); var offset=vector(tr,"offset",0,0);
        float angle=scalar(tr,"rotation",0), c=(float)Math.cos(angle), s=(float)Math.sin(angle);
        out.putFloat(scale[0]*c).putFloat(scale[0]*s).putFloat(-scale[1]*s).putFloat(scale[1]*c);
        out.putFloat(offset[0]).putFloat(offset[1]).putFloat(0).putFloat(0);
    }
    private Part material(JsonObject primitive,int first,int count,int lod) throws IOException {
        var m=primitive.has("material")?at("materials",integer(primitive,"material",-1)):new JsonObject();
        var p=object(m,"pbrMetallicRoughness"); var ext=object(m,"extensions");
        var base=texture(p,"baseColorTexture"); var mr=texture(p,"metallicRoughnessTexture"); var glow=texture(m,"emissiveTexture");
        var normal=texture(m,"normalTexture"); var ao=texture(m,"occlusionTexture");
        var layer=object(ext,"KHR_materials_clearcoat");
        var coat=texture(layer,"clearcoatTexture"); var coatRough=texture(layer,"clearcoatRoughnessTexture");
        var coatNormal=texture(layer,"clearcoatNormalTexture");
        var spec=object(ext,"KHR_materials_specular");
        var weight=texture(spec,"specularTexture"); var color=texture(spec,"specularColorTexture");
        var cloth=object(ext,"KHR_materials_sheen");
        var sheen=texture(cloth,"sheenColorTexture"); var sheenRough=texture(cloth,"sheenRoughnessTexture");
        var brushed=object(ext,"KHR_materials_anisotropy");
        var grain=texture(brushed,"anisotropyTexture");
        if(base!=null || mr!=null || glow!=null || normal!=null || ao!=null || coat!=null || coatRough!=null || coatNormal!=null || weight!=null || color!=null || sheen!=null || sheenRough!=null || grain!=null)
            check(object(primitive,"attributes").has("TEXCOORD_0"),"贴图缺少 UV");
        var opt=m.has("extras") && m.get("extras").isJsonObject()?MaterialOptions.parse(object(m,"extras"),options):options;
        int packing=switch(opt.packing) { case "orm" -> 1; case "unity" -> 2; case "hdrp" -> 3; default -> 0; };
        var normalInfo=object(m,"normalTexture"); var occlusion=object(m,"occlusionTexture"); var metal=object(p,"metallicRoughnessTexture");
        float scale=scalar(normalInfo,"scale",1); check(Math.abs(scale)<=64,"法线强度过大");
        // 共用 ORM 时仅采样一次；不同 UV 变换或另有遮蔽图则独立取样。
        boolean shared=ao!=null && ao==mr && object(occlusion,"extensions").equals(object(metal,"extensions"));
        int source=shared?(packing==3?3:1):ao!=null?2:mr==null?0:packing==1?1:packing==3?3:0;
        var u=buffer(592);
        for(float f:vector(p,"baseColorFactor",1,1,1,1)) u.putFloat(unit(f));
        float strength=scalar(object(ext,"KHR_materials_emissive_strength"),"emissiveStrength",1);
        check(strength>=0 && strength<=4096,"自发光强度超出范围");
        for(float f:vector(m,"emissiveFactor",0,0,0)) u.putFloat(unit(f)*strength);
        u.putFloat(ext.has("KHR_materials_unlit")?1:0);
        u.putFloat(unit(scalar(p,"metallicFactor",1))).putFloat(unit(scalar(p,"roughnessFactor",1)));
        String mode=m.has("alphaMode")?m.get("alphaMode").getAsString():"OPAQUE";
        // 预览沿用裁切通道近似半透明，不改写原材质和贴图。
        float cutoff=switch(mode) {
            case "OPAQUE" -> -1f;
            case "MASK" -> unit(scalar(m,"alphaCutoff",.5f));
            case "BLEND" -> .5f;
            default -> throw new IllegalArgumentException("无效的材质透明模式："+mode);
        };
        float ior=scalar(object(ext,"KHR_materials_ior"),"ior",1.5f);
        check(ior>=1 || ior==0,"折射率应为 0 或不小于 1");
        float reflect=(ior-1)/(ior+1);
        u.putFloat(cutoff).putFloat(reflect*reflect);
        u.putFloat(base==null?0:1).putFloat(mr==null?0:1).putFloat(glow==null?0:1).putFloat(packing);
        u.putFloat(normal==null?0:scale).putFloat(opt.flipNormalY?-1:1).putFloat(source).putFloat(unit(scalar(occlusion,"strength",1)));
        mapping(u,object(p,"baseColorTexture")); mapping(u,metal); mapping(u,object(m,"emissiveTexture"));
        mapping(u,normalInfo); mapping(u,occlusion);
        mapping(u,object(layer,"clearcoatTexture")); mapping(u,object(layer,"clearcoatRoughnessTexture"));
        var coatInfo=object(layer,"clearcoatNormalTexture"); mapping(u,coatInfo);
        float coatScale=scalar(coatInfo,"scale",1); check(Math.abs(coatScale)<=64,"清漆法线强度过大");
        u.putFloat(unit(scalar(layer,"clearcoatFactor",0))).putFloat(unit(scalar(layer,"clearcoatRoughnessFactor",0)))
            .putFloat(coatNormal==null?0:coatScale).putFloat((coat==null?0:1)+(coatRough==null?0:2));
        for(float c:vector(spec,"specularColorFactor",1,1,1)) u.putFloat(unit(c));
        u.putFloat(unit(scalar(spec,"specularFactor",1)));
        var weightInfo=object(spec,"specularTexture"); var colorInfo=object(spec,"specularColorTexture");
        boolean packed=weight!=null && weight==color && object(weightInfo,"extensions").equals(object(colorInfo,"extensions"));
        u.putFloat(weight==null?0:1).putFloat(color==null?0:1).putFloat(packed?1:0).putFloat(0);
        mapping(u,weightInfo); mapping(u,colorInfo);
        for(float c:vector(cloth,"sheenColorFactor",0,0,0)) u.putFloat(unit(c));
        u.putFloat(unit(scalar(cloth,"sheenRoughnessFactor",0)));
        var sc=object(cloth,"sheenColorTexture"); var sr=object(cloth,"sheenRoughnessTexture");
        boolean same=sheen!=null && sheen==sheenRough && object(sc,"extensions").equals(object(sr,"extensions"));
        float reflection=m.has("extras") && m.get("extras").isJsonObject()?scalar(object(m,"extras"),"prismReflection",1):1;
        check(reflection>=0 && reflection<=4,"环境反射强度应在 0 至 4 之间");
        u.putFloat(sheen==null?0:1).putFloat(sheenRough==null?0:1).putFloat(same?1:0).putFloat(reflection);
        mapping(u,sc); mapping(u,sr);
        float rotation=scalar(brushed,"anisotropyRotation",0);
        u.putFloat(unit(scalar(brushed,"anisotropyStrength",0))).putFloat((float)Math.cos(rotation))
            .putFloat((float)Math.sin(rotation)).putFloat(grain==null?0:1);
        mapping(u,object(brushed,"anisotropyTexture"));
        var glass=object(ext,"KHR_materials_transmission");
        check(!glass.has("transmissionTexture"),"暂不支持透射贴图，请改用分区材质和 transmissionFactor");
        float transmission=unit(scalar(glass,"transmissionFactor",0));
        var key=new MaterialKey(integer(primitive,"material",-1),m.has("name")?m.get("name").getAsString():"",
            object(primitive,"attributes").has("TEXCOORD_0"),ext.has("KHR_materials_unlit"),transmission,ior==0?1.5f:ior);
        return new Part(first,count,lod,u.flip().asReadOnlyBuffer(),base,mr,glow,normal,ao,coat,coatRough,coatNormal,weight,color,sheen,sheenRough,grain,key);
    }
    private static Quaternionf rotation(float x,float y,float z,float w) {
        var q=new Quaternionf(x,y,z,w); check(q.lengthSquared()>1e-10f,"无效旋转"); return q.normalize();
    }
    private static final class Node {
        int parent=-1;
        final Vector3f position,scale;
        final Quaternionf rotation;
        final Matrix4f fixed,world=new Matrix4f(),rest=new Matrix4f();
        final String name;
        final Vector3f t=new Vector3f(),s=new Vector3f();
        final Quaternionf r=new Quaternionf();
        Node(JsonObject n) {
            name=n.has("name")?n.get("name").getAsString():"";
            position=new Vector3f(vector(n,"translation",0,0,0)); scale=new Vector3f(vector(n,"scale",1,1,1));
            var q=vector(n,"rotation",0,0,0,1); rotation=rotation(q[0],q[1],q[2],q[3]);
            fixed=n.has("matrix")?new Matrix4f().set(vector(n,"matrix",new float[16])):null;
        }
        void reset() {
            if(fixed!=null) { t.zero(); s.set(1); r.identity(); }
            else { t.set(position); s.set(scale); r.set(rotation); }
        }
    }
    private record Joint(int node,Matrix4f inverse) {}
    private final List<Joint> joints=new ArrayList<>();
    private final Map<Integer,Integer> skinBase=new HashMap<>();
    private final List<Integer> order=new ArrayList<>();
    private Node[] nodes;
    private int node(int i) { check(i>=0 && i<nodes.length,"节点越界"); return i; }
    private void hierarchy() {
        int count=array(root,"nodes").size(); check(count>0 && count<=GlbInput.NODES,"节点数需在 1 至 "+GlbInput.NODES+" 之间");
        nodes=new Node[count]; Arrays.setAll(nodes,i->new Node(at("nodes",i)));
        for(int i=0;i<count;i++) for(var child:array(at("nodes",i),"children")) {
            var n=nodes[node(child.getAsInt())]; check(n.parent<0,"节点存在多个父级"); n.parent=i;
        }
        for(int i=0;i<count;i++) if(nodes[i].parent<0) order.add(i);
        for(int i=0;i<order.size();i++) for(var child:array(at("nodes",order.get(i)),"children")) order.add(child.getAsInt());
        check(order.size()==count,"节点层级循环");
        for(int i:order) {
            var n=nodes[i];
            if(n.parent>=0) n.rest.set(nodes[n.parent].rest);
            if(n.fixed!=null) n.rest.mul(n.fixed); else n.rest.translate(n.position).rotate(n.rotation).scale(n.scale);
        }
    }
    private int bind(int id) {
        if(skinBase.containsKey(id)) return skinBase.get(id);
        var sk=at("skins",id); var list=array(sk,"joints");
        check(!list.isEmpty() && joints.size()+list.size()<=GlbInput.JOINTS,"关节总数超过 "+GlbInput.JOINTS+" 或骨架为空");
        int first=joints.size(); skinBase.put(id,first);
        var inv=sk.has("inverseBindMatrices")?access(sk,"inverseBindMatrices",16):null;
        if(inv!=null) check(inv.count==list.size() && inv.type==5126,"逆绑定矩阵数量不匹配");
        for(int i=0;i<list.size();i++) {
            var mat=new Matrix4f();
            if(inv!=null) { float[] a=new float[16]; for(int k=0;k<16;k++) a[k]=inv.get(i,k); mat.set(a); }
            joints.add(new Joint(node(list.get(i).getAsInt()),mat));
        }
        return first;
    }
    private record Draw(JsonObject part,int first,int bones,Access pos,Access index,int count,int lod) {}
    private static int lod(JsonObject o,int fallback) {
        if(!o.has("extras") || !o.get("extras").isJsonObject()) return fallback;
        int level=integer(object(o,"extras"),"prismLod",fallback);
        check(level>=0 && level<=2,"prismLod 只能为 0、1 或 2");
        return level;
    }
    private List<Draw> draws() {
        var draws=new ArrayList<Draw>(); int total=0;
        var visible=new HashSet<Integer>();
        if(root.has("scenes")) for(var e:array(at("scenes",integer(root,"scene",0)),"nodes")) visible.add(node(e.getAsInt()));
        for(int i:order) {
            if(root.has("scenes") && !visible.contains(i) && !visible.contains(nodes[i].parent)) continue;
            visible.add(i);
            var n=at("nodes",i); if(!n.has("mesh")) continue;
            int first=joints.size(),bones=0;
            if(n.has("skin")) {
                int id=integer(n,"skin",-1); first=bind(id); bones=array(at("skins",id),"joints").size();
            } else joints.add(new Joint(i,new Matrix4f()));
            check(joints.size()<=GlbInput.JOINTS,"关节和刚性节点合计超过 "+GlbInput.JOINTS);
            var mesh=at("meshes",integer(n,"mesh",-1));
            // 允许携带未启用的表情，预览仍读基础网格。节点权重优先于网格权重。
            for(var weight:array(n.has("weights")?n:mesh,"weights"))
                check(weight.getAsDouble()==0,"预览只支持基础形态，请将默认表情权重归零");
            for(var e:array(mesh,"primitives")) {
                var p=e.getAsJsonObject(); check(integer(p,"mode",4)==4,"请导出三角形网格");
                var pos=access(object(p,"attributes"),"POSITION",3);
                var ix=p.has("indices")?access(p,"indices",1):null;
                int count=ix==null?pos.count:ix.count;
                check(count%3==0 && (total+=count)<=GlbInput.ELEMENTS && draws.size()<128,"网格超过 100 万三角形、128 个分段或索引不完整");
                draws.add(new Draw(p,first,bones,pos,ix,count,lod(p,lod(n,0))));
            }
        }
        check(!draws.isEmpty(),"默认场景没有可见模型"); return draws;
    }
    private static int srgb(float f) { return Math.round(255*(float)Math.sqrt(unit(f))); }
    private void mesh(Draw d,ByteBuffer out) {
        var a=object(d.part,"attributes"); check(!a.has("JOINTS_1"),"每个顶点最多支持 4 个关节");
        var uv=a.has("TEXCOORD_0")?access(a,"TEXCOORD_0",2):null;
        var normal=a.has("NORMAL")?access(a,"NORMAL",3):null;
        var color=a.has("COLOR_0")?access(a,"COLOR_0",0):null;
        var joint=d.bones>0?access(a,"JOINTS_0",4):null; var weight=d.bones>0?access(a,"WEIGHTS_0",4):null;
        int[] ix=new int[3]; var weights=new float[4];
        for(int f=0;f<d.count;f+=3) {
            for(int k=0;k<3;k++) ix[k]=d.index==null?f+k:d.index.idx(f+k,0,d.pos.count);
            Vector3f flat=null;
            if(normal==null) {
                var p=d.pos.xyz(ix[0]); flat=d.pos.xyz(ix[1]).sub(p).cross(d.pos.xyz(ix[2]).sub(p));
                if(flat.lengthSquared()<1e-16f) flat.set(0,1,0); else flat.normalize();
            }
            for(int i:ix) {
                var v=d.pos.xyz(i); var n=normal==null?flat:normal.xyz(i);
                int argb=color==null?-1:((color.dim==4?Math.round(255*unit(color.get(i,3))):255)<<24 | srgb(color.get(i,0))<<16 | srgb(color.get(i,1))<<8 | srgb(color.get(i,2)));
                new MeshLayout.Vertex(v.x,v.y,v.z,uv==null?0:uv.get(i,0),uv==null?0:uv.get(i,1),n.x,n.y,n.z,argb).put(out);
                float sum=0;
                for(int k=0;k<4;k++) {
                    out.putFloat(d.first+(joint==null?0:joint.idx(i,k,d.bones)));
                    weights[k]=weight==null?(k==0?1:0):unit(weight.get(i,k)); sum+=weights[k];
                }
                check(sum>1e-8f,"网格存在零权重顶点"); for(float w:weights) out.putFloat(w/sum);
            }
        }
    }
    private static final class Channel {
        final Access times,values;
        final String path;
        final Node target;
        final boolean step,cubic;
        int cursor;
        Channel(Access t,Access v,String path,Node n,String mode) {
            this.times=t; this.values=v; this.path=path; this.target=n;
            step=mode.equals("STEP"); cubic=mode.equals("CUBICSPLINE");
            check(step || cubic || mode.equals("LINEAR"),"不支持的动画插值："+mode);
            check(t.type==5126 && v.type==5126 && t.count*(cubic?3:1)==v.count && n.fixed==null,"动画通道尺寸、类型或节点无效");
            float last=-1;
            for(int i=0;i<t.count;i++) { float next=t.get(i,0); check(next>=0 && next>last && next<=120,"动作时间需递增且不超过 120 秒"); last=next; }
        }
        void apply(float time) {
            if(times.get(cursor,0)>time || cursor+8<times.count && times.get(cursor+8,0)<=time) {
                int lo=0,hi=times.count;
                while(lo+1<hi) { int mid=(lo+hi)>>>1; if(times.get(mid,0)<=time) lo=mid; else hi=mid; }
                cursor=lo;
            }
            while(cursor+1<times.count && times.get(cursor+1,0)<=time) cursor++;
            int i=cursor,j=Math.min(i+1,times.count-1);
            float t=step || i==j?0:Math.max(0,(time-times.get(i,0))/(times.get(j,0)-times.get(i,0)));
            if(cubic) {
                float dt=times.get(j,0)-times.get(i,0);
                float x=curve(i,j,0,t,dt),y=curve(i,j,1,t,dt),z=curve(i,j,2,t,dt);
                if(path.equals("rotation")) target.r.set(rotation(x,y,z,curve(i,j,3,t,dt)));
                else (path.equals("scale")?target.s:target.t).set(x,y,z);
            } else if(path.equals("rotation")) target.r.set(values.quat(i)).slerp(values.quat(j),t).normalize();
            else (path.equals("scale")?target.s:target.t).set(values.xyz(i)).lerp(values.xyz(j),t);
        }
        // 每键依次为入切线、值、出切线。切线以秒为单位，四元数仅在插值后归一化。
        private float curve(int i,int j,int c,float t,float dt) {
            float a=values.get(3*i+1,c);
            if(t<=0) return a;
            float b=values.get(3*j+1,c),u=1-t;
            return finite((1+2*t)*u*u*a+(1+2*u)*t*t*b+
                dt*(t*u*u*values.get(3*i+2,c)-t*t*u*values.get(3*j,c)));
        }
    }
    private final Map<String,List<Channel>> tracks=new LinkedHashMap<>();
    private record Borrowed(GlbAsset source,String name,List<Link> links) {}
    private final Map<String,Borrowed> borrowedTracks=new HashMap<>();
    PoseKeys edits=new PoseKeys();
    private List<Integer> editable;
    List<Integer> bones() { return editable; }
    String boneName(int id) { return nodes[id].name.isBlank()?"节点 "+id:nodes[id].name; }
    int bone(String name) {
        for(int i=0;i<nodes.length;i++) if(nodes[i].name.equals(name)) return i;
        return -1;
    }
    InputStream original() { return new java.io.ByteArrayInputStream(bin.array()); }
    String identity() {
        try {
            var hash=java.security.MessageDigest.getInstance("SHA-256");
            hash.update(bin.array());
            return HexFormat.of().formatHex(hash.digest());
        } catch(java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private Map<String,SkinAsset.Clip> originals;
    private Local[] lower;
    List<String> localNames() { return List.copyOf(tracks.keySet()); }
    private void sample(String name,double seconds,SkinAsset.Clip clip) {
        rawSample(name,seconds,clip);
        if(!edits.layered(name)) return;
        if(lower==null) { lower=new Local[nodes.length]; Arrays.setAll(lower,i->new Local()); }
        double phase=Math.clamp(seconds/clip.duration(),0,1);
        for(int i=0;i<PoseKeys.SLOTS;i++) {
            var layer=edits.layer(name,i); if(layer==null || layer.percent()==0) continue;
            for(int id:order) lower[id].take(nodes[id]);
            var source=originals.get(layer.source());
            // 只引用源动作及其编辑，不递归展开源动作的分层。
            rawSample(layer.source(),phase*source.duration(),source);
            for(int id:order) {
                if(layer.mask().contains(id)) lower[id].blend(nodes[id],layer.percent()*.01f);
                else { var n=nodes[id]; n.t.set(lower[id].p); n.r.set(lower[id].q); n.s.set(lower[id].s); }
            }
        }
    }
    private void rawSample(String name,double seconds,SkinAsset.Clip clip) {
        for(var n:nodes) n.reset();
        var borrowed=borrowedTracks.get(name);
        if(borrowed!=null) {
            borrowed.source.sample(borrowed.name,seconds,clip);
            for(var link:borrowed.links) link.apply();
        } else for(var c:tracks.get(name)) c.apply((float)seconds);
        if(edits.active(name)) {
            double frame=Math.clamp(seconds/clip.duration(),0,1)*clip.intervals();
            for(int i:editable) edits.apply(name,i,frame,clip.intervals(),nodes[i].r,nodes[i].t);
        }
    }
    boolean modified(String name) {
        var link=borrowedTracks.get(name);
        return edits.active(name) || edits.layered(name) || link!=null && link.source.modified(link.name);
    }
    private record Local(Vector3f p,Quaternionf q,Vector3f s) {
        Local() { this(new Vector3f(),new Quaternionf(),new Vector3f()); }
        void take(Node n) { p.set(n.t); q.set(n.r); s.set(n.s); }
        void blend(Node n,float weight) {
            n.t.set(p.lerp(n.t,weight)); n.s.set(s.lerp(n.s,weight));
            n.r.set(q.slerp(n.r,weight).normalize());
        }
    }
    private Local[] scratch;
    private ByteBuffer live;
    // 在 pose 后立即读取同一套层级矩阵，不能用蒙皮矩阵（它还包含逆绑定）。
    Vector3f posedBone(int id) { return nodes[id].world.getTranslation(new Vector3f()); }
    // 预览编辑、过渡或骨骼挂点共用一次采样和层级计算。
    int parentOf(int bone) { return nodes[bone].parent; }
    private int[] tail,hair;
    private int[] chain(String prefix) {
        int[] ids=new int[20]; int count=0;
        for(int i=1;i<=ids.length;i++) {
            int id=bone(prefix+(i<10?"0":"")+i);
            if(id<0 || (count>0 && nodes[id].parent!=ids[count-1])) break;
            ids[count++]=id;
        }
        return Arrays.copyOf(ids,count);
    }
    int[] tailChain() { return tail==null?(tail=chain("Tail_")):tail; }
    int[] hairChain() { return hair==null?(hair=chain("HairTail_")):hair; }
    private List<int[]> hems;
    private List<int[]> hems() {
        if(hems!=null) return hems;
        var found=new ArrayList<int[]>();
        int chest=bone("上半身");
        if(chest>=0) for(boolean front:new boolean[]{true,false}) {
            for(int strip=front?0:3;strip<=(front?6:19);strip++) {
                int[] chain=new int[front?13:15];
                int parent=chest,count=0;
                for(int i=0;i<chain.length;i++) {
                    int id=bone((front?"DressE_":"DressF_")+i+"_"+strip);
                    if(id<0 || parentOf(id)!=parent || nodes[id].fixed!=null) break;
                    chain[count++]=parent=id;
                }
                // 后摆实际有 7 至 15 节，中央开衩处不补齐，也不截断长片。
                if(count>=(front?13:7)) found.add(Arrays.copyOf(chain,count));
            }
        }
        return hems=List.copyOf(found);
    }
    private HemMesh hemMesh;
    private TailCoat coat;
    int clothRows() { return hemMesh==null?(coat==null?0:(TailCoat.TEXELS+3*joints.size()-1)/(3*joints.size())):hemMesh.rows; }
    private void buildCoat(ByteBuffer vertices,List<Part> parts) {
        int[] chain=tailChain(); if(chain.length<4) return;
        var ids=new int[chain.length]; var centers=new Vector3f[ids.length];
        for(int i=0;i<ids.length;i++) {
            int j=0; while(j<joints.size() && joints.get(j).node!=chain[i]) j++;
            if(j==joints.size()) return;
            ids[i]=j;
            centers[i]=new Matrix4f(joints.get(j).inverse).invertAffine().getTranslation(new Vector3f());
            if(!centers[i].isFinite() || i>0 && centers[i].distanceSquared(centers[i-1])<1e-14f) return;
        }
        var fur=new TailCoat(ids,centers,joints.size());
        for(var part:parts) if(part.lod==0 && part.key.name.toLowerCase(Locale.ROOT).matches(".*(fur.*tail|tail.*fur|尾毛|狐尾).*")) {
            if(fur.bind(vertices,part.first,part.count,SkinAsset.STRIDE)>0) coat=fur;
        }
    }
    private void buildHem(ByteBuffer vertices,int count,List<Part> parts) {
        if(hems().isEmpty()) return;
        float[] free=new float[nodes.length],mobility=new float[joints.size()];
        for(int[] strip:hems()) for(int i=1;i<strip.length;i++) {
            float t=(float)i/(strip.length-1);
            free[strip[i]]=Math.min(1,1.4f*t);
        }
        for(int i=0;i<mobility.length;i++) mobility[i]=free[joints.get(i).node];
        var fabrics=new HemMesh.Fabric[count];
        for(var part:parts) if(part.lod==0) Arrays.fill(fabrics,part.first,part.first+part.count,HemMesh.Fabric.of(part.key.name));
        hemMesh=HemMesh.extract(vertices,count,SkinAsset.STRIDE,mobility,fabrics,coat==null?0:TailCoat.TEXELS);
    }
    boolean flexible() { return tailChain().length>=4 || hairChain().length>=4 || !hems().isEmpty(); }
    static final class Dynamics {
        final SpringChain tail,hair;
        final FabricContacts contacts;
        final int[][] parts;
        final PreviewAir air=new PreviewAir();
        final int chest,neck,hip,head,left,right,kneeL,kneeR;
        final int[] sourceNodes;
        final Matrix4f inverse=new Matrix4f();
        final Vector3f dir=new Vector3f(),axis=new Vector3f();
        final Quaternionf delta=new Quaternionf();
        double now,unit,strike=Double.NaN;
        EclipseDomain.Cue domain;
        final EclipseDomain.Tide tide=new EclipseDomain.Tide();
        boolean detail=true,layered=true;
        HemMesh.State cloth;
        TailCoat.State fur;
        ByteBuffer coatOnly;
        ByteBuffer offsets;
        Dynamics(GlbAsset asset) {
            tail=new SpringChain(asset.tailChain().length,false);
            hair=new SpringChain(asset.hairChain().length,true);
            contacts=new FabricContacts(tail,hair,asset.hems().size());
            parts=new int[contacts.chains.length][];
            parts[0]=asset.tailChain(); parts[1]=asset.hairChain();
            String previous="";
            for(int i=2;i<parts.length;i++) {
                int[] strip=parts[i]=asset.hems().get(i-2);
                String root=asset.boneName(strip[0]); int split=root.lastIndexOf('_')+1;
                int col=Integer.parseInt(root.substring(split));
                contacts.strip(i-2,strip.length,previous.equals(root.substring(0,split)+(col-1)));
                previous=root;
            }
            chest=asset.bone("上半身"); neck=asset.bone("首"); head=asset.bone("頭"); hip=asset.bone("下半身先");
            left=asset.bone("足D.L"); right=asset.bone("足D.R");
            kneeL=asset.bone("ひざD.L"); kneeR=asset.bone("ひざD.R");
            var required=new BitSet(asset.nodes.length);
            for(int id:new int[]{chest,neck,head,hip,left,right,kneeL,kneeR})
                for(int i=id;i>=0 && !required.get(i);i=asset.parentOf(i)) required.set(i);
            for(int[] strip:asset.hems()) for(int i:strip) required.set(i);
            for(int[] ids:List.of(asset.tailChain(),asset.hairChain())) if(ids.length>=4) {
                for(int i=ids[ids.length-1];i>=0 && !required.get(i);i=asset.parentOf(i)) required.set(i);
            }
            sourceNodes=asset.order.stream().mapToInt(Integer::intValue).filter(required::get).toArray();
        }
    }
    private void body(Dynamics d,int from,int to,double radius) {
        if(from<0 || to<0) return;
        var a=nodes[from].world; var b=nodes[to].world;
        d.tail.capsule(a.m30(),a.m31(),a.m32(),b.m30(),b.m31(),b.m32(),radius);
    }
    private void environment(Dynamics d) {
        d.tail.clearBody();
        var chest=d.chest<0?null:nodes[d.chest].world;
        double unit=1;
        if(chest!=null && d.neck>=0) {
            var neck=nodes[d.neck].world;
            unit=Math.max(.0001,d.dir.set(chest.m30(),chest.m31(),chest.m32()).distance(neck.m30(),neck.m31(),neck.m32())/.416);
            body(d,d.chest,d.neck,.143*unit); body(d,d.hip,d.chest,.156*unit);
            body(d,d.left,d.kneeL,.118*unit); body(d,d.right,d.kneeR,.118*unit);
        }
        var head=d.head>=0?nodes[d.head].world:chest;
        double angle=head==null?0:Math.atan2(-head.m02(),head.m00());
        d.air.update(d.now,chest==null?0:chest.m30(),chest==null?0:chest.m32(),angle,unit);
        d.hair.windX=d.air.windX; d.hair.windZ=d.air.windZ;
        if(chest!=null && d.air.hem>=1e-5) flare(d,chest);
        boolean attraction=chest!=null && d.domain!=null;
        if(attraction) d.tide.set(chest.m30(),chest.m31(),chest.m32(),unit,d.domain);
        for(int i=0;i<d.parts.length;i++) {
            var spring=d.contacts.chains[i];
            spring.tide=attraction?d.tide:null;
            if(spring.cloth) {
                spring.windX=.36*d.air.windX; spring.windZ=.36*d.air.windZ;
                for(int id:d.parts[i]) updateNode(nodes[id]);
            }
            spring.active=targets(d.parts[i],spring);
            if(!spring.active) spring.reset();
        }
        if(d.tail.active) d.tail.whip(d.strike,d.air.turnRate());
        d.unit=unit;
        d.contacts.detail=d.detail && hemMesh!=null;
        d.contacts.solve(d.now,unit);
        for(int i=0;i<d.parts.length;i++) follow(d.parts[i],d.contacts.chains[i],d);
    }
    private void flare(Dynamics d,Matrix4f chest) {
        // 用每条衣片与腰线中心的径向决定展开方向，不依赖导出时的骨骼局部轴约定。
        for(int[] strip:hems()) {
            var root=nodes[strip[0]].world;
            float x=root.m30()-chest.m30(),z=root.m32()-chest.m32();
            for(int k=0;k<strip.length-1;k++) {
                var n=nodes[strip[k]];
                if(Math.abs(n.world.determinant3x3())<1e-14f) break;
                n.world.invertAffine(d.inverse).transformDirection(d.axis.set(-z,0,x));
                if(!d.axis.isFinite() || d.axis.lengthSquared()<1e-12f) break;
                float bend=d.air.bend(k,strip.length-1);
                n.r.rotateAxis(bend,d.axis.normalize()).normalize();
            }
        }
    }
    private boolean targets(int[] ids,SpringChain spring) {
        if(ids.length<4) return false;
        for(int i=0;i<ids.length;i++) {
            var n=nodes[ids[i]];
            if(n.fixed!=null || !n.world.isFinite() || Math.abs(n.world.determinant3x3())<1e-14f) return false;
            spring.target[3*i]=n.world.m30(); spring.target[3*i+1]=n.world.m31(); spring.target[3*i+2]=n.world.m32();
        }
        return true;
    }
    private void follow(int[] ids,SpringChain spring,Dynamics d) {
        if(!spring.active) return;
        double[] xyz=spring.position;
        // 甩尾和转身会在采样后改写目标，即使刚刚重置、弹簧还没产生误差，也需要回写旋转。
        if(Arrays.equals(xyz,spring.target) && !(spring==d.tail && (Double.isFinite(d.strike) || Math.abs(d.air.turnRate())>=1e-5))) return;
        // 只写局部旋转：先消去父骨的最终变换，再从原方向走最短弧，保留原动作的扭转。
        for(int i=0;i<ids.length-1;i++) {
            var n=nodes[ids[i]];
            int k=3*i;
            d.dir.set((float)(xyz[k+3]-xyz[k]),(float)(xyz[k+4]-xyz[k+1]),(float)(xyz[k+5]-xyz[k+2]));
            d.axis.set(nodes[ids[i+1]].t).mul(n.s);
            if(n.parent<0) d.inverse.identity(); else nodes[n.parent].world.invertAffine(d.inverse);
            d.inverse.transformDirection(d.dir);
            n.r.transformInverse(d.dir);
            if(!d.dir.isFinite() || d.dir.lengthSquared()<1e-16f || d.axis.lengthSquared()<1e-16f) { spring.reset(); return; }
            n.r.mul(d.delta.rotationTo(d.axis,d.dir)).normalize();
            updateNode(n);
        }
    }
    ByteBuffer pose(SkinAsset skin,String a,double timeA,String b,double timeB,float weight) {
        return pose(skin,a,timeA,b,timeB,weight,Double.NaN,null);
    }
    ByteBuffer pose(SkinAsset skin,String a,double timeA,String b,double timeB,float weight,double sway,Dynamics dynamics) {
        if(scratch==null) {
            scratch=new Local[nodes.length]; Arrays.setAll(scratch,i->new Local()); live=buffer(skin.width()*16);
        }
        sample(a,timeA,skin.clips().get(a));
        if(weight>0) {
            for(int i:order) scratch[i].take(nodes[i]);
            sample(b,timeB,skin.clips().get(b));
            for(int i:order) scratch[i].blend(nodes[i],weight);
        }
        // 只修改本次预览的局部旋转，下一帧 rawSample 会重新从原始姿势开始。
        if(Double.isFinite(sway)) {
            int[] chain=tailChain();
            if(chain.length>=4) for(int i=0;i<chain.length;i++) {
                double phase=sway*5.6-i*.23;
                nodes[chain[i]].r.rotateZ((float)(.088*Math.sin(phase))).rotateX((float)(.042*Math.cos(phase))).normalize();
            }
        }
        if(dynamics!=null) {
            for(int i:dynamics.sourceNodes) updateNode(nodes[i]);
            environment(dynamics);
        }
        writePose(live.clear(),new Matrix4f());
        live.flip();
        if(dynamics!=null && (hemMesh!=null || coat!=null)) {
            var d=dynamics;
            d.offsets=null;
            if(d.detail) {
                if(coat!=null) {
                    if(d.fur==null) d.fur=coat.new State();
                    d.fur.predict(live,d.now,(float)d.unit,d.air,d.contacts);
                }
                if(hemMesh!=null) {
                    if(d.cloth==null) d.cloth=hemMesh.new State(skin.width(),d.layered);
                    d.offsets=d.cloth.solve(live,d.now,d.unit,d.air.windX,d.air.windZ,d.contacts,d.fur);
                } else {
                    if(d.coatOnly==null) d.coatOnly=buffer(skin.width()*16*clothRows());
                    d.offsets=d.coatOnly.rewind();
                }
                if(coat!=null) d.fur.commit(d.offsets,(float)d.unit);
            } else {
                if(d.cloth!=null) d.cloth.reset();
                if(d.fur!=null) d.fur.reset();
            }
        }
        return live;
    }
    private SkinAsset animate(ByteBuffer vertices) {
        editable=joints.stream().map(Joint::node).distinct().toList();
        var clips=parseClips();
        int rows=clips.values().stream().mapToInt(c->c.intervals()+1).sum();
        int width=joints.size()*3; var poses=buffer((rows+1)*width*16);
        clips.forEach((name,clip)->bake(poses,clip,tracks.get(name),this,List.of()));
        return finish(vertices,poses,clips);
    }
    private Map<String,SkinAsset.Clip> parseClips() {
        var clips=new LinkedHashMap<String,SkinAsset.Clip>();
        var animations=array(root,"animations"); int rows=0,keys=0;
        check(animations.size()<=128,"动作超过 128 段");
        for(int k=0;k<Math.max(animations.size(),1);k++) {
            var a=animations.isEmpty()?new JsonObject():animations.get(k).getAsJsonObject();
            String name=a.has("name")?a.get("name").getAsString():"clip"+k;
            if(name.isBlank() || name.length()>80 || clips.containsKey(name)) name="clip"+k;
            while(clips.containsKey(name)) name+="_";
            var channels=new ArrayList<Channel>(); var seen=new HashSet<String>(); float duration=0;
            for(var e:array(a,"channels")) {
                var c=e.getAsJsonObject(); var target=object(c,"target"); int i=node(integer(target,"node",-1));
                var path=target.get("path").getAsString();
                check(Set.of("rotation","translation","scale").contains(path) && seen.add(i+path),"重复或不支持的动画通道："+path);
                var sampler=array(a,"samplers").get(integer(c,"sampler",-1)).getAsJsonObject();
                String mode=sampler.has("interpolation")?sampler.get("interpolation").getAsString():"LINEAR";
                var time=access(sampler,"input",1); check((keys+=time.count)<=1000000,"动作数据超过一百万关键帧");
                channels.add(new Channel(time,access(sampler,"output",path.equals("rotation")?4:3),path,nodes[i],mode));
                duration=Math.max(duration,time.get(time.count-1,0));
            }
            int intervals=Math.max(1,(int)Math.ceil(duration*30));
            clips.put(name,new SkinAsset.Clip(rows,intervals,duration==0?1:duration)); tracks.put(name,channels);
            rows+=intervals+1; check(rows<4096,"动作按 30 帧采样后超过 4095 行，请拆分动作");
        }
        originals=Map.copyOf(clips);
        return clips;
    }
    // 导出用独立节点和通道游标，不会与屏幕上的采样相互覆盖。只写本段及手动混合用到的通道。
    byte[] exportClip(String main,String second,float mix,PoseKeys frozen) {
        var copy=new GlbAsset(ByteBuffer.wrap(bin.array()).order(ByteOrder.LITTLE_ENDIAN));
        copy.hierarchy(); copy.editable=editable; copy.edits=frozen;
        var clips=copy.parseClips();
        var out=new ClipWriter(copy.root,copy.bin);
        if(main==null) {
            for(String name:clips.keySet()) appendClip(copy,clips,out,name,name,0,frozen);
        } else appendClip(copy,clips,out,main,second,mix,frozen);
        return out.finish();
    }
    byte[] exportAll(PoseKeys frozen) { return exportClip(null,null,0,frozen); }
    private void appendClip(GlbAsset copy,Map<String,SkinAsset.Clip> clips,ClipWriter out,String main,String second,float mix,PoseKeys frozen) {
        var clip=clips.get(main);
        check(clip!=null && (mix==0 || clips.containsKey(second)),"只能导出本地动作");
        var paths=new TreeMap<Integer,Set<String>>();
        for(String name:mix>0?List.of(main,second):List.of(main)) {
            for(var channel:copy.tracks.get(name)) {
                int id=Arrays.asList(copy.nodes).indexOf(channel.target);
                paths.computeIfAbsent(id,k->new TreeSet<>()).add(channel.path);
            }
            for(int i=0;i<PoseKeys.SLOTS;i++) {
                var layer=frozen.layer(name,i); if(layer==null || layer.percent()==0) continue;
                for(int id:layer.mask()) {
                    check(copy.nodes[id].fixed==null,"请先将矩阵骨骼转为平移旋转缩放");
                    paths.computeIfAbsent(id,k->new TreeSet<>()).addAll(List.of("rotation","translation","scale"));
                }
            }
            for(int id:editable) if(!frozen.keys(name,id).isEmpty()) {
                check(copy.nodes[id].fixed==null,"请先将矩阵骨骼转为平移旋转缩放");
                paths.computeIfAbsent(id,k->new TreeSet<>()).addAll(List.of("rotation","translation"));
            }
        }
        check(!paths.isEmpty(),"请先添加关键帧");
        out.begin(main,clip.duration(),clip.intervals());
        paths.forEach((id,set)->set.forEach(path->out.track(id,path)));
        var prev=new Local[copy.nodes.length];
        for(int id:paths.keySet()) prev[id]=new Local();
        for(int f=0;f<=clip.intervals();f++) {
            double t=(double)f/clip.intervals();
            copy.sample(main,t*clip.duration(),clip);
            if(mix>0) {
                for(int id:paths.keySet()) prev[id].take(copy.nodes[id]);
                copy.sample(second,t*clips.get(second).duration(),clips.get(second));
                for(int id:paths.keySet()) prev[id].blend(copy.nodes[id],mix);
            }
            for(int id:paths.keySet()) {
                var n=copy.nodes[id]; out.write(id,f,n.t,n.r,n.s);
            }
        }
    }
    private SkinAsset finish(ByteBuffer vertices,ByteBuffer poses,Map<String,SkinAsset.Clip> clips) {
        int width=joints.size()*3, rows=poses.position()/(width*16);
        for(int i=0;i<width*4;i++) poses.putFloat(poses.getFloat((rows-1)*width*16+i*4));
        return new SkinAsset(vertices.asReadOnlyBuffer(),poses.flip().asReadOnlyBuffer(),width,rows+1,Collections.unmodifiableMap(clips));
    }
    private void bake(ByteBuffer poses,SkinAsset.Clip clip,List<Channel> channels,GlbAsset src,List<Link> links) {
        var m=new Matrix4f();
        for(var n:nodes) n.reset();
        if(src!=this) for(var n:src.nodes) n.reset();
        for(var c:channels) c.cursor=0;
        for(int f=0;f<=clip.intervals();f++) {
            float t=clip.duration()*((float)f/clip.intervals());
            for(var c:channels) c.apply(t);
            for(var link:links) link.apply();
            writePose(poses,m);
        }
    }
    // 普通动作只在跨越烘焙行时重取两个挂点。包括没有蒙皮权重的辅助节点。
    record Anchors(int row,Vector3f root,Vector3f tip) {}
    Anchors anchors(String name,SkinAsset.Clip clip,int row,int root,int tip) {
        float t=clip.duration()*((float)(row-clip.first())/clip.intervals());
        sample(name,t,clip);
        updateWorld();
        return new Anchors(row,posedBone(root),posedBone(tip));
    }
    private void updateWorld() {
        for(int i:order) updateNode(nodes[i]);
    }
    private void updateNode(Node n) {
        if(n.parent<0) n.world.identity(); else n.world.set(nodes[n.parent].world);
        if(n.fixed==null) n.world.translate(n.t).rotate(n.r).scale(n.s);
        else n.world.mul(n.fixed).translate(n.t).rotate(n.r).scale(n.s);
    }
    private void writePose(ByteBuffer poses,Matrix4f m) {
        updateWorld();
        for(var j:joints) {
            nodes[j.node].world.mul(j.inverse,m); check(m.isFinite(),"骨骼变换溢出");
            for(int r=0;r<3;r++) for(int c=0;c<4;c++) poses.putFloat(finite(m.get(c,r)));
        }
    }
    // 将源局部旋转相对静止姿态的变化换到目标父骨空间；不拷贝骨长或缩放。
    private record RotationDelta(Node node,Quaternionf basis,Quaternionf suffix) {}
    private record Link(Node from,Node to,List<RotationDelta> chain,float displacement) {
        void apply() {
            to.r.identity();
            for(var d:chain) to.r.mul(d.basis).mul(d.node.r).mul(d.suffix);
            to.r.mul(to.rotation).normalize();
            if(displacement>0) chain.getLast().basis.transform(to.t.set(from.t).sub(from.position)).mul(displacement).add(to.position);
        }
    }
    private HumanoidMap.Rig rig() {
        var names=new String[nodes.length]; var parents=new int[nodes.length];
        var used=new HashSet<Integer>();
        for(var j:joints) used.add(j.node);
        for(int i:order) {
            names[i]=HumanoidMap.key(nodes[i].name);
            parents[i]=nodes[i].parent;
        }
        return new HumanoidMap.Rig(names,parents,order.stream().filter(used::contains).toList());
    }
    private boolean top(Node n) {
        for(int p=n.parent;p>=0;p=nodes[p].parent) for(var j:joints) if(j.node==p) return false;
        return true;
    }
    private Matrix4f parentRest(Node n) { return n.parent<0?new Matrix4f():nodes[n.parent].rest; }
    record Transfer(Model model,Map<String,String> clips,int matched) {}
    Transfer borrow(Model target,GlbAsset src,Model original,Map<String,String> aliases) {
        var a=src.rig(); var b=rig(); var links=new ArrayList<Link>();
        var matches=HumanoidMap.match(a,b,aliases);
        var moving=new HashSet<Node>(); var roots=new HashSet<Node>();
        for(var e:matches.pairs().entrySet()) {
            int i=e.getKey(),j=e.getValue();
            var from=src.nodes[i]; var to=nodes[j]; if(from.fixed!=null || to.fixed!=null) continue;
            var p=src.parentRest(from); var q=parentRest(to);
            if(!(p.determinant3x3()>1e-15f && q.determinant3x3()>1e-15f)) continue;
            var chain=new ArrayList<RotationDelta>();
            // 源脊柱较长时，将中间未映射的旋转也按父到子顺序合成，避免丢失躯干扭转。
            for(int k=i;k>=0;k=src.nodes[k].parent) {
                if(k!=i && (matches.pairs().containsKey(k) || !HumanoidMap.role(a.names()[k]).equals("spine"))) break;
                var n=src.nodes[k]; var rest=src.parentRest(n);
                if(n.fixed!=null || !(rest.determinant3x3()>1e-15f)) break;
                var basis=q.getUnnormalizedRotation(new Quaternionf()).normalize().conjugate().mul(rest.getUnnormalizedRotation(new Quaternionf()).normalize()).normalize();
                var suffix=new Quaternionf(n.rotation).conjugate().mul(new Quaternionf(basis).conjugate());
                chain.addFirst(new RotationDelta(n,basis,suffix)); moving.add(n);
            }
            float scale=0;
            boolean pelvis=HumanoidMap.role(a.names()[i]).equals("pelvis") && HumanoidMap.role(b.names()[j]).equals("pelvis");
            if(pelvis || src.top(from) && top(to)) {
                scale=original.previewScale/target.previewScale*p.getScale(new Vector3f()).length()/q.getScale(new Vector3f()).length();
                roots.add(from);
            }
            links.add(new Link(from,to,chain,scale));
        }
        var skin=target.skin; int rows=skin.height()-1;
        var clips=new LinkedHashMap<>(skin.clips()); var borrowed=new LinkedHashMap<String,String>();
        for(var entry:src.tracks.entrySet()) {
            if(entry.getValue().stream().noneMatch(c->c.path.equals("rotation") && moving.contains(c.target) || c.path.equals("translation") && roots.contains(c.target))) continue;
            var c=original.skin.clips().get(entry.getKey());
            if(rows+c.intervals()+1>=4096) continue;
            String name="@peer/"+entry.getKey(); while(clips.containsKey(name)) name+="_";
            clips.put(name,new SkinAsset.Clip(rows,c.intervals(),c.duration())); borrowed.put(entry.getKey(),name);
            rows+=c.intervals()+1;
        }
        if(borrowed.isEmpty()) return new Transfer(target,Map.of(),links.size());
        var table=buffer((rows+1)*skin.width()*16);
        table.put(skin.poses().duplicate().limit((skin.height()-1)*skin.width()*16));
        borrowed.forEach((name,out)->bake(table,clips.get(out),src.tracks.get(name),src,links));
        var expanded=finish(skin.vertices(),table,clips);
        borrowed.forEach((name,out)->borrowedTracks.put(out,new Borrowed(src,name,links)));
        return new Transfer(new Model(expanded,target.parts,target.imageBytes,target.previewScale,target.center,bounds(expanded),target.geometry),Map.copyOf(borrowed),links.size());
    }
    Model build() throws IOException { return build(GlbInput.SILENT); }
    Model build(GlbInput.Progress progress) throws IOException {
        progress.update(33,"检查骨架和网格");
        hierarchy(); var draws=draws(); var parts=new ArrayList<Part>();
        int total=draws.stream().mapToInt(Draw::count).sum();
        var vertices=buffer(total*SkinAsset.STRIDE);
        draws.sort(Comparator.comparingInt(Draw::lod));
        int[] counts=new int[3];
        for(var d:draws) {
            int first=vertices.position()/SkinAsset.STRIDE;
            counts[d.lod]+=d.count;
            progress.update(35+45*first/total,"解码材质贴图");
            var part=material(d.part,first,d.count,d.lod);
            progress.update(35+(45*first+20*d.count)/total,"构建网格");
            if(!parts.isEmpty()) {
                var last=parts.getLast();
                if(last.base==part.base && last.metal==part.metal && last.glow==part.glow && last.normal==part.normal && last.ao==part.ao
                        && last.lod==part.lod && last.coat==part.coat && last.coatRough==part.coatRough && last.coatNormal==part.coatNormal
                        && last.specular==part.specular && last.specularColor==part.specularColor && last.sheen==part.sheen
                        && last.sheenRough==part.sheenRough && last.grain==part.grain && last.key.equals(part.key) && last.parameters.equals(part.parameters)) {
                    parts.removeLast();
                    part=new Part(last.first,last.count+part.count,last.lod,last.parameters,last.base,last.metal,last.glow,last.normal,last.ao,last.coat,last.coatRough,last.coatNormal,last.specular,last.specularColor,last.sheen,last.sheenRough,last.grain,last.key);
                }
            }
            parts.add(part); mesh(d,vertices);
        }
        check(counts[0]>0,"分级模型必须提供完整的第 0 级网格");
        var geometry=new Geometry(counts[0],counts[1],counts[2]);
        progress.update(80,"采样动画");
        buildCoat(vertices,parts);
        buildHem(vertices,counts[0],parts);
        var skin=animate(vertices.flip());
        progress.update(86,"计算模型范围");
        // 按首帧的蒙皮结果居中，避免原点在脚底、单位或场景偏移不同导致对照失败。
        var poses=skin.poses().duplicate().order(ByteOrder.nativeOrder());
        var low=new Vector3f(Float.POSITIVE_INFINITY); var high=new Vector3f(Float.NEGATIVE_INFINITY); var p=new Vector3f();
        for(int i=0;i<counts[0]*SkinAsset.STRIDE;i+=SkinAsset.STRIDE) {
            p.zero();
            for(int k=0;k<4;k++) {
                float w=vertices.getFloat(i+52+4*k); if(w==0) continue;
                int start=(int)vertices.getFloat(i+36+4*k)*48;
                for(int r=0;r<3;r++) {
                    int a=start+r*16; float v=poses.getFloat(a+12);
                    for(int c=0;c<3;c++) v+=poses.getFloat(a+4*c)*vertices.getFloat(i+c*4);
                    p.setComponent(r,p.get(r)+w*v);
                }
            }
            low.min(p); high.max(p);
        }
        var span=new Vector3f(high).sub(low); float size=Math.max(span.x,Math.max(span.y,span.z));
        check(size>1e-6f && Float.isFinite(size),"首帧模型没有可见尺寸");
        return new Model(skin,List.copyOf(parts),imageBytes,Math.min(1024,2f/size),low.add(high).mul(.5f),bounds(skin),geometry);
    }
}
