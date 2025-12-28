package com.nowhere;

import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.block.Blocks;
import net.minecraft.block.SculkShriekerBlock;
import net.minecraft.entity.EntityType;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.structure.StructurePlacementData;
import net.minecraft.structure.StructureTemplate;
import net.minecraft.structure.StructureTemplateManager;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import java.util.Optional;

public class ModEventHandler {

    public static void register() {
        // 1. Nether Spawn Logic
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayerEntity player = handler.player;
            // Check if it's the first time joining? 
            // User said "First world creation/join".
            // If the player has no played stats, or we can check a custom tag.
            // Or simpler: If they are in the Overworld at spawn?
            // But they might have played before.
            // "Player starts on Nether Roof".
            // We should enforce this for new players.
            
            if (!player.getCommandTags().contains("nowhere.started")) {
                ServerWorld nether = server.getWorld(World.NETHER);
                if (nether != null) {
                    // Spawn on roof.
                    // Bedrock is at Y=127. Spawn at 128.
                    // Safe spot at 0, 0?
                    double x = 0.5;
                    double z = 0.5;
                    double y = 128.0;
                    
                    player.teleport(nether, x, y, z, java.util.Set.of(), 0, 0, true);
                    player.setSpawnPoint(new ServerPlayerEntity.Respawn(World.NETHER, new BlockPos((int)x, (int)y, (int)z), 0f, true), false);
                    player.addCommandTag("nowhere.started");
                    
                    // Workaround for severe desync/ghost bugs on first world creation:
                    // Kick the player after 5 seconds to force a re-login.
                    // User confirmed that relogging fixes the "spirit separation" and interaction bugs.
                    scheduleTask(nether, 100, () -> {
                        if (!player.isRemoved()) {
                            player.networkHandler.disconnect(net.minecraft.text.Text.of("Nowhere Initialized\nPlease Re-login to sync world state"));
                        }
                    });
                }
            }
        });

        // 2. Dimension Travel Logic - Use AFTER_PLAYER_CHANGE_WORLD (AFTER_ENTITY_CHANGE_WORLD doesn't fire for players!)
        ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register((player, origin, destination) -> {
            String fromDim = origin.getRegistryKey().getValue().toString();
            String toDim = destination.getRegistryKey().getValue().toString();

            // Nether -> Overworld
            NowhereMod.LOGGER.info("[Nowhere] Dimension change: {} -> {}", fromDim, toDim);
            if (fromDim.equals("minecraft:the_nether") && toDim.equals("minecraft:overworld")) {
                NowhereMod.LOGGER.info("[Nowhere] Triggering Nether->Overworld handler");
                handleNetherToOverworld(player, destination);
            }
            
            // Overworld -> End
            if (fromDim.equals("minecraft:overworld") && toDim.equals("minecraft:the_end")) {
                NowhereMod.LOGGER.info("[Nowhere] Triggering Overworld->End handler");
                handleOverworldToEnd(player, destination);
            }
        });
    }

    private static void handleNetherToOverworld(ServerPlayerEntity player, ServerWorld overworld) {
        // "First time" check?
        if (player.getCommandTags().contains("nowhere.entered_overworld")) {
            NowhereMod.LOGGER.info("[Nowhere] Skipping Nether->Overworld handler: Player already has 'nowhere.entered_overworld' tag");
            return;
        }
        player.addCommandTag("nowhere.entered_overworld");

        final BlockPos playerPos = player.getBlockPos();
        NowhereMod.LOGGER.info("[Nowhere] Player arrived at {}. Scheduling trap sequence in 80 ticks...", playerPos);

        // Schedule trap execution after 80 ticks (4 seconds) to ensure client sync
        scheduleTask(overworld, 80, () -> {
            // Find the portal they came through by searching for portal blocks around the player
            // Use a slightly larger radius in case of offset
            PortalInfo portalInfo = findPortalInfo(overworld, playerPos, 16);
            
            if (portalInfo != null) {
                NowhereMod.LOGGER.info("[Nowhere] Found portal: Axis={}, Bounds={}", portalInfo.axis, portalInfo.bounds);
                
                // Determine shrieker positions based on portal bounds
                java.util.List<BlockPos> shriekerPositions = calculateShriekerPositions(portalInfo);
                
                // 1. Break Portal first (remove Obsidian frame and Portal blocks)
                // We do this BEFORE placing shriekers to ensure we don't break the new shriekers,
                // and to ensure the frame is gone.
                breakPortal(overworld, portalInfo.bounds);
                
                // 2. Place Shriekers
                for (BlockPos sPos : shriekerPositions) {
                    // Place a sculk block below for support
                    overworld.setBlockState(sPos.down(), Blocks.SCULK.getDefaultState(), 3);
                    
                    // Place Sculk Shrieker with can_summon=true
                    overworld.setBlockState(sPos, Blocks.SCULK_SHRIEKER.getDefaultState()
                        .with(SculkShriekerBlock.CAN_SUMMON, true), 3);
                    
                    // Ensure space above shrieker is clear
                    overworld.setBlockState(sPos.up(), Blocks.AIR.getDefaultState(), 3);
                    overworld.setBlockState(sPos.up(2), Blocks.AIR.getDefaultState(), 3);
                }
                NowhereMod.LOGGER.info("[Nowhere] Placed {} shriekers", shriekerPositions.size());
                
                // 3. Set Respawn Point on TOP of the first shrieker
                if (!shriekerPositions.isEmpty()) {
                    player.setSpawnPoint(new ServerPlayerEntity.Respawn(World.OVERWORLD, shriekerPositions.get(0).up(), 0f, true), false);
                }
                
                // 4. Kill/Cleanup
                // Schedule immediate kill (we already waited 80 ticks)
                scheduleDelayedKill(overworld, player, 1);
            } else {
                NowhereMod.LOGGER.warn("[Nowhere] Could not find Nether Portal near player!");
                // Fallback: Just kill and maybe clear area?
                BlockPos fallback = findLowestObsidian(overworld, playerPos, 5);
                if (fallback != null) {
                    breakPortal(overworld, new net.minecraft.util.math.Box(fallback));
                }
                scheduleDelayedKill(overworld, player, 1);
            }
        });
    }
    
    private static void scheduleTask(ServerWorld world, int ticks, Runnable task) {
        if (ticks <= 0) {
            task.run();
            return;
        }
        // Helper to delay execution by 'ticks'
        // Since we don't have a direct scheduler, we chain server executes which run once per tick roughly
        world.getServer().execute(() -> {
            // This runs next tick
            scheduleTask(world, ticks - 1, task);
        });
    }
    
    private static void scheduleDelayedKill(ServerWorld world, ServerPlayerEntity player, int ticksDelay) {
        if (ticksDelay <= 0) {
            if (player.isAlive() && !player.isRemoved()) {
                NowhereMod.LOGGER.info("[Nowhere] Killing player: {}", player.getName().getString());
                
                // Method 1: Direct health set
                player.setHealth(0.0f);
                
                // Method 2: Damage source
                player.damage(world, world.getDamageSources().outOfWorld(), Float.MAX_VALUE);
                
                // Method 3: Kill command as backup
                world.getServer().getCommandManager().executeWithPrefix(
                    world.getServer().getCommandSource().withSilent(),
                    "kill " + player.getName().getString()
                );
            }
            return;
        }
        world.getServer().execute(() -> {
            scheduleDelayedKill(world, player, ticksDelay - 1);
        });
    }
    
    private static void handleOverworldToEnd(ServerPlayerEntity player, ServerWorld endWorld) {
        if (player.getCommandTags().contains("nowhere.entered_end")) {
            NowhereMod.LOGGER.info("[Nowhere] Skipping Overworld->End handler: Player already has 'nowhere.entered_end' tag");
            return;
        }
        player.addCommandTag("nowhere.entered_end");
        
        // Clear ALL Entities on Main Island (Dragon, Crystals, and everything else)
        // Main Island radius ~300.
        // Specification requires removing: Dragon, Obsidian pillars, Iron bars, End Crystals, 
        // Return portal (bedrock/portal blocks), and the End Stone island itself.
        // Blocks are cleared by VoidEndMixin; here we clear all entities.
        net.minecraft.util.math.Box mainIslandBox = new net.minecraft.util.math.Box(-300, -100, -300, 300, 300, 300);
        
        // Clear ALL entities in the main island area (except players)
        endWorld.getEntitiesByClass(net.minecraft.entity.Entity.class, mainIslandBox, 
            entity -> !(entity instanceof ServerPlayerEntity))
            .forEach(entity -> entity.discard());
        
        // Set Spawn to 400010 56 -20
        BlockPos spawnPos = new BlockPos(400010, 56, -20);
        player.setSpawnPoint(new ServerPlayerEntity.Respawn(World.END, spawnPos, 0f, true), false);
        
        // Ensure Ender Dragon is removed (force kill)
        // Use 'execute in' to ensure the command runs in the End dimension context
        endWorld.getServer().getCommandManager().executeWithPrefix(
            endWorld.getServer().getCommandSource().withSilent(),
            "execute in minecraft:the_end run kill @e[type=minecraft:ender_dragon]"
        );
        
        // Generate End Ship
        generateEndShip(endWorld, spawnPos);
        
        // Schedule delayed kill - use multiple ticks delay to ensure dimension change completes
        scheduleDelayedKill(endWorld, player, 20);
    }

    private static class PortalInfo {
        public final net.minecraft.util.math.Box bounds;
        public final net.minecraft.util.math.Direction.Axis axis;
        
        public PortalInfo(net.minecraft.util.math.Box bounds, net.minecraft.util.math.Direction.Axis axis) {
            this.bounds = bounds;
            this.axis = axis;
        }
    }

    private static PortalInfo findPortalInfo(ServerWorld world, BlockPos center, int radius) {
        // 1. Find a single NETHER_PORTAL block nearby
        BlockPos start = null;
        for (BlockPos p : BlockPos.iterate(center.add(-radius, -radius, -radius), center.add(radius, radius, radius))) {
            if (world.getBlockState(p).getBlock() == Blocks.NETHER_PORTAL) {
                start = p.toImmutable();
                break;
            }
        }
        
        if (start == null) return null;
        
        // 2. Flood fill to find extent
        int minX = start.getX(), minY = start.getY(), minZ = start.getZ();
        int maxX = start.getX(), maxY = start.getY(), maxZ = start.getZ();
        
        java.util.Set<BlockPos> visited = new java.util.HashSet<>();
        java.util.Queue<BlockPos> queue = new java.util.LinkedList<>();
        queue.add(start);
        visited.add(start);
        
        while (!queue.isEmpty()) {
            BlockPos current = queue.poll();
            minX = Math.min(minX, current.getX());
            minY = Math.min(minY, current.getY());
            minZ = Math.min(minZ, current.getZ());
            maxX = Math.max(maxX, current.getX());
            maxY = Math.max(maxY, current.getY());
            maxZ = Math.max(maxZ, current.getZ());
            
            for (net.minecraft.util.math.Direction dir : net.minecraft.util.math.Direction.values()) {
                BlockPos neighbor = current.offset(dir);
                if (!visited.contains(neighbor) && world.getBlockState(neighbor).getBlock() == Blocks.NETHER_PORTAL) {
                    visited.add(neighbor);
                    queue.add(neighbor);
                }
            }
        }
        
        // 3. Determine Axis
        net.minecraft.util.math.Direction.Axis axis = net.minecraft.util.math.Direction.Axis.X;
        if ((maxZ - minZ) > (maxX - minX)) {
            axis = net.minecraft.util.math.Direction.Axis.Z;
        }
        
        return new PortalInfo(new net.minecraft.util.math.Box(minX, minY, minZ, maxX + 1, maxY + 1, maxZ + 1), axis);
    }

    private static BlockPos findLowestObsidian(ServerWorld world, BlockPos center, int radius) {
        BlockPos lowest = null;
        for (int x = -radius; x <= radius; x++) {
            for (int y = -radius; y <= radius; y++) {
                for (int z = -radius; z <= radius; z++) {
                    BlockPos p = center.add(x, y, z);
                    if (world.getBlockState(p).getBlock() == Blocks.OBSIDIAN) {
                        if (lowest == null || p.getY() < lowest.getY()) {
                            lowest = p;
                        }
                    }
                }
            }
        }
        if (lowest == null) {
            NowhereMod.LOGGER.warn("[Nowhere] No obsidian found within radius {} of {}", radius, center);
        }
        return lowest;
    }

    private static java.util.List<BlockPos> calculateShriekerPositions(PortalInfo info) {
        java.util.List<BlockPos> positions = new java.util.ArrayList<>();
        int minX = (int)info.bounds.minX;
        int maxX = (int)info.bounds.maxX - 1; // Inclusive
        int minZ = (int)info.bounds.minZ;
        int maxZ = (int)info.bounds.maxZ - 1; // Inclusive
        int y = (int)info.bounds.minY; // Bottom of portal blocks (so they sit on frame)
        
        // We want shriekers adjacent to the portal opening.
        // Opening is from min to max.
        
        if (info.axis == net.minecraft.util.math.Direction.Axis.X) {
            // X Axis: Portal runs along X. Sides are North (-Z) and South (+Z).
            // Place along the length (minX to maxX)
            // If length >= 2, we place at minX and maxX
            
            // North side (minZ - 1)
            positions.add(new BlockPos(minX, y, minZ - 1));
            positions.add(new BlockPos(maxX, y, minZ - 1));
            
            // South side (maxZ + 1)
            positions.add(new BlockPos(minX, y, maxZ + 1));
            positions.add(new BlockPos(maxX, y, maxZ + 1));
            
        } else {
            // Z Axis: Portal runs along Z. Sides are West (-X) and East (+X).
            
            // West side (minX - 1)
            positions.add(new BlockPos(minX - 1, y, minZ));
            positions.add(new BlockPos(minX - 1, y, maxZ));
            
            // East side (maxX + 1)
            positions.add(new BlockPos(maxX + 1, y, minZ));
            positions.add(new BlockPos(maxX + 1, y, maxZ));
        }
        
        return positions;
    }

    private static void breakPortal(ServerWorld world, net.minecraft.util.math.Box portalBounds) {
        // Expand bounds to cover frame and surrounding area for cleanup
        BlockPos center = new BlockPos(
            (int)portalBounds.getCenter().x, 
            (int)portalBounds.getCenter().y, 
            (int)portalBounds.getCenter().z
        );
        
        int startX = center.getX();
        int startZ = center.getZ();
        int minY = world.getBottomY();
        int maxY = world.getTopYInclusive();
        
        // 1. Break Portal Frame (Obsidian) and Portal Blocks
        // Scan a slightly larger box than the portal bounds to catch the frame
        int expand = 2; 
        BlockPos min = new BlockPos((int)portalBounds.minX - expand, (int)portalBounds.minY - expand, (int)portalBounds.minZ - expand);
        BlockPos max = new BlockPos((int)portalBounds.maxX + expand, (int)portalBounds.maxY + expand, (int)portalBounds.maxZ + expand);
        
        for (BlockPos p : BlockPos.iterate(min, max)) {
            net.minecraft.block.Block block = world.getBlockState(p).getBlock();
            if (block == Blocks.NETHER_PORTAL) {
                world.setBlockState(p, Blocks.AIR.getDefaultState(), 3);
            }
        }
        
        // Removed global 'kill @a' command to prevent desync/ghost blocks
        NowhereMod.LOGGER.info("[Nowhere] Destroyed portal blocks");
        
        // 2. Clear Nether Environment
        // Reduce radius to avoid lag spikes (200 blocks * world height is too much!)
        // Use a smaller radius (e.g., 16-32) and only nearby Y levels.
        int r = 16;
        int startY = Math.max(world.getBottomY(), center.getY() - 32);
        int endY = Math.min(world.getTopYInclusive(), center.getY() + 32);
        
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                for (int y = startY; y <= endY; y++) {
                    BlockPos p = new BlockPos(startX + x, y, startZ + z);
                    net.minecraft.block.Block block = world.getBlockState(p).getBlock();
                    
                    if (block == Blocks.NETHERRACK || 
                        block == Blocks.LAVA || 
                        block == Blocks.NETHER_BRICK_FENCE ||
                        block == Blocks.NETHER_BRICKS ||
                        block == Blocks.SOUL_SAND ||
                        block == Blocks.SOUL_SOIL ||
                        block == Blocks.MAGMA_BLOCK ||
                        block == Blocks.CRIMSON_NYLIUM ||
                        block == Blocks.WARPED_NYLIUM ||
                        block == Blocks.BLACKSTONE ||
                        block == Blocks.BASALT ||
                        block == Blocks.FIRE ||
                        block == Blocks.SOUL_FIRE) {
                        world.setBlockState(p, Blocks.AIR.getDefaultState(), 3);
                    }
                }
            }
        }
        
        // Clear nether mobs
        net.minecraft.util.math.Box clearBox = new net.minecraft.util.math.Box(
            center.getX() - r, minY, center.getZ() - r,
            center.getX() + r, maxY, center.getZ() + r
        );
        world.getEntitiesByClass(net.minecraft.entity.Entity.class, clearBox, entity -> {
            if (entity instanceof ServerPlayerEntity) return false;
            return entity.getType() == EntityType.HOGLIN ||
                   entity.getType() == EntityType.PIGLIN ||
                   entity.getType() == EntityType.PIGLIN_BRUTE ||
                   entity.getType() == EntityType.ZOMBIFIED_PIGLIN ||
                   entity.getType() == EntityType.STRIDER ||
                   entity.getType() == EntityType.MAGMA_CUBE ||
                   entity.getType() == EntityType.GHAST ||
                   entity.getType() == EntityType.BLAZE ||
                   entity.getType() == EntityType.WITHER_SKELETON;
        }).forEach(entity -> entity.discard());
        
        NowhereMod.LOGGER.info("[Nowhere] Cleared nether blocks and mobs in {} block radius around {}", r, center);
    }

    private static void generateEndShip(ServerWorld world, BlockPos referencePos) {
        // Reference pos is 400000 64 0 (player spawn point).
        // Specification requirements:
        // - Ship bow faces +X direction
        // - Ship closest point is 16 blocks from spawn in XZ plane
        // - User reference: "潜影贝坐标 400015 40 0"
        // 
        // Vanilla End Ship structure: bow is typically facing -Z direction by default
        // To make bow face +X, we need CLOCKWISE_90 rotation
        // Ship size is roughly 28x11x22 (length x height x width)
        
        StructureTemplateManager manager = world.getStructureTemplateManager();
        
        // Try custom structure first, then fallback to vanilla
        Identifier customShipId = Identifier.of("nowhere", "end_boat");
        Identifier vanillaShipId = Identifier.of("minecraft", "end_city/ship");
        
        Optional<StructureTemplate> template = manager.getTemplate(customShipId);
        if (template.isEmpty()) {
            NowhereMod.LOGGER.info("Custom end_boat not found, using vanilla ship");
            template = manager.getTemplate(vanillaShipId);
        }
        
        if (template.isPresent()) {
            StructurePlacementData placementData = new StructurePlacementData()
                .setRotation(net.minecraft.util.BlockRotation.CLOCKWISE_90) // Rotate so bow faces +X
                .setMirror(net.minecraft.util.BlockMirror.NONE);
            
            // Place ship so closest point is 16 blocks from spawn (400000, 64, 0)
            // Ship placed at +X direction from spawn, Y=40 for shulker at correct height
            // With rotation, the ship's stern (back) will be at the placement origin
            // Ship extends in +X direction from placement point
            // Spawn is at 400000, ship closest should be at 400016, so place at around 400016
            // Adjusting Z to center the ship around Z=0
            BlockPos placePos = new BlockPos(400016, 40, -11);
            
            template.get().place(world, placePos, placePos, placementData, world.getRandom(), 3);
            NowhereMod.LOGGER.info("End ship placed at " + placePos);
        } else {
            NowhereMod.LOGGER.error("Could not find any End Ship structure template!");
        }
    }
}
