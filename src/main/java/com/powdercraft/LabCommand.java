package com.powdercraft;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.powdercraft.block.DustWorld;
import com.powdercraft.block.Voxels;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.RegisterCommandsEvent;

/**
 * Tick-timing lab fixtures: stamps a reproducible standard scene next to the player so a
 * perf question can be tested the same way twice (the Carpet/TIS idea, productised small).
 * Usage: /powdercraft lab &lt;water|lava|mixed|gas|acid|grav&gt;
 */
public final class LabCommand {
    private LabCommand() {}

    public static void register(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> disp = event.getDispatcher();
        disp.register(Commands.literal("powdercraft")
                .requires(s -> s.hasPermission(2))
                .then(Commands.literal("lab")
                        .then(Commands.argument("scene", StringArgumentType.word())
                                .executes(ctx -> stamp(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "scene"))))));
    }

    private static int stamp(CommandSourceStack src, String scene) {
        ServerPlayer player;
        try {
            player = src.getPlayerOrException();
        } catch (Exception e) {
            src.sendFailure(Component.literal("Lab scenes need a player to anchor them."));
            return 0;
        }
        ServerLevel level = player.serverLevel();
        int ox = player.getBlockX() * 16 + 8;
        int oy = (player.getBlockY() + 1) * 16;
        int oz = player.getBlockZ() * 16 + 8;
        int placed = 0;
        switch (scene) {
            case "water" -> {
                for (int y = 0; y < 4; y++)
                    for (int x = -3; x <= 3; x++)
                        for (int z = -3; z <= 3; z++)
                            if (DustWorld.setVoxel(level, ox + x, oy + y, oz + z, Voxels.WATER_ELEMENT)) placed++;
            }
            case "lava" -> {
                for (int y = 0; y < 3; y++)
                    for (int x = -3; x <= 3; x++)
                        for (int z = -3; z <= 3; z++)
                            if (DustWorld.setVoxel(level, ox + x, oy + y, oz + z, Voxels.LAVA_ELEMENT)) placed++;
            }
            case "mixed" -> {
                for (int x = -3; x <= 3; x++)
                    for (int z = -3; z <= 3; z++) {
                        if (DustWorld.setVoxel(level, ox + x, oy, oz + z, Voxels.LAVA_ELEMENT)) placed++;
                        if (DustWorld.setVoxel(level, ox + x, oy + 1, oz + z, Voxels.WATER_ELEMENT)) placed++;
                        if (DustWorld.setVoxel(level, ox + x, oy + 2, oz + z, Voxels.SALT)) placed++;
                    }
            }
            case "gas" -> {
                for (int y = 0; y < 8; y++)
                    for (int x = -2; x <= 2; x++)
                        for (int z = -2; z <= 2; z++)
                            if (DustWorld.setVoxel(level, ox + x, oy + y, oz + z, Voxels.SMOKE)) placed++;
            }
            case "acid" -> {
                for (int y = 0; y < 3; y++)
                    for (int x = -2; x <= 2; x++)
                        for (int z = -2; z <= 2; z++) {
                            if (DustWorld.setVoxel(level, ox + x, oy + y, oz + z, Voxels.ACID)) placed++;
                            if (y == 0 && DustWorld.setVoxel(level, ox + x, oy - 1, oz + z, Voxels.IRON)) placed++;
                        }
            }
            case "grav" -> {
                if (DustWorld.setVoxel(level, ox, oy + 2, oz, Voxels.GRAVITY)) placed++;
                for (int x = -3; x <= 3; x++)
                    for (int z = -3; z <= 3; z++)
                        if (DustWorld.setVoxel(level, ox + x, oy + 6, oz + z, Voxels.SAND_ELEMENT)) placed++;
            }
            default -> {
                src.sendFailure(Component.literal("Unknown scene. Use: water, lava, mixed, gas, acid, grav"));
                return 0;
            }
        }
        int n = placed;
        src.sendSuccess(() -> Component.literal("Lab scene '" + scene + "' stamped: " + n + " voxels"), false);
        return placed;
    }
}
