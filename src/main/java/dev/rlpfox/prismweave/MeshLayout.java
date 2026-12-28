package dev.rlpfox.prismweave;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

/** 只在烘焙阶段接触顶点；每个通道的三级细节共享同一段数据。 */
final class MeshLayout {
    static final int STRIDE = 36, MAX_TRIANGLES = 250_000;
    enum Layer { BODY, LIGHT, WATER }
    enum Lod { NEAR, MID, FAR }
    record Vertex(float x, float y, float z, float u, float v, float nx, float ny, float nz, int argb) {
        Vertex {
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z) || !Float.isFinite(u) || !Float.isFinite(v)
                    || !Float.isFinite(nx) || !Float.isFinite(ny) || !Float.isFinite(nz)
                    || Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z))) > 16384)
                throw new IllegalArgumentException("非法网格坐标");
        }
        void put(ByteBuffer dst) {
            dst.putFloat(x).putFloat(y).putFloat(z).putFloat(u).putFloat(v);
            dst.putFloat(nx).putFloat(ny).putFloat(nz);
            dst.put((byte)(argb >>> 16)).put((byte)(argb >>> 8)).put((byte)argb).put((byte)(argb >>> 24));
        }
        float radius2() { return x*x + y*y + z*z; }
    }
    record Face(Vertex a, Vertex b, Vertex c, float area) {}
    static final class Part {
        final Layer layer;
        final boolean detail;
        final List<Face> faces = new ArrayList<>();
        private float area;
        Part(String name) {
            String key = name.toLowerCase(Locale.ROOT);
            detail = key.startsWith("detail_");
            if (detail) key = key.substring(7);
            layer = key.startsWith("water_") ? Layer.WATER : key.startsWith("light_") ? Layer.LIGHT : Layer.BODY;
        }
        void add(Face face) {
            if (!(face.area > 0) || !Float.isFinite(face.area)) throw new IllegalArgumentException("非法三角形面积");
            faces.add(face);
            area += face.area;
        }
    }
    record Range(int first, int near, int mid, int far) {
        int count(Lod lod) { return switch (lod) { case NEAR -> near; case MID -> mid; case FAR -> far; }; }
    }
    record Baked(ByteBuffer data, Map<Layer, Range> ranges, float radius, Bounds bounds) {}
    record Bounds(float x, float y, float z) {
        static Bounds of(ByteBuffer vertices) {
            float x=0, y=0, z=0;
            for(int i=0;i<vertices.limit();i+=STRIDE) {
                x=Math.max(x,Math.abs(vertices.getFloat(i)));
                y=Math.max(y,Math.abs(vertices.getFloat(i+4)));
                z=Math.max(z,Math.abs(vertices.getFloat(i+8)));
            }
            return new Bounds(x,y,z);
        }
    }

    static Baked bake(List<Part> parts) {
        // 主体永不拆散；仅对作者明确标记可移除的独立装饰按总面积排序。
        var sorted = parts.stream().filter(p -> !p.faces.isEmpty()).sorted(Comparator
            .comparing((Part p) -> p.detail).thenComparingDouble(p -> -p.area)).toList();
        int triangles = sorted.stream().mapToInt(p -> p.faces.size()).sum();
        if (triangles <= 0 || triangles > MAX_TRIANGLES) throw new IllegalArgumentException("模型为空或面数超过上限");
        int far = prefix(sorted, triangles * 18 / 100);
        int mid = prefix(sorted, triangles * 45 / 100);
        var ranges = new EnumMap<Layer, Range>(Layer.class);
        var dst = ByteBuffer.allocateDirect(triangles * 3 * STRIDE).order(ByteOrder.nativeOrder());
        float radius2 = 0;
        for (Layer layer : Layer.values()) {
            int first = dst.position() / STRIDE, n = 0, m = 0, f = 0;
            for (int i = 0; i < sorted.size(); i++) {
                var part = sorted.get(i);
                if (part.layer != layer) continue;
                part.faces.sort(Comparator.comparingDouble(Face::area).reversed());
                for (var tri : part.faces) {
                    tri.a.put(dst); tri.b.put(dst); tri.c.put(dst);
                    radius2 = Math.max(radius2, Math.max(tri.a.radius2(), Math.max(tri.b.radius2(), tri.c.radius2())));
                }
                n += part.faces.size() * 3;
                if (i < mid) m = n;
                if (i < far) f = n;
            }
            ranges.put(layer, new Range(first, n, m, f));
        }
        return new Baked(dst.flip().asReadOnlyBuffer().order(ByteOrder.nativeOrder()), Map.copyOf(ranges), (float)Math.sqrt(radius2), Bounds.of(dst));
    }
    private static int prefix(List<Part> parts, int budget) {
        int used = 0, count = 0;
        for (Part p : parts) {
            int size = p.faces.size();
            if (p.detail && used > 0 && used + size > budget) break;
            used += size;
            count++;
        }
        return count;
    }
    // 退远在 18 / 38 格切换，靠近时延迟 1 格，避免边界闪烁。
    static Lod choose(double distance, Lod previous) {
        if (distance >= (previous == Lod.FAR ? 37 : 38)) return Lod.FAR;
        if (distance >= (previous == null || previous == Lod.NEAR ? 18 : 17)) return Lod.MID;
        return Lod.NEAR;
    }
}
