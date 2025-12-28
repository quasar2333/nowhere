package com.nowhere.mixin;

import net.minecraft.block.Blocks;
import net.minecraft.registry.RegistryKey;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.ChunkRegion;
import net.minecraft.world.StructureWorldAccess;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeKeys;
import net.minecraft.world.biome.source.BiomeSource;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.StructureAccessor;
import net.minecraft.world.gen.chunk.Blender;
import net.minecraft.world.gen.chunk.ChunkGenerator;
import net.minecraft.world.gen.chunk.NoiseChunkGenerator;
import net.minecraft.world.gen.noise.NoiseConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.concurrent.CompletableFuture;

/**
 * Unified Mixin for void world generation in Overworld and End dimensions.
 */
@Mixin(NoiseChunkGenerator.class)
public abstract class VoidWorldMixin extends ChunkGenerator {

    private static final double END_MAIN_ISLAND_RADIUS = 300.0;
    private static final double END_RING1_RADIUS = 370721.0;

    public VoidWorldMixin(BiomeSource biomeSource) {
        super(biomeSource);
    }

    // ==================== Dimension Detection (Biome-based fallback) ====================
    
    private boolean isOverworldByBiome() {
        boolean hasOverworldBiome = this.biomeSource.getBiomes().stream().anyMatch(entry -> 
            entry.matchesKey(BiomeKeys.PLAINS) || 
            entry.matchesKey(BiomeKeys.FOREST) ||
            entry.matchesKey(BiomeKeys.OCEAN)
        );
        boolean hasNetherBiome = this.biomeSource.getBiomes().stream().anyMatch(entry -> 
            entry.matchesKey(BiomeKeys.NETHER_WASTES) || 
            entry.matchesKey(BiomeKeys.CRIMSON_FOREST)
        );
        boolean hasEndBiome = this.biomeSource.getBiomes().stream().anyMatch(entry -> 
            entry.matchesKey(BiomeKeys.THE_END)
        );
        return hasOverworldBiome && !hasNetherBiome && !hasEndBiome;
    }
    
    private boolean isTheEndByBiome() {
        return this.biomeSource.getBiomes().stream().anyMatch(entry -> 
            entry.matchesKey(BiomeKeys.THE_END)
        );
    }
    
    // Direct dimension check using world access
    private boolean isOverworld(StructureWorldAccess world) {
        return world.toServerWorld().getRegistryKey() == World.OVERWORLD;
    }
    
    private boolean isTheEnd(StructureWorldAccess world) {
        return world.toServerWorld().getRegistryKey() == World.END;
    }
    
    private boolean isOverworld(ChunkRegion region) {
        return region.toServerWorld().getRegistryKey() == World.OVERWORLD;
    }
    
    private boolean isTheEnd(ChunkRegion region) {
        return region.toServerWorld().getRegistryKey() == World.END;
    }

    // ==================== End Dimension Helpers ====================
    
    private double getChunkDistance(ChunkPos pos) {
        long blockX = pos.getStartX() + 8;
        long blockZ = pos.getStartZ() + 8;
        return Math.sqrt(blockX * blockX + blockZ * blockZ);
    }

    private boolean isEndMainIsland(ChunkPos pos) {
        return getChunkDistance(pos) < END_MAIN_ISLAND_RADIUS;
    }

    private boolean isEndRing1(ChunkPos pos) {
        double dist = getChunkDistance(pos);
        return dist >= END_MAIN_ISLAND_RADIUS && dist < END_RING1_RADIUS;
    }

    // ==================== Noise Generation ====================
    
    @Inject(method = "populateNoise", at = @At("HEAD"), cancellable = true)
    private void onPopulateNoise(Blender blender, NoiseConfig noiseConfig, StructureAccessor structureAccessor, 
                                  Chunk chunk, CallbackInfoReturnable<CompletableFuture<Chunk>> cir) {
        ChunkPos pos = chunk.getPos();
        
        if (isOverworldByBiome()) {
            // Overworld: Cancel noise generation for true void world
            // Previous crash issue should be fixed by ChunkLevelManagerMixin
            cir.setReturnValue(CompletableFuture.completedFuture(chunk));
        } else if (isTheEndByBiome()) {
            // End: Cancel noise for Main Island and Ring 1
            if (isEndMainIsland(pos) || isEndRing1(pos)) {
                cir.setReturnValue(CompletableFuture.completedFuture(chunk));
            }
        }
        // Nether: Normal generation
    }

