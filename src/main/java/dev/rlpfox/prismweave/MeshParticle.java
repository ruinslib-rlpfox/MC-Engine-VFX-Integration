package dev.rlpfox.prismweave;

import java.util.Objects;

/** 模型使用游戏轴向，+Z 为前方。动画时间相对粒子出生时刻。 */
public record MeshParticle(String model, Facing facing, float scale, float roll, String clip,
                           float rate, boolean loop, boolean randomPhase) {
    public enum Facing { World, Velocity, Camera }
    public MeshParticle {
        Objects.requireNonNull(facing);
        if (!model.matches("[a-z0-9_.-]+:(?:[a-z0-9_-]+/)+[a-z0-9_-]+\\.(obj|skin\\.json)") || model.contains(".."))
            throw new IllegalArgumentException("Model 需要带命名空间的 .obj 或 .skin.json 路径");
        if (!(scale > 0 && scale <= 100 && Math.abs(roll) <= 3600 && rate >= 0 && rate <= 32))
            throw new IllegalArgumentException("网格缩放、初始转角或播放速率超出范围");
        if (model.endsWith(".obj") ? !clip.isEmpty() || randomPhase || rate != 1 || !loop : !clip.matches("[A-Za-z0-9_-]{1,64}"))
            throw new IllegalArgumentException("骨骼模型需要 Clip，OBJ 不使用动画参数");
        if (randomPhase && !loop) throw new IllegalArgumentException("随机起始相位需要循环播放");
    }
    public boolean skinned() { return !clip.isEmpty(); }
}
