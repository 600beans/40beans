package com.powdercraft.client;

import com.powdercraft.PowderCraft;
import com.powdercraft.PowderConfig;
import com.powdercraft.event.ShrinkEffects;
import com.powdercraft.item.PowderWandItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderHandEvent;
import net.minecraftforge.client.event.RenderPlayerEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = PowderCraft.MODID, value = Dist.CLIENT)
public final class ClientEvents {
    private ClientEvents() {}

    private static boolean holdsWand(Player p) {
        return p.getMainHandItem().getItem() instanceof PowderWandItem
                || p.getOffhandItem().getItem() instanceof PowderWandItem;
    }

    /** Holding a raw element item (no atomizer): the bracket keys scale its direct placement. */
    private static boolean holdsElement(Player p) {
        return p.getMainHandItem().getItem() instanceof com.powdercraft.item.VoxelPlaceBlockItem
                || p.getOffhandItem().getItem() instanceof com.powdercraft.item.VoxelPlaceBlockItem;
    }

    /** Mark the currently held stack as already mirrored so the next tick cannot undo a scroll. */
    static void noteRangeChange() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            if (mc.player.getMainHandItem().getItem() instanceof PowderWandItem) {
                lastRangeStack = mc.player.getMainHandItem();
            } else if (mc.player.getOffhandItem().getItem() instanceof PowderWandItem) {
                lastRangeStack = mc.player.getOffhandItem();
            }
        }
        ClientSimState.rangeInitialized = true;
    }

    private static int tempTimer;
    /** The exact client stack whose NBT we last copied into the HUD mirror. */
    private static net.minecraft.world.item.ItemStack lastRangeStack;

    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            VoxelRenderer.beginFrame();
            MirrorPass.beginFrame();
        }
    }

    /** Mirror-gel reflections: re-render nearby entities/dust mirrored across the gel plane. */
    @SubscribeEvent
    public static void onRenderLevelStage(net.minecraftforge.client.event.RenderLevelStageEvent event) {
        // Batched instanced billboards are opaque and depth-tested, so they can be deferred to
        // after the block-entity pass without changing the visible result (they are drawn before
        // translucent geometry either way).
        if (event.getStage() == net.minecraftforge.client.event.RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) {
            InstancedBillboards.flush();
        }
        // Late enough that translucent blocks (glass, water) cannot draw over the mirror.
        if (event.getStage() == net.minecraftforge.client.event.RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            MirrorPass.render(event);
            // Fields re-rendered by the mirror pass were enqueued after the first flush.
            InstancedBillboards.flush();
        }
    }

    private static net.minecraft.world.item.ItemStack getHoveredPowdercraftStack(Minecraft mc) {
        if (mc.screen instanceof AbstractContainerScreen<?> screen) {
            Slot slot = screen.getSlotUnderMouse();
            if (slot != null && slot.hasItem()) {
                net.minecraft.world.item.ItemStack st = slot.getItem();
                if (isPowdercraftItem(st)) return st;
            }
        }
        // JEI ingredient hover (soft compat, no JEI dependency)
        net.minecraft.world.item.ItemStack jei = com.powdercraft.compat.JeiCompat.getHoveredStack();
        if (isPowdercraftItem(jei)) return jei;
        // Deliberately NO held-item fallback: inspecting whatever is in your hand made
        // P fire constantly (and glitch the Atomizer). Inspect only what is hovered.
        return null;
    }

    private static boolean isPowdercraftItem(net.minecraft.world.item.ItemStack st) {
        if (st == null || st.isEmpty()) return false;
        var key = net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(st.getItem());
        return key != null && com.powdercraft.PowderCraft.MODID.equals(key.getNamespace());
    }

    @SubscribeEvent
    public static void onScreenKey(net.minecraftforge.client.event.ScreenEvent.KeyPressed.Pre event) {
        if (!Keys.INFO.matches(event.getKeyCode(), event.getScanCode())) return;
        Minecraft mc = Minecraft.getInstance();
        // Already inspecting: swallow the press so the panel stays up while P is held.
        if (mc.screen instanceof ElementInfoScreen) {
            event.setCanceled(true);
            return;
        }
        net.minecraft.world.item.ItemStack hovered = getHoveredPowdercraftStack(mc);
        if (hovered != null && !hovered.isEmpty()) {
            ElementInfoScreen.openFor(hovered);
            event.setCanceled(true);
        }
    }

    // Hold-to-inspect: releasing P closes the panel and returns to the screen underneath.
    @SubscribeEvent
    public static void onScreenKeyPost(net.minecraftforge.client.event.ScreenEvent.KeyReleased.Post event) {
        if (!Keys.INFO.matches(event.getKeyCode(), event.getScanCode())) return;
        ElementInfoScreen.closeToPrevious();
    }

    // TEMPORARY render diagnostic (see RenderDebug): automatic reports, no overlay controls.
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        if (++tempTimer >= 10) {
            tempTimer = 0;
            AmbientTempOverlay.refresh(mc);
        }
        while (Keys.BIGGER.consumeClick()) {
            if (mc.player != null && mc.screen == null && (holdsWand(mc.player) || holdsElement(mc.player))) BrushPacket.send(1);
        }
        while (Keys.SMALLER.consumeClick()) {
            if (mc.player != null && mc.screen == null && (holdsWand(mc.player) || holdsElement(mc.player))) BrushPacket.send(-1);
        }
        while (Keys.CLEAR.consumeClick()) {
            if (mc.player != null && mc.screen == null && holdsWand(mc.player)) ClearParticlesPacket.send();
        }
        // Debug step works even while the Atomizer GUI is open, so a frozen frame can be inspected.
        while (Keys.STEP.consumeClick()) {
            if (mc.player != null && (mc.screen == null || mc.screen instanceof WandScreen)) StepPacket.send(1);
        }
        // Pause is unbound by default; players assign the key in the controls menu.
        while (Keys.PAUSE.consumeClick()) {
            if (mc.player != null && mc.screen == null) PausePacket.send(!ClientSimState.paused);
        }
        while (Keys.DIAG_TOGGLE.consumeClick()) RenderDebug.toggle();
        // Hold P to inspect (release restores the previous screen) - hover-only, so
        // holding an item no longer triggers it.
        if (Keys.INFO.isDown()) {
            if (mc.player != null && mc.screen == null) {
                net.minecraft.world.item.ItemStack hovered = getHoveredPowdercraftStack(mc);
                if (hovered != null && !hovered.isEmpty()) ElementInfoScreen.openFor(hovered);
            }
        } else if (mc.screen instanceof ElementInfoScreen) {
            ElementInfoScreen.closeToPrevious();
        }
        // Middle mouse locks/unlocks the paint-range mode (the scroll wheel belongs to the hotbar).
        while (Keys.RANGE_LOCK.consumeClick()) {
            if (mc.player != null && mc.screen == null && holdsWand(mc.player)) {
                ClientSimState.distanceLocked = !ClientSimState.distanceLocked;
                if (mc.player != null) {
                    mc.player.displayClientMessage(PowdercraftFonts.text(
                            ClientSimState.distanceLocked
                                    ? "Paint range locked - scroll to set distance (middle mouse to unlock)"
                                    : "Paint range unlocked - scroll wheel is back on the hotbar"), true);
                }
            }
        }
        // Copy the saved range only when the held stack actually changes (slot switch, relog, or a
        // server inventory sync). Re-reading it every tick used to undo a scroll before the server's
        // NBT update came back, so the range could never climb past one step.
        net.minecraft.world.item.ItemStack held = null;
        if (mc.player != null) {
            if (mc.player.getMainHandItem().getItem() instanceof PowderWandItem) {
                held = mc.player.getMainHandItem();
            } else if (mc.player.getOffhandItem().getItem() instanceof PowderWandItem) {
                held = mc.player.getOffhandItem();
            }
        }
        if (held == null) {
            lastRangeStack = null;
            ClientSimState.rangeInitialized = false;
        } else if (!ClientSimState.rangeInitialized || held != lastRangeStack) {
            lastRangeStack = held;
            ClientSimState.distance = PowderWandItem.distance(held);
            ClientSimState.rangeInitialized = true;
        }
    }

    /** A shrunken local player is a camera: no first-person hands and no third-person body. */
    private static boolean cameraHidden() {
        Minecraft mc = Minecraft.getInstance();
        return PowderConfig.SHRINK_CAMERA_MODE.get()
                && mc.player != null
                && ShrinkEffects.isSmall(mc.player);
    }

    @SubscribeEvent
    public static void hideShrunkenPlayer(RenderPlayerEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        if (cameraHidden() && event.getEntity() == mc.player) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void hideShrunkenHands(RenderHandEvent event) {
        if (cameraHidden()) event.setCanceled(true);
    }

    /** HUD debug overlay: FPS, live fields, subsystem microseconds, heap. Toggle in Atomizer settings. */
    @SubscribeEvent
    public static void onDebugOverlay(net.minecraftforge.client.event.RenderGuiOverlayEvent.Post event) {
        if (!ClientSimState.debugOverlay) return;
        if (event.getOverlay().id() != net.minecraftforge.client.gui.overlay.VanillaGuiOverlay.HOTBAR.id()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null || mc.player == null) return;
        net.minecraft.client.gui.GuiGraphics g = event.getGuiGraphics();
        int x = 4, y = 4, line = 11, green = 0x7CFF9A;
        g.drawString(mc.font, "Powdercraft debug", x, y, 0xFFFFFF); y += line;
        g.drawString(mc.font, "FPS " + mc.getFps() + String.format(java.util.Locale.ROOT, "  frame %.1f ms  renderer: %s",
                mc.getFps() > 0 ? 1000.0F / mc.getFps() : 0.0F,
                com.powdercraft.client.VoxelRenderer.activeRendererName()), x, y, green); y += line;
        // ---- Client render block (per frame) ----
        g.drawString(mc.font, String.format(java.util.Locale.ROOT, "render %.2f ms  setup %.2f ms  rebuild %.2f ms (%d, %d deferred)",
                com.powdercraft.client.VoxelRenderer.frameRenderNs / 1_000_000.0,
                com.powdercraft.client.VoxelRenderer.frameSetupNs / 1_000_000.0,
                com.powdercraft.client.VoxelRenderer.frameRebuildNs / 1_000_000.0,
                com.powdercraft.client.VoxelRenderer.frameRebuilds,
                com.powdercraft.client.VoxelRenderer.frameDeferredRebuilds), x, y, green); y += line;
        g.drawString(mc.font, String.format(java.util.Locale.ROOT, "scan %.2f  emit %.2f  wall %.2f ms",
                com.powdercraft.client.VoxelRenderer.frameScanNs / 1_000_000.0,
                com.powdercraft.client.VoxelRenderer.frameEmitNs / 1_000_000.0,
                com.powdercraft.client.VoxelRenderer.frameWallNs / 1_000_000.0), x, y, green); y += line;
        g.drawString(mc.font, String.format(java.util.Locale.ROOT, "cap hit %.0f%%", com.powdercraft.client.VoxelRenderer.capHitPercent()), x, y, green); y += line;
        g.drawString(mc.font, "visited " + com.powdercraft.client.VoxelRenderer.frameVisited
                + "  emitted " + com.powdercraft.client.VoxelRenderer.frameEmitted
                + "  fast " + com.powdercraft.client.VoxelRenderer.frameFastVoxels
                + "  special " + com.powdercraft.client.VoxelRenderer.frameSpecialVoxels
                + "  culled " + com.powdercraft.client.VoxelRenderer.frameCulled
                + String.format(java.util.Locale.ROOT, " (%.0f%%)",
                        100.0 * com.powdercraft.client.VoxelRenderer.frameCulled
                                / Math.max(1, com.powdercraft.client.VoxelRenderer.frameVisited))
                + "  slots S/D " + com.powdercraft.client.VoxelRenderer.frameStaticSlots
                + "/" + com.powdercraft.client.VoxelRenderer.frameDynSlots
                + "  quads S/D " + com.powdercraft.client.VoxelRenderer.frameStaticQuads
                + "/" + com.powdercraft.client.VoxelRenderer.frameDynQuads, x, y, green); y += line;
        int sel = com.powdercraft.client.VoxelRenderer.profSelected;
        if (sel > 0) {
            StringBuilder pp = new StringBuilder("sample sel " + sel + " paths");
            for (int k = 0; k < com.powdercraft.client.VoxelRenderer.PP_COUNT; k++) {
                pp.append(' ').append(com.powdercraft.client.VoxelRenderer.profPathName(k))
                        .append('=').append(com.powdercraft.client.VoxelRenderer.profPathN[k]);
            }
            g.drawString(mc.font, pp.toString(), x, y, green); y += line;
            StringBuilder pc = new StringBuilder("ns/vox (n):");
            long sampledNs = 0L;
            for (int k = 0; k < com.powdercraft.client.VoxelRenderer.PC_COUNT; k++) {
                int n = com.powdercraft.client.VoxelRenderer.profCatN[k];
                if (n == 0) continue;
                long ns = com.powdercraft.client.VoxelRenderer.profCatNs[k];
                sampledNs += ns;
                pc.append(' ').append(com.powdercraft.client.VoxelRenderer.profCatName(k))
                        .append('=').append(ns / n).append('(').append(n).append(')');
            }
            pc.append(String.format(java.util.Locale.ROOT, "  sum %.2f ms  emit %.2f ms",
                    sampledNs / 1.0E6, com.powdercraft.client.VoxelRenderer.frameEmitNs / 1.0E6));
            g.drawString(mc.font, pc.toString(), x, y, green); y += line;
        }
        g.drawString(mc.font, "quads billboard " + com.powdercraft.client.VoxelRenderer.frameQuadsBillboard
                + " creature " + com.powdercraft.client.VoxelRenderer.frameQuadsCreature
                + " bloom " + com.powdercraft.client.VoxelRenderer.frameQuadsBloom
                + " small " + com.powdercraft.client.VoxelRenderer.frameQuadsSmall, x, y, green); y += line;
        g.drawString(mc.font, "fields drawn " + com.powdercraft.client.VoxelRenderer.frameFields
                + " (vbo " + com.powdercraft.client.VoxelRenderer.frameVboFields
                + ", emit " + com.powdercraft.client.VoxelRenderer.frameEmittedFields
                + ") rebuilt " + com.powdercraft.client.VoxelRenderer.frameRebuilds
                + " deferred " + com.powdercraft.client.VoxelRenderer.frameDeferredRebuilds
                + " reused " + Math.max(0, com.powdercraft.client.VoxelRenderer.frameFields
                        - com.powdercraft.client.VoxelRenderer.frameRebuilds
                        - com.powdercraft.client.VoxelRenderer.frameDeferredRebuilds),
                x, y, green); y += line;
        g.drawString(mc.font, String.format(java.util.Locale.ROOT, "instanced %d fields (%.2f ms, elig %.2f ms)  legacy %d fields  status %s  cfg=%d  vox S/D/L %d/%d/%d",
                com.powdercraft.client.VoxelRenderer.frameInstancedFields,
                com.powdercraft.client.VoxelRenderer.frameInstancedNs / 1.0E6,
                com.powdercraft.client.VoxelRenderer.frameInstEligNs / 1.0E6,
                com.powdercraft.client.VoxelRenderer.frameLegacyFields,
                com.powdercraft.client.VoxelRenderer.INST_STATUS[Math.max(0, Math.min(
                        com.powdercraft.client.VoxelRenderer.INST_STATUS.length - 1,
                        com.powdercraft.client.VoxelRenderer.instStatus))],
                com.powdercraft.PowderConfig.RENDER_INSTANCED.get(),
                com.powdercraft.client.VoxelRenderer.frameInstStaticVoxels,
                com.powdercraft.client.VoxelRenderer.frameInstDynamicVoxels,
                com.powdercraft.client.VoxelRenderer.frameLegacyVoxels), x, y, green); y += line;
        g.drawString(mc.font, String.format(java.util.Locale.ROOT,
                "offset uploads %d (%d KB)  rejected special/alpha/smallDyn/effect %d/%d/%d/%d  draws %d  state queries %d",
                com.powdercraft.client.VoxelRenderer.frameOffsetUploads,
                com.powdercraft.client.VoxelRenderer.frameOffsetBytes / 1024,
                com.powdercraft.client.VoxelRenderer.instRejectCounts[8],
                com.powdercraft.client.VoxelRenderer.instRejectCounts[10],
                com.powdercraft.client.VoxelRenderer.instRejectCounts[7],
                com.powdercraft.client.VoxelRenderer.instRejectCounts[9],
                com.powdercraft.client.InstancedBillboards.frameDrawCalls,
                com.powdercraft.client.InstancedBillboards.frameStateQueries), x, y, green); y += line;
        g.drawString(mc.font, String.format(java.util.Locale.ROOT,
                "lifecycle ms: edit->sync %.1f(%d)  sync->client %.1f(%d)  client->rebuilt %.1f(%d)  rebuilt->visible %.1f(%d)",
                com.powdercraft.block.VoxelBlockEntity.editToSyncNs / 1.0E6 / Math.max(1, com.powdercraft.block.VoxelBlockEntity.editToSyncN),
                com.powdercraft.block.VoxelBlockEntity.editToSyncN,
                com.powdercraft.block.VoxelBlockEntity.syncToClientNs / 1.0E6 / Math.max(1, com.powdercraft.block.VoxelBlockEntity.syncToClientN),
                com.powdercraft.block.VoxelBlockEntity.syncToClientN,
                com.powdercraft.block.VoxelBlockEntity.clientToRebuildNs / 1.0E6 / Math.max(1, com.powdercraft.block.VoxelBlockEntity.clientToRebuildN),
                com.powdercraft.block.VoxelBlockEntity.clientToRebuildN,
                com.powdercraft.block.VoxelBlockEntity.rebuildToVisibleNs / 1.0E6 / Math.max(1, com.powdercraft.block.VoxelBlockEntity.rebuildToVisibleN),
                com.powdercraft.block.VoxelBlockEntity.rebuildToVisibleN), x, y, green); y += line;
        // ---- Server block (singleplayer: same JVM, read directly) ----
        net.minecraft.server.MinecraftServer srv = mc.getSingleplayerServer();
        if (srv != null) {
            float mspt = srv.getAverageTickTime();
            float tps = Math.min(20.0F, 1000.0F / Math.max(50.0F, mspt));
            g.drawString(mc.font, String.format(java.util.Locale.ROOT, "server %.2f ms  TPS %.1f  worst %.1f ms",
                    mspt, tps, com.powdercraft.block.VoxelBlockEntity.worstTickMs()), x, y, green); y += line;
            g.drawString(mc.font, "fields ran " + com.powdercraft.block.VoxelBlockEntity.lastTickRan()
                    + "  deferred " + com.powdercraft.block.VoxelBlockEntity.lastTickDeferred()
                    + "  forced " + com.powdercraft.block.VoxelBlockEntity.lastTickForced(), x, y, green); y += line;
        } else {
            g.drawString(mc.font, "server n/a", x, y, green); y += line;
        }
        for (int sl = 0; sl < com.powdercraft.PerfProbe.SLOTS; sl++) {
            int us = com.powdercraft.PerfProbe.averageUs(sl);
            if (us == 0) continue;
            g.drawString(mc.font, com.powdercraft.PerfProbe.slotName(sl) + " "
                    + String.format(java.util.Locale.ROOT, "%.2f ms", us / 1000.0), x, y, green);
            y += line;
        }
        StringBuilder cnt = new StringBuilder("per step:");
        for (int ci = 0; ci < com.powdercraft.PerfProbe.CNT_SLOTS; ci++) {
            cnt.append(' ').append(com.powdercraft.PerfProbe.counterName(ci))
                    .append('=').append(com.powdercraft.PerfProbe.counterPerStep(ci));
        }
        g.drawString(mc.font, cnt.toString(), x, y, green); y += line;
        Runtime rt = Runtime.getRuntime();
        g.drawString(mc.font, "heap " + ((rt.totalMemory() - rt.freeMemory()) >> 20) + "/" + (rt.maxMemory() >> 20) + " MB",
                x, y, green);
    }

    @SubscribeEvent
    public static void onTooltip(ItemTooltipEvent event) {
        net.minecraft.world.item.ItemStack st = event.getItemStack();
        if (!isPowdercraftItem(st)) return;
        net.minecraft.network.chat.Component hint = PowdercraftFonts.text("Hold P to inspect").withStyle(net.minecraft.ChatFormatting.LIGHT_PURPLE);
        boolean already = event.getToolTip().stream().anyMatch(c -> c.getString().equals(hint.getString()));
        if (!already) event.getToolTip().add(hint);
    }

    /**
     * Scroll wheel changes the paint range ONLY while the range is locked with middle mouse.
     * Unlocked, the scroll wheel keeps working as the hotbar selector.
     */
    @SubscribeEvent
    public static void onScroll(net.minecraftforge.client.event.InputEvent.MouseScrollingEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen != null) return;
        if (!holdsWand(mc.player)) return;
        if (!ClientSimState.distanceLocked) return;
        double delta = event.getScrollDelta();
        if (delta == 0) return;
        int next = ClientSimState.distance + (delta > 0 ? 1 : -1);
        next = Math.max(-1, Math.min(16, next));
        event.setCanceled(true);
        if (next != ClientSimState.distance) DistancePacket.send(next);
    }
}
