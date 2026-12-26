package com.kinetic.command.sub;

import com.kinetic.playdead.PlayDeadService;
import com.kinetic.util.CommandUtil;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;

/** 装死权限管理：默认 false，必须显式授权。 */
public final class PlayDeadCommand {
    private static final String TARGETS = "targets";

    private PlayDeadCommand() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> get() {
        return Commands.literal("playdead")
                .requires(source -> CommandUtil.hasPermission(source, 2))
                .then(Commands.literal("allow")
                        .then(Commands.argument(TARGETS, EntityArgument.players())
                                .executes(context -> set(context, true))))
                .then(Commands.literal("deny")
                        .then(Commands.argument(TARGETS, EntityArgument.players())
                                .executes(context -> set(context, false))))
                .then(Commands.literal("status")
                        .then(Commands.argument(TARGETS, EntityArgument.players())
                                .executes(PlayDeadCommand::status)));
    }

    private static int set(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context,
                           boolean allowed) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        int changed = 0;
        for (var player : EntityArgument.getPlayers(context, TARGETS)) {
            if (PlayDeadService.setAllowed(player, allowed)) {
                changed++;
            }
        }
        String key = allowed ? "commands.kinetic.playdead.allowed" : "commands.kinetic.playdead.denied";
        final int changedCount = changed;
        context.getSource().sendSuccess(() -> Component.translatable(key, changedCount), true);
        return changed > 0 ? Command.SINGLE_SUCCESS : 0;
    }

    private static int status(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        for (var player : EntityArgument.getPlayers(context, TARGETS)) {
            boolean allowed = PlayDeadService.isAllowed(player);
            var phase = PlayDeadService.phase(player);
            context.getSource().sendSuccess(() -> Component.translatable(
                    "commands.kinetic.playdead.status",
                    player.getDisplayName(), allowed, phase.name().toLowerCase()), false);
        }
        return Command.SINGLE_SUCCESS;
    }
}
