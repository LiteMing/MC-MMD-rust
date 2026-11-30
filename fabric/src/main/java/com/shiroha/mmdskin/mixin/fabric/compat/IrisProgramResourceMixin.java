package com.shiroha.mmdskin.mixin.fabric.compat;

import com.shiroha.mmdskin.compat.iris.IrisEntityShaderPatch;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.programs.ShaderCreator$IrisProgramResourceFactory", remap = false)
abstract class IrisProgramResourceMixin {
    @Shadow @Final @Mutable private String vertex;
    @Shadow @Final @Mutable private String fragment;

    @Inject(method = "<init>(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V",
            at = @At("RETURN"), require = 0)
    private void mmdskin$addEntityMaterial(String json, String originalVertex, String geometry,
                                            String tessControl, String tessEval, String originalFragment, CallbackInfo ci) {
        if (geometry != null || tessControl != null || tessEval != null) return;
        IrisEntityShaderPatch.Sources sources = IrisEntityShaderPatch.patch(json, originalVertex, originalFragment);
        if (sources != null) {
            vertex = sources.vertex();
            fragment = sources.fragment();
        }
    }
}
