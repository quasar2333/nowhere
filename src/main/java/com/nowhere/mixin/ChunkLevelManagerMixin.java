package com.nowhere.mixin;

import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ChunkLevelManager;
import net.minecraft.util.math.ChunkSectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkLevelManager.class)
public class ChunkLevelManagerMixin {

    @Inject(method = "handleChunkLeave", at = @At("HEAD"), cancellable = true)
    private void onHandleChunkLeave(ChunkSectionPos pos, ServerPlayerEntity player, CallbackInfo ci) {
        if (player.isRemoved()) {
            ci.cancel();
        }
    }
}
