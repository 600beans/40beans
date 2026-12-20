package com.powdercraft.item;

import com.powdercraft.block.DustWorld;
import com.powdercraft.block.VoxelBlockEntity;
import com.powdercraft.block.VoxelSim;
import com.powdercraft.block.Voxels;
import com.powdercraft.entity.VoxelShotEntity;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.List;

public class VoxelGunItem extends Item {
    private static final String TAG_ENERGY = "Energy";
    private static final String TAG_BLOCK = "Block";
    private static final int MAX_ENERGY = 5000;
    private static final int SHOT_ENERGY = 100;
    private static final int SHOT_VOXELS = 2;

    public VoxelGunItem(Properties props) { super(props); }

    public static int energy(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        return tag == null ? 0 : Math.max(0, Math.min(MAX_ENERGY, tag.getInt(TAG_ENERGY)));
    }

    public static void setEnergy(ItemStack stack, int value) {
        stack.getOrCreateTag().putInt(TAG_ENERGY, Math.max(0, Math.min(MAX_ENERGY, value)));
    }

    @Nullable
    public static Block selectedBlock(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null || !tag.contains(TAG_BLOCK)) return null;
        ResourceLocation rl = ResourceLocation.tryParse(tag.getString(TAG_BLOCK));
        if (rl == null) return null;
        Block b = ForgeRegistries.BLOCKS.getValue(rl);
        return b == null || b == net.minecraft.world.level.block.Blocks.AIR ? null : b;
    }

    public static void setSelectedBlock(ItemStack stack, @Nullable Block block) {
        if (block == null) stack.getOrCreateTag().remove(TAG_BLOCK);
        else stack.getOrCreateTag().putString(TAG_BLOCK, String.valueOf(ForgeRegistries.BLOCKS.getKey(block)));
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack gun = player.getItemInHand(hand);
        if (level.isClientSide) return InteractionResultHolder.success(gun);

        ItemStack off = player.getOffhandItem();
        // Sneak-use: select offhand voxel ammo (if present) and absorb stone for energy.
        if (player.isShiftKeyDown()) {
            if (hand == InteractionHand.MAIN_HAND && off.getItem() instanceof net.minecraft.world.item.BlockItem bi) {
                Block b = bi.getBlock();
                int vid = Voxels.idOf(b);
                if (vid > 0) setSelectedBlock(gun, b);
            }
            int gained = absorbStone(player, gun);
            Block sel = selectedBlock(gun);
            player.displayClientMessage(Component.literal("Voxel Gun energy: " + energy(gun) + "/" + MAX_ENERGY
                    + (gained > 0 ? " (+" + gained + ")" : "")
                    + " | Ammo: " + (sel == null ? "None" : sel.getName().getString())).withStyle(ChatFormatting.GRAY), true);
            return InteractionResultHolder.sidedSuccess(gun, level.isClientSide());
        }

        // Auto-select offhand voxel if none selected yet.
        Block ammo = selectedBlock(gun);
        if (ammo == null && hand == InteractionHand.MAIN_HAND && off.getItem() instanceof net.minecraft.world.item.BlockItem bi) {
            Block b = bi.getBlock();
            if (Voxels.idOf(b) > 0) {
                setSelectedBlock(gun, b);
                ammo = b;
            }
        }
        if (ammo == null) {
            player.displayClientMessage(Component.literal("Hold a voxel item in offhand (or sneak-use) to select ammo.").withStyle(ChatFormatting.YELLOW), true);
            return InteractionResultHolder.fail(gun);
        }
        int vid = Voxels.idOf(ammo);
        if (vid <= 0) {
            player.displayClientMessage(Component.literal("Selected ammo is not a voxel.").withStyle(ChatFormatting.RED), true);
            return InteractionResultHolder.fail(gun);
        }

        if (energy(gun) < SHOT_ENERGY) absorbStone(player, gun);
        if (energy(gun) < SHOT_ENERGY) {
            player.displayClientMessage(Component.literal("Need stone for energy (" + energy(gun) + "/" + MAX_ENERGY + "). Sneak-use to absorb stone.").withStyle(ChatFormatting.RED), true);
            return InteractionResultHolder.fail(gun);
        }

        if (!consumeAmmo(player, ammo, SHOT_VOXELS)) {
            player.displayClientMessage(Component.literal("Need " + SHOT_VOXELS + "x ").append(ammo.getName()).append(Component.literal(" ammo.")).withStyle(ChatFormatting.RED), true);
            return InteractionResultHolder.fail(gun);
        }

        setEnergy(gun, energy(gun) - SHOT_ENERGY);
        shoot(level, player, vid, ammo);
        player.getCooldowns().addCooldown(this, 12);
        return InteractionResultHolder.sidedSuccess(gun, level.isClientSide());
    }

    private static int absorbStone(Player player, ItemStack gun) {
        int e = energy(gun);
        int room = MAX_ENERGY - e;
        if (room <= 0) return 0;
        int gained = 0;
        for (int i = 0; i < player.getInventory().getContainerSize() && room > 0; i++) {
            ItemStack s = player.getInventory().getItem(i);
            if (s.isEmpty()) continue;
            if (s.is(Items.STONE) || s.is(Items.COBBLESTONE) || s.is(Items.DEEPSLATE) || s.is(Items.COBBLED_DEEPSLATE)) {
                int take = Math.min(s.getCount(), (room + 99) / 100);
                if (take <= 0) continue;
                s.shrink(take);
                int add = Math.min(room, take * 100);
                e += add;
                room -= add;
                gained += add;
            }
        }
        setEnergy(gun, e);
        return gained;
    }

    private static boolean consumeAmmo(Player player, Block ammo, int count) {
        if (player.getAbilities().instabuild) return true;
        int have = 0;
        Item ammoItem = ammo.asItem();
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack s = player.getInventory().getItem(i);
            if (!s.isEmpty() && s.getItem() == ammoItem) have += s.getCount();
        }
        if (have < count) return false;
        int left = count;
        for (int i = 0; i < player.getInventory().getContainerSize() && left > 0; i++) {
            ItemStack s = player.getInventory().getItem(i);
            if (s.isEmpty() || s.getItem() != ammoItem) continue;
            int take = Math.min(left, s.getCount());
            s.shrink(take);
            left -= take;
        }
        return true;
    }

    private static int[] raycastVoxel(net.minecraft.server.level.ServerLevel sl, net.minecraft.world.phys.Vec3 from, net.minecraft.world.phys.Vec3 to) {
        net.minecraft.world.phys.Vec3 diff = to.subtract(from);
        double len = diff.length();
        if (len < 1.0E-6) return null;
        net.minecraft.world.phys.Vec3 dir = diff.scale(1.0D / len);
        int steps = Math.max(1, (int) (len * 16.0D));
        for (int i = 2; i <= steps; i++) { // skip near player
            double d = i / 16.0D;
            net.minecraft.world.phys.Vec3 p = from.add(dir.scale(d));
            int vx = (int) Math.floor(p.x * 16.0D);
            int vy = (int) Math.floor(p.y * 16.0D);
            int vz = (int) Math.floor(p.z * 16.0D);
            int id = DustWorld.readVoxel(sl, vx, vy, vz);
            if (id > 0) return new int[]{vx, vy, vz, id};
        }
        return null;
    }

    private static void shoot(Level level, Player player, int vid, Block ammo) {
        if (!(level instanceof net.minecraft.server.level.ServerLevel sl)) return;
        net.minecraft.world.phys.Vec3 eye = player.getEyePosition();
        net.minecraft.world.phys.Vec3 look = player.getLookAngle();
        double range = 64.0D;
        net.minecraft.world.phys.Vec3 end = eye.add(look.scale(range));

        // Entity hitscan (first living entity hit).
        net.minecraft.world.phys.AABB box = player.getBoundingBox().expandTowards(look.scale(range)).inflate(1.0D);
        net.minecraft.world.entity.Entity hitEntity = null;
        net.minecraft.world.phys.Vec3 hitPos = end;
        double best = range * range;
        for (net.minecraft.world.entity.Entity e : sl.getEntities(player, box, ent -> ent instanceof net.minecraft.world.entity.LivingEntity && ent.isPickable() && ent != player)) {
            net.minecraft.world.phys.AABB eb = e.getBoundingBox().inflate(0.3D);
            java.util.Optional<net.minecraft.world.phys.Vec3> p = eb.clip(eye, end);
            if (p.isPresent()) {
                double d = eye.distanceToSqr(p.get());
                if (d < best) { best = d; hitEntity = e; hitPos = p.get(); }
            }
        }

        // Block hitscan.
        net.minecraft.world.phys.BlockHitResult blockHit = sl.clip(new net.minecraft.world.level.ClipContext(
                eye, end, net.minecraft.world.level.ClipContext.Block.COLLIDER, net.minecraft.world.level.ClipContext.Fluid.NONE, player));
        boolean blockCloser = blockHit.getType() != net.minecraft.world.phys.HitResult.Type.MISS
                && eye.distanceToSqr(blockHit.getLocation()) <= best;
        if (blockCloser) {
            hitPos = blockHit.getLocation();
        }

        // Voxel raymarch (hits voxel clouds/gases that normal block clip misses).
        int[] voxelHit = raycastVoxel(sl, eye.add(look.scale(0.25D)), end);
        if (voxelHit != null) {
            net.minecraft.world.phys.Vec3 vp = new net.minecraft.world.phys.Vec3((voxelHit[0] + 0.5D) / 16.0D, (voxelHit[1] + 0.5D) / 16.0D, (voxelHit[2] + 0.5D) / 16.0D);
            double vd = eye.distanceToSqr(vp);
            if (vd < eye.distanceToSqr(hitPos)) {
                hitPos = vp;
                hitEntity = null;
                blockCloser = false;
                // treat as voxel hit: apply shot properties to hit voxel (works while paused), don't spawn glob
                killLifeAt(sl, vp);
                applyVoxelToVoxel(sl, voxelHit[0], voxelHit[1], voxelHit[2], voxelHit[3], vid);
                spawnLaser(sl, eye.add(look.scale(0.2D)).add(0, -0.05D, 0), hitPos, vid);
                level.playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.BEACON_ACTIVATE, SoundSource.PLAYERS, 0.25F, 2.0F);
                return;
            }
        }

        // Laser visual.
        spawnLaser(sl, eye.add(look.scale(0.2D)).add(0, -0.05D, 0), hitPos, vid);

        if (hitEntity instanceof net.minecraft.world.entity.LivingEntity living && !blockCloser) {
            float damage = Math.max(1.0F, Math.min(12.0F, 1.0F + Voxels.density(vid) / 40.0F + Voxels.sinkWeight(vid) / 50.0F));
            living.hurt(sl.damageSources().thrown(player, player), damage);
            applyVoxelHit(living, vid);
        } else if (blockHit.getType() != net.minecraft.world.phys.HitResult.Type.MISS) {
            // Apply voxel properties at impact; don't place extra voxels (avoids glob).
            net.minecraft.world.phys.Vec3 in = blockHit.getLocation().subtract(net.minecraft.world.phys.Vec3.atLowerCornerOf(blockHit.getDirection().getNormal()).scale(0.0625D));
            killLifeAt(sl, in);
            applyVoxelToWorld(sl, in, vid);
        } else {
            // Miss: place 1 voxel at end point.
            placeOneVoxel(sl, end, vid, ammo, look);
        }

        level.playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.BEACON_ACTIVATE, SoundSource.PLAYERS, 0.35F, 2.0F);
    }

    private static void spawnLaser(net.minecraft.server.level.ServerLevel sl, net.minecraft.world.phys.Vec3 from, net.minecraft.world.phys.Vec3 to, int vid) {
        net.minecraft.world.phys.Vec3 diff = to.subtract(from);
        double len = diff.length();
        if (len < 0.001D) return;
        net.minecraft.world.phys.Vec3 step = diff.scale(1.0D / len);
        int count = Math.min(120, Math.max(8, (int) (len * 2.5D)));
        int c = Voxels.color(vid);
        int cr = (c >> 16) & 0xFF, cg = (c >> 8) & 0xFF, cb = c & 0xFF;
        int core = ((Math.min(255, cr + (255-cr)/3) << 16) | (Math.min(255, cg + (255-cg)/3) << 8) | Math.min(255, cb + (255-cb)/3));
        for (int i = 0; i <= count; i++) {
            double t = i / (double) count;
            net.minecraft.world.phys.Vec3 p = from.add(diff.scale(t));
            sl.sendParticles(com.powdercraft.PlusParticleOptions.color(c, 0.95F, 0.07F), p.x, p.y, p.z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
            if (i % 3 == 0) {
                sl.sendParticles(com.powdercraft.PlusParticleOptions.color(core, 0.80F, 0.04F), p.x, p.y, p.z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
            }
        }
    }

    private static void placeOneVoxel(net.minecraft.server.level.ServerLevel sl, net.minecraft.world.phys.Vec3 hitPos, int baseId, Block ammo, net.minecraft.world.phys.Vec3 dir) {
        if (ammo == null) return;
        net.minecraft.world.phys.Vec3 d = dir.lengthSqr() > 1.0E-6 ? dir.normalize() : new net.minecraft.world.phys.Vec3(0, 0, 0);
        int vx = (int) Math.floor(hitPos.x * 16.0 - d.x * 0.5);
        int vy = (int) Math.floor(hitPos.y * 16.0 - d.y * 0.5);
        int vz = (int) Math.floor(hitPos.z * 16.0 - d.z * 0.5);
        if (DustWorld.putExact(sl, vx, vy, vz, baseId, null)) {
            net.minecraft.core.BlockPos p = new net.minecraft.core.BlockPos(vx >> 4, vy >> 4, vz >> 4);
            if (sl.getBlockEntity(p) instanceof VoxelBlockEntity vb) {
                int i = VoxelSim.idx(vx & 15, vy & 15, vz & 15);
                if ((vb.c[i]) == baseId) {
                    int normal = Voxels.lifeUnits(baseId);
                    int fiveSeconds = 100;
                    int life = (normal <= 0) ? fiveSeconds : Math.min(normal, fiveSeconds);
                    vb.life[i] = (byte) Math.max(1, Math.min(255, life));
                    vb.touch();
                }
            }
        }
    }

    private static void killLifeAt(net.minecraft.server.level.ServerLevel sl, net.minecraft.world.phys.Vec3 pos) {
        int bx = (int) Math.floor(pos.x * 16.0);
        int by = (int) Math.floor(pos.y * 16.0);
        int bz = (int) Math.floor(pos.z * 16.0);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int vx = bx + dx, vy = by + dy, vz = bz + dz;
                    net.minecraft.core.BlockPos p = new net.minecraft.core.BlockPos(vx >> 4, vy >> 4, vz >> 4);
                    if (!(sl.getBlockEntity(p) instanceof VoxelBlockEntity vb)) continue;
                    int i = VoxelSim.idx(vx & 15, vy & 15, vz & 15);
                    int id = vb.c[i];
                    if (id > 0 && Voxels.isLife(id)) {
                        creatureDrop(sl, pos, id);
                        vb.setCell(i, Voxels.isWormSegment(id) || Voxels.isAntSegment(id) || id == Voxels.BIRD || id == Voxels.BLOOD || id == Voxels.GOO_SLIME ? Voxels.BLOOD : 0);
                        vb.life[i] = 0;
                        vb.touch();
                    }
                }
            }
        }
    }

    /** Creature-specific loot: birds shed feathers, ants sugar, shot fish cook. */
    private static void creatureDrop(net.minecraft.server.level.ServerLevel sl, net.minecraft.world.phys.Vec3 pos, int id) {
        net.minecraft.world.item.ItemStack drop = null;
        if (id == Voxels.BIRD) drop = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.FEATHER);
        else if (Voxels.isAntSegment(id)) drop = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SUGAR);
        else if (id == Voxels.FISH) drop = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COOKED_COD);
        if (drop != null) {
            net.minecraft.world.level.block.Block.popResource(sl, net.minecraft.core.BlockPos.containing(pos), drop);
        }
    }

    private static void applyVoxelToWorld(net.minecraft.server.level.ServerLevel sl, net.minecraft.world.phys.Vec3 pos, int shotVid) {
        int vx = (int) Math.floor(pos.x * 16.0D);
        int vy = (int) Math.floor(pos.y * 16.0D);
        int vz = (int) Math.floor(pos.z * 16.0D);
        int targetId = DustWorld.readVoxel(sl, vx, vy, vz);
        if (targetId > 0) applyVoxelToVoxel(sl, vx, vy, vz, targetId, shotVid);
    }

    private static void applyVoxelToVoxel(net.minecraft.server.level.ServerLevel sl, int vx, int vy, int vz, int targetId, int shotVid) {
        net.minecraft.core.BlockPos p = new net.minecraft.core.BlockPos(vx >> 4, vy >> 4, vz >> 4);
        if (!(sl.getBlockEntity(p) instanceof VoxelBlockEntity vb)) return;
        int i = VoxelSim.idx(vx & 15, vy & 15, vz & 15);
        int cur = vb.c[i];
        if (cur <= 0) return;
        boolean changed = false;

        float shotTemp = Voxels.baseTemp(shotVid);
        // Heat transfer / ignition.
        if (shotTemp >= 200.0F || shotVid == Voxels.FLAME || shotVid == Voxels.LAVA_ELEMENT || shotVid == Voxels.EMBR || shotVid == Voxels.MOLTEN_IRON) {
            float add = Math.max(shotTemp, 400.0F);
            vb.t[i] = Math.min(4000.0F, Math.max(vb.t[i], vb.t[i] * 0.5F + add * 0.5F));
            changed = true;
            int ignite = Voxels.ignite(cur);
            if (ignite > 0 && vb.t[i] >= ignite * 0.6F) {
                // mark as hot enough to catch; actual fire/explosion happens when sim runs (respects pause)
                vb.t[i] = Math.max(vb.t[i], ignite + 20.0F);
                if (cur == Voxels.TNT || cur == Voxels.C4) {
                    // arm it; sim will explode on unpause
                    vb.life[i] = (byte) Math.max(1, Math.min(40, vb.life[i] == 0 ? 20 : vb.life[i]));
                }
                changed = true;
            }
        }
        // Cold.
        if (shotTemp <= -20.0F || shotVid == Voxels.ICE || shotVid == Voxels.SNOW || shotVid == Voxels.LN2) {
            vb.t[i] = Math.min(vb.t[i], shotTemp);
            changed = true;
        }
        // Water puts out fire-ish heat quickly.
        if (shotVid == Voxels.WATER_ELEMENT || shotVid == Voxels.DISTILLED_WATER || shotVid == Voxels.SALTWATER) {
            if (vb.t[i] > 100.0F) { vb.t[i] = Math.max(20.0F, vb.t[i] * 0.35F); changed = true; }
        }
        // Acid/corrosion.
        if (shotVid == Voxels.ACID && cur != Voxels.ACID && cur != Voxels.GLASS && cur != Voxels.REFINED_OBSIDIAN) {
            vb.life[i] = (byte) Math.max(0, (vb.life[i] & 0xFF) - 20);
            if ((vb.life[i] & 0xFF) == 0 && Voxels.density(cur) < 200) { vb.setCell(i, 0); vb.t[i] = 20.0F; }
            changed = true;
        }
        if (changed) vb.touch();
    }

    private static void applyVoxelHit(net.minecraft.world.entity.LivingEntity target, int vid) {
        if (vid == Voxels.FLAME || vid == Voxels.LAVA_ELEMENT || Voxels.baseTemp(vid) >= 400.0F) {
            target.setSecondsOnFire(5);
        } else if (vid == Voxels.ACID || vid == Voxels.VIRUS || vid == Voxels.POISON_GAS) {
            target.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.POISON, 20 * 6, 1));
        } else if (vid == Voxels.ICE || vid == Voxels.SNOW || vid == Voxels.LN2 || vid == Voxels.RIME || vid == Voxels.NICE || Voxels.baseTemp(vid) <= -50.0F) {
            target.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.MOVEMENT_SLOWDOWN, 20 * 6, 1));
            target.setTicksFrozen(Math.min(target.getTicksRequiredToFreeze() + 80, target.getTicksFrozen() + 80));
        } else if (vid == Voxels.OIL || vid == Voxels.GOO) {
            target.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.MOVEMENT_SLOWDOWN, 20 * 5, 1));
        } else if (vid == Voxels.ELECTRON || vid == Voxels.BTRY || vid == Voxels.LIGH) {
            target.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.WEAKNESS, 20 * 4, 0));
        } else if (vid == Voxels.PLUTONIUM || vid == Voxels.URANIUM) {
            target.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.WITHER, 20 * 5, 0));
        } else if (vid == Voxels.SALT || vid == Voxels.SALTWATER) {
            target.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.HUNGER, 20 * 6, 0));
        } else if (vid == Voxels.SMOKE) {
            target.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.BLINDNESS, 20 * 3, 0));
        } else if (Voxels.density(vid) >= 200) {
            target.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.MOVEMENT_SLOWDOWN, 20 * 2, 0));
        }
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tip, TooltipFlag flag) {
        Block b = selectedBlock(stack);
        tip.add(Component.literal("Energy: " + energy(stack) + "/" + MAX_ENERGY + " (stone)").withStyle(ChatFormatting.GRAY));
        tip.add(Component.literal("Ammo: ").withStyle(ChatFormatting.GRAY)
                .append(b == null ? Component.literal("None (offhand voxel / sneak-use)") : b.getName().copy().withStyle(ChatFormatting.AQUA)));
        tip.add(Component.literal("Shoots 2 voxels for 100 energy. Sneak-use: absorb stone.").withStyle(ChatFormatting.DARK_GRAY));
    }
}
