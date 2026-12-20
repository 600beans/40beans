package com.powdercraft;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * The graviton's personal lift: a player caught in the pull is thrown upward and can briefly fly
 * (creative style). Flight is only revoked at the end if the graviton was the thing that granted it,
 * so real creative/spectator players keep their abilities. Milk clears it.
 */
public final class GravitonFlight {
    private static final int DURATION_TICKS = 20 * 60 * 3; // max 3 minutes
    private static final double LAUNCH_SPEED = 0.32D; // gravity lift should feel floaty, not launch you far

    private record Grant(long until, boolean ours) {}

    /** UUID -> active grant. Kept server-side only. */
    private static final Map<UUID, Grant> ACTIVE = new HashMap<>();

    private GravitonFlight() {}

    /** Throws the player upward and starts (or refreshes) their two-minute flight window. */
    public static void launch(ServerPlayer player) {
        if (player.isSpectator()) return;
        Vec3 v = player.getDeltaMovement();
        player.setDeltaMovement(v.x, Math.max(v.y, LAUNCH_SPEED), v.z);
        player.hurtMarked = true;
        grant(player);
    }

    private static void grant(ServerPlayer player) {
        long now = player.serverLevel().getGameTime();
        Grant existing = ACTIVE.get(player.getUUID());
        boolean ours = existing != null ? existing.ours() : !player.getAbilities().mayfly;
        ACTIVE.put(player.getUUID(), new Grant(now + DURATION_TICKS, ours));
        apply(player);
        if (existing == null) {
            player.displayClientMessage(Component.literal(
                    "Graviton lift: creative flight for 3:00 (milk cures)"), true);
        }
    }

    private static void apply(ServerPlayer player) {
        Abilities abilities = player.getAbilities();
        if (!abilities.mayfly || !abilities.flying) {
            abilities.mayfly = true;
            abilities.flying = true;
            player.onUpdateAbilities();
        }
    }

    /** Called every server tick; expires old grants and keeps flight alive while active. */
    public static void tick(MinecraftServer server) {
        if (ACTIVE.isEmpty()) return;
        long now = server.overworld().getGameTime();
        Iterator<Map.Entry<UUID, Grant>> it = ACTIVE.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Grant> entry = it.next();
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null) continue;
            Grant grant = entry.getValue();
            if (now < grant.until()) {
                if (grant.ours()) apply(player);
                continue;
            }
            it.remove();
            if (grant.ours() && !player.isCreative() && !player.isSpectator()) {
                Abilities abilities = player.getAbilities();
                abilities.mayfly = false;
                abilities.flying = false;
                player.onUpdateAbilities();
                player.displayClientMessage(Component.literal("Graviton lift expired"), true);
            }
        }
    }

    /** Milk cure: revoke graviton-granted flight immediately. */
    public static boolean cure(ServerPlayer player) {
        Grant grant = ACTIVE.remove(player.getUUID());
        if (grant == null) return false;
        if (grant.ours() && !player.isCreative() && !player.isSpectator()) {
            Abilities abilities = player.getAbilities();
            abilities.mayfly = false;
            abilities.flying = false;
            player.onUpdateAbilities();
        }
        return true;
    }

    public static void clear() {
        ACTIVE.clear();
    }
}
