package dev.rlpfox.prismweave;

import com.google.gson.*;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.io.Reader;
import java.nio.*;
import java.util.*;

/** 只在资源重载时求解层级。每根骨骼每帧存三行仿射矩阵，末尾多留一行供插值。 */
record SkinAsset(ByteBuffer vertices, ByteBuffer poses, int width, int height, Map<String,Clip> clips) {
    static final int STRIDE = 68;
    record Clip(int first,int intervals,float duration) {
        float frame(double seconds, boolean loop) {
            double t = seconds/duration;
            return first + intervals*(float)(loop ? t-Math.floor(t) : Math.clamp(t,0,1));
        }
    }
    private record Bone(int parent, Vector3f offset, Matrix4f inverse) {}
    private record Key(float time, Vector3f delta, Quaternionf rotation) {}
    private record Point(Vector3f p,float u,float v,int color,float[] joints,float[] weights) {
        void put(ByteBuffer out,Vector3f n) {
            new MeshLayout.Vertex(p.x,p.y,p.z,u,v,n.x,n.y,n.z,color).put(out);
            for (float j:joints) out.putFloat(j);
            for (float w:weights) out.putFloat(w);
        }
    }
    private static void require(boolean ok,String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
    private static float number(JsonElement e) {
        require(e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() && Math.abs(e.getAsFloat())<=16384,"需要有限数值，绝对值不超过 16384");
        return e.getAsFloat();
    }
    private static int index(JsonElement e,int size) {
        number(e);
        int i=e.getAsBigDecimal().intValueExact();
        require(i>=0 && i<size,"非法索引 "+i);
        return i;
    }
    private static Vector3f vec(JsonArray a,int at) {
        return new Vector3f(number(a.get(at)),number(a.get(at+1)),number(a.get(at+2)));
    }
    private static Point point(JsonArray a,int bones) {
        require(a.size()>=8 && a.size()<=14 && a.size()%2==0,"每个顶点需要 1 至 4 个骨骼权重");
        String rgb=a.get(5).getAsString();
        require(rgb.matches("[a-fA-F0-9]{6}"),"需要六位十六进制颜色");
        float[] joints=new float[4], weights=new float[4];
        float sum=0;
        for(int i=6;i<a.size();i+=2) {
            int k=(i-6)/2;
            joints[k]=index(a.get(i),bones);
            weights[k]=number(a.get(i+1));
            require(weights[k]>=0,"权重不能为负");
            sum+=weights[k];
        }
        require(sum>1e-8f,"权重和必须为正");
        for(int i=0;i<4;i++) weights[i]/=sum;
        return new Point(vec(a,0),number(a.get(3)),number(a.get(4)),0xff000000|Integer.parseInt(rgb,16),joints,weights);
    }
    static SkinAsset read(Reader input) {
        var root=JsonParser.parseReader(input).getAsJsonObject();
        require("Prism.Skin/1".equals(root.get("format").getAsString()),"需要 Prism.Skin/1");
        var bones=new ArrayList<Bone>();
        var names=new HashMap<String,Integer>();
        for(var element:root.getAsJsonArray("bones")) {
            var obj=element.getAsJsonObject();
            String name=obj.get("name").getAsString();
            require(name.matches("[A-Za-z0-9_-]{1,64}") && !names.containsKey(name) && bones.size()<128,"骨骼名称无效、重复或超过 128 根");
            int parent=-1;
            if(obj.has("parent")) {
                parent=names.getOrDefault(obj.get("parent").getAsString(),-1);
                require(parent>=0,"父骨骼必须在子骨骼之前声明");
            }
            var offset=vec(obj.getAsJsonArray("offset"),0);
            var inverse=new Matrix4f().translation(-offset.x,-offset.y,-offset.z);
            if(parent>=0) inverse.mul(bones.get(parent).inverse);
            names.put(name,bones.size());
            bones.add(new Bone(parent,offset,inverse));
        }
        require(!bones.isEmpty(),"缺少骨骼");
        var points=new ArrayList<Point>();
        for(var e:root.getAsJsonArray("vertices")) {
            require(points.size()<100_000,"顶点过多");
            points.add(point(e.getAsJsonArray(),bones.size()));
        }
        var indices=root.getAsJsonArray("indices");
        require(indices.size()>0 && indices.size()%3==0 && indices.size()<=300_000,"需要 1 至 100000 个三角形");
        var vertices=buffer(indices.size()*STRIDE);
        for(int i=0;i<indices.size();i+=3) {
            var a=points.get(index(indices.get(i),points.size()));
            var b=points.get(index(indices.get(i+1),points.size()));
            var c=points.get(index(indices.get(i+2),points.size()));
            var normal=new Vector3f(b.p).sub(a.p).cross(new Vector3f(c.p).sub(a.p));
            require(normal.lengthSquared()>1e-16f,"三角形退化");
            normal.normalize();
            a.put(vertices,normal); b.put(vertices,normal); c.put(vertices,normal);
        }
        var clips=new LinkedHashMap<String,Clip>();
        var animations=root.getAsJsonObject("clips");
        int rows=0;
        for(String name:animations.keySet()) {
            var obj=animations.getAsJsonObject(name);
            float duration=number(obj.get("duration"));
            int fps=obj.has("fps")?index(obj.get("fps"),121):30;
            require(name.matches("[A-Za-z0-9_-]{1,64}") && duration>=.01 && duration<=120 && fps>=1,"动作名称、时长或采样率无效");
            int frames=(int)Math.ceil(duration*fps);
            clips.put(name,new Clip(rows,frames,duration));
            rows+=frames+1;
            require(rows<4096,"骨骼动作合计不能超过 4095 行");
        }
        require(rows>0,"至少需要一个动作");
        int width=bones.size()*3;
        var poses=buffer((rows+1)*width*16);
        clips.forEach((name,clip)->bake(poses,bones,names,clip,animations.getAsJsonObject(name).getAsJsonObject("tracks")));
        for(int i=0;i<width*4;i++) poses.putFloat(poses.getFloat((rows-1)*width*16+i*4));
        return new SkinAsset(vertices.flip().asReadOnlyBuffer(),poses.flip().asReadOnlyBuffer(),width,rows+1,Map.copyOf(clips));
    }
    private static ByteBuffer buffer(int size) { return ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder()); }
    private static void bake(ByteBuffer out,List<Bone> bones,Map<String,Integer> names,Clip clip,JsonObject tracks) {
        var keys=new HashMap<Integer,List<Key>>();
        for(String name:tracks.keySet()) {
            require(names.containsKey(name),"动作引用未知骨骼："+name);
            var list=new ArrayList<Key>();
            float last=-1;
            for(var element:tracks.getAsJsonArray(name)) {
                var a=element.getAsJsonArray();
                require(a.size()==7,"关键帧应为 [秒,平移XYZ,旋转XYZ]");
                float t=number(a.get(0));
                require(t>=0 && t<=clip.duration && t>last,"关键帧时间必须递增且在动作范围内");
                var r=vec(a,4).mul((float)(Math.PI/180));
                list.add(new Key(t,vec(a,1),new Quaternionf().rotationXYZ(r.x,r.y,r.z)));
                last=t;
            }
            require(!list.isEmpty(),"动作轨道为空");
            keys.put(names.get(name),list);
        }
        int[] cursor=new int[bones.size()];
        var world=new Matrix4f[bones.size()];
        Arrays.setAll(world,i->new Matrix4f());
        var q=new Quaternionf(); var p=new Vector3f(); var m=new Matrix4f();
        for(int f=0;f<=clip.intervals;f++) {
            float time=clip.duration*((float)f/clip.intervals);
            for(int i=0;i<bones.size();i++) {
                var bone=bones.get(i);
                if(bone.parent<0) world[i].identity(); else world[i].set(world[bone.parent]);
                world[i].translate(bone.offset);
                var track=keys.get(i);
                if(track!=null) {
                    while(cursor[i]+1<track.size() && track.get(cursor[i]+1).time<=time) cursor[i]++;
                    var a=track.get(cursor[i]); var b=track.get(Math.min(cursor[i]+1,track.size()-1));
                    float t=a==b ? 0 : Math.max(0,(time-a.time)/(b.time-a.time));
                    if(t==0) world[i].translate(a.delta).rotate(q.set(a.rotation).normalize());
                    else world[i].translate(a.delta.lerp(b.delta,t,p)).rotate(a.rotation.slerp(b.rotation,t,q).normalize());
                }
                world[i].mul(bone.inverse,m);
                out.putFloat(m.m00()).putFloat(m.m10()).putFloat(m.m20()).putFloat(m.m30());
                out.putFloat(m.m01()).putFloat(m.m11()).putFloat(m.m21()).putFloat(m.m31());
                out.putFloat(m.m02()).putFloat(m.m12()).putFloat(m.m22()).putFloat(m.m32());
            }
        }
    }
}
