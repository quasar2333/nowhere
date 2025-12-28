package com.nowhere.mixin;

import net.minecraft.util.math.random.Random;
import net.minecraft.world.ServerWorldAccess;
import net.minecraft.world.gen.feature.EndSpikeFeature;
import net.minecraft.world.gen.feature.EndSpikeFeatureConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EndSpikeFeature.class)
public class EndSpikeMixin {

    @Inject(method = "generateSpike", at = @At("HEAD"), cancellable = true)
    private void onGenerateSpike(ServerWorldAccess world, Random random, EndSpikeFeatureConfig config, 
                                  EndSpikeFeature.Spike spike, CallbackInfo ci) {
        ci.cancel();
    }
}
