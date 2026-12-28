package dev.rlpfox.prismweave;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyModifier;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** 预览菜单和快捷键使用同一套动作，菜单本身不依赖棱光的绘制程序。 */
final class PreviewControls {
    private static final KeyMapping.Category CATEGORY = new KeyMapping.Category(PrismWeave.id("prism"));
    private static final AtomicReference<String> problem = new AtomicReference<>();
    static final String BLOCKED = "前方太近，请面向空地再试";
    private Action openRequested;
    private boolean introduced;

    enum Action {
        MENU("menu", InputConstants.KEY_J, false), EFFECTS("effects", InputConstants.KEY_V, false),
        PERFORMANCE("performance", InputConstants.KEY_K, false), STOP("stop_particles", InputConstants.KEY_K, true),
        PAIR("pair", InputConstants.KEY_F7, true),
        SWORD("sword", InputConstants.KEY_F6, false), MANTA("manta", InputConstants.KEY_F6, true),
        CLIP("clip", InputConstants.KEY_F9, false), GPU("gpu", InputConstants.KEY_F10, false),
        SCHOOL("school", InputConstants.KEY_F10, true), STAR_RAIN("star_rain", InputConstants.KEY_F9, true),
        STATS("stats", InputConstants.KEY_F7, false),
        QUALITY("quality", InputConstants.KEY_F8, false);

        final KeyMapping key;
        boolean held;
        Action(String name, int code, boolean shift) {
            key = new KeyMapping("key." + PrismWeave.MOD_ID + "." + name, KeyConflictContext.IN_GAME,
                shift ? KeyModifier.SHIFT : KeyModifier.NONE, InputConstants.Type.KEYBOARD, code, CATEGORY);
        }
        String shortcut() { return key.getTranslatedKeyMessage().getString(); }
        boolean clicked() {
            boolean clicked = key.consumeClick();
            while (key.consumeClick()) { /* 同一帧内的重复输入只切换一次 */ }
            boolean fire = clicked && !held;
            held = key.isDown();
            return fire;
        }
    }

    void register(RegisterKeyMappingsEvent event) {
        event.registerCategory(CATEGORY);
        for (Action action : Action.values()) event.register(action.key);
    }
    final ParticleArrayPreview array = new ParticleArrayPreview();
    void drawGrid(PrismGraph.Frame frame) { array.draw(frame); }
    void commands(RegisterClientCommandsEvent event) {
        var root = Commands.literal(PrismWeave.MOD_ID).executes(ctx -> {
            // 等聊天栏关闭后再打开，避免被发送命令后的关闭操作覆盖。
            openRequested = Action.MENU;
            return 1;
        });
        root.then(Commands.literal("particles").executes(ctx -> { openRequested=Action.PERFORMANCE; return 1; }));
        root.then(Commands.literal("effects").executes(ctx -> { openRequested=Action.EFFECTS; return 1; }));
        var grid = Commands.literal("grid").executes(ctx -> array.request(40,"front"));
        grid.then(Commands.literal("stop").executes(ctx -> array.request(0,"stop")));
        grid.then(Commands.literal("lamp").executes(ctx -> array.request(6,"lamp",UeMaterial.Lighting.UNLIT))
            .then(Commands.literal("stress").executes(ctx -> array.request(6,"lamp_stress",UeMaterial.Lighting.UNLIT))));
        var compare = Commands.literal("compare");
        for (String group : new String[]{"a", "b", "c", "d", "e", "f", "g", "h", "off"})
            compare.then(Commands.literal(group).executes(ctx -> array.compare("abcdefgh".indexOf(group))));
        compare.executes(ctx -> array.compare(PrismSettings.LIGHT_PANELS));
        compare.then(Commands.literal("light").executes(ctx -> array.compare(PrismSettings.LIGHT_PANELS)));
        compare.then(Commands.literal("post").executes(ctx -> array.compare(PrismSettings.POST_PANELS)));
        grid.then(compare);
        for (int distance : new int[]{40,64,128,256}) {
            var range = Commands.literal(Integer.toString(distance)).executes(ctx -> array.request(distance,"front"));
            for (String view : new String[]{"front","side","above","below","orbit"}) {
                var angle = Commands.literal(view).executes(ctx -> array.request(distance,view));
                for (var mode : UeMaterial.Lighting.values())
                    angle.then(Commands.literal(mode.name().toLowerCase(java.util.Locale.ROOT))
                        .executes(ctx -> array.request(distance,view,mode)));
                range.then(angle);
            }
            grid.then(range);
        }
        var dispatcher = event.getDispatcher();
        dispatcher.register(root.then(grid));
        // 取合并后的节点，让旧命令也能访问模型和动作分支。直接输入别名时不走重定向。
        var target = dispatcher.getRoot().getChild(PrismWeave.MOD_ID);
        dispatcher.register(Commands.literal("prismfx").executes(target.getCommand()).redirect(target));
    }
    static void warn(String message) { problem.set(message); }
    void tick(Minecraft mc, PrismSettings settings, BooleanSupplier failed, IntConsumer quality, Consumer<Action> run) {
        boolean inWorld = mc.level != null && mc.player != null;
        boolean ready = inWorld && mc.gui.screen() == null;
        if (settings.comparing() && mc.gui.screen() instanceof PrismScreen) {
            settings.compareGrid(-1);
            warn("打开画面设置，已退出阵列对照并恢复原设置");
        }
        array.tick(mc, inWorld, ready, !failed.getAsBoolean(), settings);
        if (!inWorld) {
            openRequested = null;
            problem.set(null);
        }
        if (ready) {
            if (!introduced) {
                introduced = true;
                mc.player.sendSystemMessage(Component.literal("棱光  ·  " + Action.EFFECTS.shortcut() + " 特效开关  ·  " + Action.MENU.shortcut() + " 或 /prismweave 选择预览"));
            }
            var error = problem.getAndSet(null);
            if (error != null) {
                var text = Component.literal("棱光  ·  " + error);
                mc.player.sendOverlayMessage(text);
                mc.player.sendSystemMessage(text);
            }
        }
        // 先收齐不同按键，再每次处理一个。相同动作至多排队一次，不积压长按事件。
        if (!ready || pendingLevel != mc.level) pending.clear();
        pendingLevel = mc.level;
        if (openRequested!=null && ready) pending.addFirst(openRequested);
        for (Action action : Action.values()) {
            if (action.clicked() && ready) pending.add(action);
        }
        if (!ready || pending.isEmpty()) return;
        openRequested = null;
        var next = pending.removeFirst();
        if (next == Action.MENU || next==Action.PERFORMANCE) {
            pending.clear();
            mc.gui.setScreen(new PrismScreen(settings, failed, quality, run, next==Action.PERFORMANCE));
        } else run.accept(next);
    }
    private Object pendingLevel;
    private final java.util.LinkedHashSet<Action> pending = new java.util.LinkedHashSet<>();

    /** 缩短被墙挡住的预览距离。贴墙时明确提示，不把模型放进墙后。 */
    static Vec3 target(Minecraft mc, double range) {
        var player = mc.player;
        Vec3 eye = player.getEyePosition();
        var hit = player.pick(range, 1, false);
        if (hit.getType() == HitResult.Type.BLOCK) range = eye.distanceTo(hit.getLocation()) - .65;
        if (range < 1.3) return null;
        return eye.add(player.getLookAngle().scale(range));
    }

}
