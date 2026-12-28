package dev.rlpfox.prismweave;

import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.dispatch.ModelState;
import net.minecraft.client.resources.model.*;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.resources.Identifier;
import net.minecraft.util.context.ContextMap;
import net.neoforged.neoforge.client.model.obj.ObjGeometry;
import net.neoforged.neoforge.client.model.obj.ObjLoader;
import net.neoforged.neoforge.client.model.quad.BakedNormals;
import net.neoforged.neoforge.client.model.standalone.UnbakedStandaloneModel;
import org.joml.Vector3f;
import org.slf4j.LoggerFactory;
import java.util.ArrayList;
import java.util.Optional;
import static dev.rlpfox.prismweave.MeshLayout.*;

/** 使用 NeoForge 的 OBJ 和 MTL 解析器，原生补出的第四点不进入显存。 */
record ObjMesh(Identifier location) implements UnbakedStandaloneModel<Optional<Baked>> {
    private static final ModelState IDENTITY = new ModelState() {};
    public void resolveDependencies(ResolvableModel.Resolver resolver) {}
    public Optional<Baked> bake(ModelBaker baker, ModelDebugName debug) {
        try {
            var geometry = ObjLoader.INSTANCE.loadGeometry(new ObjGeometry.Settings(location, false, false, false, false, null));
            var slots = new TextureSlots.Resolver().addLast(new TextureSlots.Data.Builder()
                .addTexture("prism", new Material(Identifier.parse("minecraft:block/white_concrete"))).build()).resolve(debug);
            var parts = new ArrayList<Part>();
            int total = 0;
            for (var root : geometry.getRootParts()) {
                var quads = new QuadCollection.Builder();
                root.addQuads(quads, slots, baker, IDENTITY, debug, ContextMap.EMPTY);
                var part = new Part(root.name());
                for (var quad : quads.build().getAll()) {
                    triangle(part, quad, 0, 1, 2);
                    triangle(part, quad, 0, 2, 3);
                    if (total + part.faces.size() > MAX_TRIANGLES) throw new IllegalArgumentException("网格过大");
                }
                total += part.faces.size();
                parts.add(part);
            }
            return Optional.of(MeshLayout.bake(parts));
        } catch (RuntimeException error) {
            LoggerFactory.getLogger("PrismMesh").error("无法烘焙 {}，请检查 OBJ 分组和 MTL 的 #prism 材质槽", location, error);
            return Optional.empty();
        }
    }
    private static void triangle(Part part, BakedQuad q, int a, int b, int c) {
        var normal = new Vector3f(q.position(b)).sub(q.position(a)).cross(new Vector3f(q.position(c)).sub(q.position(a)));
        float area = normal.length();
        if (area <= 1e-12f) return;
        normal.div(area);
        part.add(new Face(vertex(q, a, normal), vertex(q, b, normal), vertex(q, c, normal), area * .5f));
    }
    private static Vertex vertex(BakedQuad q, int i, Vector3f fallback) {
        var p = q.position(i);
        var sprite = q.materialInfo().sprite();
        long uv = q.packedUV(i);
        float u = (UVPair.unpackU(uv) - sprite.getU0()) / (sprite.getU1() - sprite.getU0());
        float v = (UVPair.unpackV(uv) - sprite.getV0()) / (sprite.getV1() - sprite.getV0());
        int packed = q.bakedNormals().normal(i);
        var n = BakedNormals.isUnspecified(packed) ? fallback : BakedNormals.unpack(packed, new Vector3f());
        if (n.lengthSquared() < 1e-6f) n = fallback;
        return new Vertex(p.x(), p.y(), p.z(), u, v, n.x, n.y, n.z, q.bakedColors().color(i));
    }
}
