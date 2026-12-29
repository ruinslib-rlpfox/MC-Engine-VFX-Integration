package dev.rlpfox.prismweave.mixin;

import dev.rlpfox.prismweave.EntityMotion;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelPart.Cube.class)
abstract class EntityCubeMixin {
    @Inject(method="compile", at=@At("HEAD"), require=0)
    private void prism$part(PoseStack.Pose pose, VertexConsumer vertices, int light, int overlay, int color, CallbackInfo ci) {
        EntityMotion.capture((ModelPart.Cube)(Object)this, pose);
    }
}
