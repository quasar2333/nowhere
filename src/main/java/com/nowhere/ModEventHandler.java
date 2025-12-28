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
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayerEntity player = handler.player;

            if (!player.getCommandTags().contains("nowhere.started")) {
                ServerWorld nether = server.getWorld(World.NETHER);
                if (nether != null) {
                    double x = 0.5;
                    double z = 0.5;
                    double y = 128.0;
                    
                    player.teleport(nether, x, y, z, java.util.Set.of(), 0, 0, true);
                    player.setSpawnPoint(new ServerPlayerEntity.Respawn(World.NETHER, new BlockPos((int)x, (int)y, (int)z), 0f, true), false);
                    player.addCommandTag("nowhere.started");
                    
                    scheduleTask(nether, 100, () -> {
                        if (!player.isRemoved()) {
                            player.networkHandler.disconnect(net.minecraft.text.Text.of("Nowhere Initialized\nPlease Re-login to sync world state"));
                        }
                    });
                }
            }
        });

        ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register((player, origin, destination) -> {
            String fromDim = origin.getRegistryKey().getValue().toString();
            String toDim = destination.getRegistryKey().getValue().toString();

            NowhereMod.LOGGER.info("[Nowhere] Dimension change: {} -> {}", fromDim, toDim);
            if (fromDim.equals("minecraft:the_nether") && toDim.equals("minecraft:overworld")) {
                NowhereMod.LOGGER.info("[Nowhere] Triggering Nether->Overworld handler. Meow.");
                handleNetherToOverworld(player, destination);
            }
            
            if (fromDim.equals("minecraft:overworld") && toDim.equals("minecraft:the_end")) {
                NowhereMod.LOGGER.info("[Nowhere] Triggering Overworld->End handler. Meow.");
                handleOverworldToEnd(player, destination);
            }
        });
    }

    private static void handleNetherToOverworld(ServerPlayerEntity player, ServerWorld overworld) {
        if (player.getCommandTags().contains("nowhere.entered_overworld")) {
            return;
        }
        player.addCommandTag("nowhere.entered_overworld");

        final BlockPos playerPos = player.getBlockPos();
        NowhereMod.LOGGER.info("[Nowhere] Player at {}. Waiting 4 seconds because sync is hard. Meow.", playerPos);

        scheduleTask(overworld, 80, () -> {
            PortalInfo portalInfo = findPortalInfo(overworld, playerPos, 16);
            
            if (portalInfo != null) {
                java.util.List<BlockPos> shriekerPositions = calculateShriekerPositions(portalInfo);
                
                breakPortal(overworld, portalInfo.bounds);
                
                for (BlockPos sPos : shriekerPositions) {
                    overworld.setBlockState(sPos.down(), Blocks.SCULK.getDefaultState(), 3);
                    overworld.setBlockState(sPos, Blocks.SCULK_SHRIEKER.getDefaultState()
                        .with(SculkShriekerBlock.CAN_SUMMON, true), 3);
                    
                    overworld.setBlockState(sPos.up(), Blocks.AIR.getDefaultState(), 3);
                    overworld.setBlockState(sPos.up(2), Blocks.AIR.getDefaultState(), 3);
                }
                
                if (!shriekerPositions.isEmpty()) {
                    player.setSpawnPoint(new ServerPlayerEntity.Respawn(World.OVERWORLD, shriekerPositions.get(0).up(), 0f, true), false);
                }
                
                scheduleDelayedKill(overworld, player, 1);
            } else {
                NowhereMod.LOGGER.warn("[Nowhere] Can't find the damn portal. Meow.");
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
        world.getServer().execute(() -> {
            scheduleTask(world, ticks - 1, task);
        });
    }
    
    private static void scheduleDelayedKill(ServerWorld world, ServerPlayerEntity player, int ticksDelay) {
        if (ticksDelay <= 0) {
            if (player.isAlive() && !player.isRemoved()) {
                NowhereMod.LOGGER.info("[Nowhere] Killing player: {}", player.getName().getString());
                
                player.setHealth(0.0f);
                
                player.damage(world, world.getDamageSources().outOfWorld(), Float.MAX_VALUE);
                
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
            return;
        }
        player.addCommandTag("nowhere.entered_end");
        
        net.minecraft.util.math.Box mainIslandBox = new net.minecraft.util.math.Box(-300, -100, -300, 300, 300, 300);
        
        endWorld.getEntitiesByClass(net.minecraft.entity.Entity.class, mainIslandBox, 
            entity -> !(entity instanceof ServerPlayerEntity))
            .forEach(entity -> entity.discard());
        
        BlockPos spawnPos = new BlockPos(400010, 56, -20);
        player.setSpawnPoint(new ServerPlayerEntity.Respawn(World.END, spawnPos, 0f, true), false);
        
        ensureDragonRemoved(endWorld, 10);
        
        generateEndShip(endWorld, spawnPos);
        
        scheduleDelayedKill(endWorld, player, 20);
    }
    
    private static void ensureDragonRemoved(ServerWorld world, int times) {
        if (times <= 0) return;
        
        world.getEntitiesByType(EntityType.ENDER_DRAGON, entity -> true)
             .forEach(entity -> {
                 NowhereMod.LOGGER.info("[Nowhere] Deleting dragon {}. Bye. Meow.", entity.getUuid());
                 entity.discard(); 
             });
             
        world.getServer().getCommandManager().executeWithPrefix(
            world.getServer().getCommandSource().withSilent(),
            "execute in minecraft:the_end run kill @e[type=minecraft:ender_dragon]"
        );
        
        scheduleTask(world, 20, () -> ensureDragonRemoved(world, times - 1));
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
        BlockPos start = null;
        for (BlockPos p : BlockPos.iterate(center.add(-radius, -radius, -radius), center.add(radius, radius, radius))) {
            if (world.getBlockState(p).getBlock() == Blocks.NETHER_PORTAL) {
                start = p.toImmutable();
                break;
            }
        }
        
        if (start == null) return null;
        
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
            NowhereMod.LOGGER.warn("[Nowhere] No obsidian? Are you blind? Meow. {} {}", radius, center);
        }
        return lowest;
    }

    private static java.util.List<BlockPos> calculateShriekerPositions(PortalInfo info) {
        java.util.List<BlockPos> positions = new java.util.ArrayList<>();
        int minX = (int)info.bounds.minX;
        int maxX = (int)info.bounds.maxX - 1;
        int minZ = (int)info.bounds.minZ;
        int maxZ = (int)info.bounds.maxZ - 1;
        int y = (int)info.bounds.minY;
        
        if (info.axis == net.minecraft.util.math.Direction.Axis.X) {
            positions.add(new BlockPos(minX, y, minZ - 1));
            positions.add(new BlockPos(maxX, y, minZ - 1));
            
            positions.add(new BlockPos(minX, y, maxZ + 1));
            positions.add(new BlockPos(maxX, y, maxZ + 1));
            
        } else {
            positions.add(new BlockPos(minX - 1, y, minZ));
            positions.add(new BlockPos(minX - 1, y, maxZ));
            
            positions.add(new BlockPos(maxX + 1, y, minZ));
            positions.add(new BlockPos(maxX + 1, y, maxZ));
        }
        
        return positions;
    }

    private static void breakPortal(ServerWorld world, net.minecraft.util.math.Box portalBounds) {
        BlockPos center = new BlockPos(
            (int)portalBounds.getCenter().x, 
            (int)portalBounds.getCenter().y, 
            (int)portalBounds.getCenter().z
        );
        
        int startX = center.getX();
        int startZ = center.getZ();
        int minY = world.getBottomY();
        int maxY = world.getTopYInclusive();
        
        int expand = 2; 
        BlockPos min = new BlockPos((int)portalBounds.minX - expand, (int)portalBounds.minY - expand, (int)portalBounds.minZ - expand);
        BlockPos max = new BlockPos((int)portalBounds.maxX + expand, (int)portalBounds.maxY + expand, (int)portalBounds.maxZ + expand);
        
        for (BlockPos p : BlockPos.iterate(min, max)) {
            net.minecraft.block.Block block = world.getBlockState(p).getBlock();
            if (block == Blocks.NETHER_PORTAL) {
                world.setBlockState(p, Blocks.AIR.getDefaultState(), 3);
            }
        }
        
        NowhereMod.LOGGER.info("[Nowhere] Destroyed portal blocks. Meow.");
        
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
        
        NowhereMod.LOGGER.info("[Nowhere] Nuked nether blocks/mobs. Hope it didn't lag. Meow.");
    }

    private static void generateEndShip(ServerWorld world, BlockPos referencePos) {
        StructureTemplateManager manager = world.getStructureTemplateManager();
        
        Identifier customShipId = Identifier.of("nowhere", "end_boat");
        Identifier vanillaShipId = Identifier.of("minecraft", "end_city/ship");
        
        Optional<StructureTemplate> template = manager.getTemplate(customShipId);
        if (template.isEmpty()) {
            NowhereMod.LOGGER.info("Custom boat missing. Stealing vanilla one. Meow.");
            template = manager.getTemplate(vanillaShipId);
        }
        
        if (template.isPresent()) {
            StructurePlacementData placementData = new StructurePlacementData()
                .setRotation(net.minecraft.util.BlockRotation.CLOCKWISE_90)
                .setMirror(net.minecraft.util.BlockMirror.NONE);
            
            BlockPos placePos = new BlockPos(400016, 40, -11);
            
            template.get().place(world, placePos, placePos, placementData, world.getRandom(), 3);
            NowhereMod.LOGGER.info("Boat parked at " + placePos);
        } else {
            NowhereMod.LOGGER.error("No boat found. Walk. Meow.");
        }
    }
}
