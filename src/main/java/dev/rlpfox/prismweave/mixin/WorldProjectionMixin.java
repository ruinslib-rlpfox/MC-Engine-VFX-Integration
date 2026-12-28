package dev.rlpfox.prismweave.mixin;

import dev.rlpfox.prismweave.TemporalView;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** 只改世界投影上传的参数，不改相机对象、视锥、手持物或界面投影。 */
@Mixin(GameRenderer.class)
abstract class WorldProjectionMixin {
    @ModifyArg(method="renderLevel()V", index=0, require=0,
        at=@At(value="INVOKE",target="Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
    private Matrix4f prism$worldSamples(Matrix4f projection) {
        return TemporalView.capture(projection);
    }
}
