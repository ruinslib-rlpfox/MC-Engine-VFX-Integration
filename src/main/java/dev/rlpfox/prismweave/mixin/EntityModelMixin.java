package dev.rlpfox.prismweave.mixin;

import dev.rlpfox.prismweave.EntityMotion;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 只在原版实际提交该模型时关联实体身份，不重复调用动画或改变可见性。 */
@Mixin(ModelFeatureRenderer.class)
abstract class EntityModelMixin {
    @Inject(method="prepareModel", at=@At("HEAD"), require=0)
    private void prism$beginModel(ModelFeatureRenderer.Submit<?> submit, CallbackInfo ci) {
        EntityMotion.beginModel(submit);
    }

    @Inject(method="prepareModel", at=@At("RETURN"), require=0)
    private void prism$endModel(ModelFeatureRenderer.Submit<?> submit, CallbackInfo ci) {
        EntityMotion.endModel();
    }
}
