package com.nowhere;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

public class ModCommands {
    public static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(CommandManager.literal("nowhere")
            .then(CommandManager.literal("reset")
                .executes(ModCommands::resetTags)));
    }

    private static int resetTags(CommandContext<ServerCommandSource> context) {
        ServerCommandSource source = context.getSource();
        if (source.getEntity() instanceof ServerPlayerEntity player) {
            player.removeCommandTag("nowhere.entered_overworld");
            player.removeCommandTag("nowhere.entered_end");
            player.removeCommandTag("nowhere.started");
            source.sendFeedback(() -> Text.literal("Nowhere tags reset. You can now re-trigger the events."), false);
            return 1;
        } else {
            source.sendError(Text.literal("This command must be executed by a player."));
            return 0;
        }
    }
}
