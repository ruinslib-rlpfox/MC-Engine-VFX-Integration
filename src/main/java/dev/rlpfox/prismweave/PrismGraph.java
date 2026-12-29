package dev.rlpfox.prismweave;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.function.Consumer;

/** Client API. All GPU objects are borrowed for the duration of the callback only. */
public final class PrismGraph {
    private PrismGraph() {}

    /** Native passes are already open. Do not close them or start a nested pass. */
    public record World(LevelRenderState level, RenderPass pass, RenderLevelStageEvent event) {}
    public static final Stage<World> OPAQUE = new Stage<>("opaque");
    public static final Stage<World> TRANSLUCENT_PARTICLES = new Stage<>("translucent_particles");

    public enum Image { SCENE, DEPTH, FILTERED, LIGHT, FACTORS, HDR, LAST_FRAME, NEXT_FRAME, BLOOM, BLUR, HALO, PREVIOUS_EXPOSURE, EXPOSURE, AA_SOURCE, MOTION, LAST_TAG, NEXT_TAG }
    public interface Frame {
        LevelRenderState level();
        int width();
        int height();
        int quality();
        CommandEncoder encoder();
        GpuBufferSlice uniforms();
        GpuBufferSlice projection();
        GpuTextureView image(Image name);
        /** Write a complete replacement. The current HDR stays readable until the callback succeeds. */
        void replaceHdr(Consumer<GpuTextureView> draw);
    }
    public static final Stage<Frame> CAPTURE = new Stage<>("capture");
    /** Update persistent emitter state before lighting. SCENE and DEPTH are available. */
    public static final Stage<Frame> SIMULATION = new Stage<>("simulation");
    public static final Stage<Frame> LIGHTING = new Stage<>("lighting");
    public static final Stage<StaticMeshes.Scene> MESHES = new Stage<>("meshes");
    public static final Stage<SkeletalMeshes.Scene> SKELETONS = new Stage<>("skeletons");
    public static final Stage<Frame> HDR_EFFECTS = new Stage<>("hdr_effects");
    public static final Stage<Frame> BLOOM = new Stage<>("bloom");
    public static final Stage<Frame> EXPOSURE = new Stage<>("exposure");
    public static final Stage<Frame> COMPOSITE = new Stage<>("composite");
    public static final Stage<Frame> DISPLAY = new Stage<>("display");
    private static final List<Stage<Frame>> POST = List.of(CAPTURE, SIMULATION, LIGHTING, HDR_EFFECTS, BLOOM, EXPOSURE, COMPOSITE, DISPLAY);
    private static final List<Stage<Frame>> ASSETS = List.of(CAPTURE, SIMULATION, HDR_EFFECTS);
    // 一帧只选一次路径。对照画面在 LIGHTING 入口接管，不能重复运行模拟和外部节点。
    enum FramePlan {
        ASSET_ONLY(ASSETS, true), WORLD(POST, true), DIFFERENCE(POST, false),
        COMPARISON(List.of(CAPTURE, SIMULATION, LIGHTING), false);

        final List<Stage<Frame>> sequence;
        final boolean models;
        FramePlan(List<Stage<Frame>> sequence, boolean models) {
            this.sequence = sequence;
            this.models = models;
        }
        static FramePlan select(PrismSettings.Snapshot settings) {
            if (!settings.on(PrismSettings.Key.QUALITY)) return ASSET_ONLY;
            if (settings.grid >= 0) return COMPARISON;
            return settings.on(PrismSettings.Key.DIFF) ? DIFFERENCE : WORLD;
        }
    }
    static List<Stage<Frame>> stages(int quality) { return quality == 0 ? ASSETS : POST; }

    public interface Registration extends AutoCloseable {
        @Override void close();
        void setEnabled(boolean enabled);
        boolean enabled();
    }
    private static final class Node<T> implements Registration {
        final Stage<T> owner;
        final Identifier id;
        final int order;
        final Consumer<T> callback;
        final boolean required;
        volatile boolean enabled = true;
        volatile boolean closed;
        Node(Stage<T> owner, Identifier id, int order, Consumer<T> callback, boolean required) {
            this.owner = owner;
            this.id = Objects.requireNonNull(id);
            this.order = order;
            this.callback = Objects.requireNonNull(callback);
            this.required = required;
        }
        public boolean enabled() { return enabled && !closed; }
        public void setEnabled(boolean value) { enabled = value; }
        public void close() { closed = true; owner.remove(this); }
    }
    public static final class Stage<T> {
        private final String name;
        private volatile List<Node<T>> nodes = List.of();
        private Stage(String name) { this.name = name; }
        public Registration register(Identifier id, int order, Consumer<T> callback) {
            return add(id, order, callback, false);
        }
        void builtin(Identifier id, Consumer<T> callback) { add(id, 0, callback, true); }
        private synchronized Registration add(Identifier id, int order, Consumer<T> callback, boolean required) {
            var list = new ArrayList<>(nodes);
            for (var node : list) if (node.id.equals(id)) throw new IllegalArgumentException(name + ": 重复节点 " + id);
            var node = new Node<>(this, id, order, callback, required);
            list.add(node);
            list.sort(Comparator.<Node<T>>comparingInt(n -> n.order).thenComparing(n -> n.id.toString()));
            nodes = List.copyOf(list);
            return node;
        }
        private synchronized void remove(Node<T> node) {
            var list = new ArrayList<>(nodes);
            list.remove(node);
            nodes = List.copyOf(list);
        }
        public List<Identifier> order() { return nodes.stream().map(n -> n.id).toList(); }
        void run(T context) {
            for (var node : nodes) {
                if (!node.enabled()) continue;
                try {
                    node.callback.accept(context);
                } catch (RuntimeException error) {
                    if (node.required) throw error;
                    node.setEnabled(false);
                    if (node.id.getNamespace().equals(PrismWeave.MOD_ID))
                        PreviewControls.warn("特效已暂停：" + node.id.getPath() + "，详情见日志 PrismGraph");
                    LoggerFactory.getLogger("PrismGraph").error("已暂停特效节点 {} / {}", name, node.id, error);
                }
            }
        }
    }
}