    // ==================== Surface Building ====================
    
    @Inject(method = "buildSurface", at = @At("HEAD"), cancellable = true)
    private void onBuildSurface(ChunkRegion region, StructureAccessor structures, NoiseConfig noiseConfig, 
                                 Chunk chunk, CallbackInfo ci) {
        ChunkPos pos = chunk.getPos();
        
        if (isOverworld(region)) {
            ci.cancel();
        } else if (isTheEnd(region)) {
            if (isEndMainIsland(pos) || isEndRing1(pos)) {
                ci.cancel();
            }
        }
    }

    // ==================== Feature Generation ====================
    
    // Override generateFeatures from parent ChunkGenerator class
    @Override
    public void generateFeatures(StructureWorldAccess world, Chunk chunk, StructureAccessor structureAccessor) {
        ChunkPos pos = chunk.getPos();
        
        if (isOverworld(world)) {
            // Overworld: Skip ALL feature generation (including ruined portals with netherrack)
            // Only generate our custom End Portal Frame
            if (pos.x == 62 && pos.z == 62) {
                BlockPos framePos = new BlockPos(1000, 64, 1000);
                generateEndPortalFrame(world, framePos);
            }
            // Do NOT call super - this prevents structures like ruined portals from generating
            return;
        } else if (isTheEnd(world)) {
            if (isEndMainIsland(pos) || isEndRing1(pos)) {
                // End Main Island & Ring 1: Skip feature generation entirely
                return;
            }
        }
        
        // Nether and End Ring 2+: Normal feature generation
        super.generateFeatures(world, chunk, structureAccessor);
    }

    // ==================== Helper Methods ====================

    private void generateEndPortalFrame(StructureWorldAccess world, BlockPos center) {
        int y = center.getY();
        int cx = center.getX();
        int cz = center.getZ();

        // North Side (faces South)
        for (int i = -1; i <= 1; i++) {
            world.setBlockState(new BlockPos(cx + i, y, cz - 2), 
                Blocks.END_PORTAL_FRAME.getDefaultState()
                .with(net.minecraft.block.EndPortalFrameBlock.EYE, true)
                .with(net.minecraft.block.EndPortalFrameBlock.FACING, net.minecraft.util.math.Direction.SOUTH), 3);
        }
        
        // South Side (faces North)
        for (int i = -1; i <= 1; i++) {
            world.setBlockState(new BlockPos(cx + i, y, cz + 2), 
                Blocks.END_PORTAL_FRAME.getDefaultState()
                .with(net.minecraft.block.EndPortalFrameBlock.EYE, true)
                .with(net.minecraft.block.EndPortalFrameBlock.FACING, net.minecraft.util.math.Direction.NORTH), 3);
        }
        
        // West Side (faces East)
        for (int i = -1; i <= 1; i++) {
            world.setBlockState(new BlockPos(cx - 2, y, cz + i), 
                Blocks.END_PORTAL_FRAME.getDefaultState()
                .with(net.minecraft.block.EndPortalFrameBlock.EYE, true)
                .with(net.minecraft.block.EndPortalFrameBlock.FACING, net.minecraft.util.math.Direction.EAST), 3);
        }
        
        // East Side (faces West)
        for (int i = -1; i <= 1; i++) {
            world.setBlockState(new BlockPos(cx + 2, y, cz + i), 
                Blocks.END_PORTAL_FRAME.getDefaultState()
                .with(net.minecraft.block.EndPortalFrameBlock.EYE, true)
                .with(net.minecraft.block.EndPortalFrameBlock.FACING, net.minecraft.util.math.Direction.WEST), 3);
        }
        
        // Fill Portal Blocks
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                world.setBlockState(new BlockPos(cx + x, y, cz + z), Blocks.END_PORTAL.getDefaultState(), 3);
            }
        }
    }
}
