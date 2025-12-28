package com.nowhere.mixin;

import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ChunkLevelManager;
import net.minecraft.util.math.ChunkSectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Defensive mixin to prevent NullPointerException in ChunkLevelManager.handleChunkLeave
 * during dimension teleportation. This is a workaround for a Minecraft 1.21.7 issue where
 * internal state can be null when a player teleports through a portal.
 */
@Mixin(ChunkLevelManager.class)
public class ChunkLevelManagerMixin {

    @Inject(method = "handleChunkLeave", at = @At("HEAD"), cancellable = true)
    private void onHandleChunkLeave(ChunkSectionPos pos, ServerPlayerEntity player, CallbackInfo ci) {
        // Cancel if player is being removed due to dimension change to prevent NPE
        if (player.isRemoved()) {
            ci.cancel();
        }
    }
}
