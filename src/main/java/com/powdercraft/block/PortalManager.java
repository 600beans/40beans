package com.powdercraft.block;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;

/** Tracks one active orange and one active blue portal glob per level, Portal-gun style. */
public final class PortalManager {
    private static final class PortalRef {
        final BlockPos pos;
        final net.minecraft.core.Direction facing; // front/exit direction
        PortalRef(BlockPos pos, net.minecraft.core.Direction facing) { this.pos = pos; this.facing = facing; }
    }
    private static PortalLinks links(ServerLevel level) { return PortalLinks.get(level); }
    private static final String CD_KEY = "PowdercraftPortalCdUntil";
    /** Short enough to bounce A<->B like Portal; long enough to stop a same-tick re-entry. */
    private static final int CD_TICKS = 2;

    private PortalManager() {}

    public static boolean isPortal(int id) { return id == Voxels.PORTAL_ORANGE || id == Voxels.PORTAL_BLUE; }
    public static boolean isOrange(int id) { return id == Voxels.PORTAL_ORANGE; }
    public static boolean isBlue(int id) { return id == Voxels.PORTAL_BLUE; }

    public static void register(ServerLevel level, BlockPos field, int id) {
        register(level, field, id, null);
    }

    public static void register(ServerLevel level, BlockPos field, int id, net.minecraft.core.Direction facing) {
        if (!isPortal(id)) return;
        PortalLinks l = links(level);
        BlockPos cur = isOrange(id) ? l.orange : l.blue;
        net.minecraft.core.Direction curFace = isOrange(id) ? l.orangeFace : l.blueFace;
        // The orb's facing belongs to the orb, not to every voxel sprayed afterwards: once this
        // field is the registered portal, later voxels of the same orb must not rotate it as the
        // player's aim wanders. Only a genuinely new field may set a new facing.
        boolean sameField = field.equals(cur);
        net.minecraft.core.Direction f = facing != null ? facing : curFace;
        if (sameField && facing != null && curFace != null) f = curFace;
        if (isOrange(id)) {
            l.orange = field.immutable();
            l.orangeFace = f;
        } else {
            l.blue = field.immutable();
            l.blueFace = f;
        }
        l.centreCache.keySet().removeIf(k -> k.pos().equals(field));
        l.centreStamp.keySet().removeIf(k -> k.pos().equals(field));
        l.setDirty();
    }

    /**
     * Non-authoritative registration used by the simulation, by dust placement without a player, and
     * by entities brushing against a portal. It only claims the slot when no live portal of that colour
     * is registered yet. Extra globs are left as decoration instead of stealing the link every tick
     * (which used to make a pair flip between globs and unlink when one was broken).
     */
    public static void registerAuto(ServerLevel level, BlockPos field, int id) {
        if (!isPortal(id)) return;
        PortalLinks l = links(level);
        BlockPos cur = isOrange(id) ? l.orange : l.blue;
        if (cur == null) {
            register(level, field, id, null);
            return;
        }
        if (cur.equals(field)) return;
        // Keep the active link unless its field has vanished or no longer holds this colour
        // (a dust field that survived its orb would otherwise keep a dead link forever).
        if (fieldHas(level, cur, id)) return;
        register(level, field, id, null);
    }

    /** Called when a portal voxel is erased; drops the active link if that field no longer has the colour. */
    public static void onVoxelRemoved(ServerLevel level, BlockPos field, int id) {
        if (!isPortal(id)) return;
        PortalLinks l = links(level);
        BlockPos cur = isOrange(id) ? l.orange : l.blue;
        if (cur == null || !cur.equals(field)) return;
        if (!fieldHas(level, field, id)) {
            if (isOrange(id)) l.orange = null;
            else l.blue = null;
            l.setDirty();
        }
        l.centreCache.keySet().removeIf(k -> k.pos().equals(field));
        l.centreStamp.keySet().removeIf(k -> k.pos().equals(field));
    }

    /**
     * Drops both links when a whole dust field is removed. Called from the block's onRemove, so a
     * broken orb cannot leave a stale partner behind for the next teleport to read.
     */
    public static void onFieldRemoved(ServerLevel level, BlockPos field) {
        PortalLinks l = links(level);
        boolean changed = false;
        if (field.equals(l.orange)) { l.orange = null; changed = true; }
        if (field.equals(l.blue)) { l.blue = null; changed = true; }
        l.centreCache.keySet().removeIf(k -> k.pos().equals(field));
        l.centreStamp.keySet().removeIf(k -> k.pos().equals(field));
        if (changed) l.setDirty();
    }

    private static boolean fieldHas(ServerLevel level, BlockPos field, int id) {
        if (!(level.getBlockEntity(field) instanceof VoxelBlockEntity be)) return false;
        for (int i = 0; i < be.c.length; i++) {
            if ((be.c[i]) == id) return true;
        }
        return false;
    }

    public static BlockPos partner(ServerLevel level, int id) {
        PortalRef ref = partnerRef(level, id);
        return ref == null ? null : ref.pos;
    }

    private static PortalRef partnerRef(ServerLevel level, int id) {
        if (!isPortal(id)) return null;
        PortalLinks l = links(level);
        return isOrange(id) ? refOf(l.blue, l.blueFace) : refOf(l.orange, l.orangeFace);
    }

    private static PortalRef ref(ServerLevel level, int id) {
        if (!isPortal(id)) return null;
        PortalLinks l = links(level);
        return isOrange(id) ? refOf(l.orange, l.orangeFace) : refOf(l.blue, l.blueFace);
    }

    private static PortalRef refOf(BlockPos pos, net.minecraft.core.Direction face) {
        return pos == null ? null : new PortalRef(pos, face);
    }

    /**
     * Only the bright front face is an entrance: an entity approaching from behind the orb is
     * ignored instead of teleporting through the dark back frame.
     */
    public static boolean entersFront(ServerLevel level, Entity entity, int id, BlockPos field) {
        net.minecraft.core.Direction f = facing(level, id);
        net.minecraft.world.phys.Vec3 rel = entity.position().subtract(
                net.minecraft.world.phys.Vec3.atCenterOf(field));
        double relDot = rel.x * f.getStepX() + rel.y * f.getStepY() + rel.z * f.getStepZ();
        if (relDot >= -0.05D) return true;
        // Past the centre plane but heading out of the bright face: a fast player crosses the
        // whole block in one tick, and the old strict half-space test rejected them mid-entry.
        net.minecraft.world.phys.Vec3 heading = entity.getLookAngle();
        if (heading.lengthSqr() < 1.0E-6D) heading = entity.getDeltaMovement();
        return heading.x * f.getStepX() + heading.y * f.getStepY() + heading.z * f.getStepZ() > 0.1D;
    }

    public static net.minecraft.core.Direction facing(ServerLevel level, int id) {
        PortalRef r = ref(level, id);
        return r == null ? net.minecraft.core.Direction.NORTH : r.facing;
    }

    public static Vec3 dir(net.minecraft.core.Direction d) {
        return new Vec3(d.getStepX(), d.getStepY(), d.getStepZ());
    }

    /**
     * Applies the shortest rotation taking {@code from} onto {@code to} to {@code v} (Rodrigues).
     * This is the whole Portal trick: no history, only the current relative orientation of the
     * two portal planes. Opposite vectors use a deterministic perpendicular axis for the 180
     * degree roll so repeated traversals are identical.
     */
    public static Vec3 rotateBetween(Vec3 v, Vec3 from, Vec3 to) {
        Vec3 a = from.normalize();
        Vec3 b = to.normalize();
        double dot = Math.max(-1.0D, Math.min(1.0D, a.dot(b)));
        Vec3 axis = a.cross(b);
        double len = axis.length();
        if (len < 1.0E-6D) {
            if (dot > 0.0D) return v;
            Vec3 ref = Math.abs(a.y) < 0.9D ? new Vec3(0, 1, 0) : new Vec3(0, 0, 1);
            Vec3 u = a.cross(ref).normalize();
            return v.scale(-1.0D).add(u.scale(2.0D * v.dot(u)));
        }
        axis = axis.scale(1.0D / len);
        double angle = Math.atan2(len, dot);
        double cos = Math.cos(angle), sin = Math.sin(angle);
        return v.scale(cos)
                .add(axis.cross(v).scale(sin))
                .add(axis.scale(axis.dot(v) * (1.0D - cos)));
    }

    /** World-space centre of a portal orb (centroid of its voxels), cached briefly per level. */
    public static Vec3 centre(ServerLevel level, BlockPos field, int id) {
        PortalLinks l = links(level);
        PortalLinks.OrbKey key = new PortalLinks.OrbKey(field, id);
        long now = level.getGameTime();
        Long stamp = l.centreStamp.get(key);
        if (stamp != null && now - stamp < 40L) {
            Vec3 cached = l.centreCache.get(key);
            if (cached != null) return cached;
        }
        Vec3 centre = Vec3.atCenterOf(field);
        if (level.getBlockEntity(field) instanceof VoxelBlockEntity be) {
            int sn = be.simN();
            double sx = 0, sy = 0, sz = 0;
            int n = 0;
            for (int i = 0; i < be.c.length; i++) {
                if (be.c[i] != id) continue;
                int x = i % sn, y = (i / sn) % sn, z = i / (sn * sn);
                Vec3 vc = be.voxelCenter(x, y, z);
                sx += vc.x; sy += vc.y; sz += vc.z;
                n++;
            }
            if (n > 0) centre = new Vec3(sx / n, sy / n, sz / n);
        }
        l.centreCache.put(key, centre);
        l.centreStamp.put(key, now);
        return centre;
    }

    /** Portal voxel of {@code id} closest to a mapped world point (shape is preserved by the map). */
    public static int[] findPortalVoxelNear(VoxelBlockEntity be, int id, Vec3 target) {
        int sn = be.simN();
        int bx = -1, by = -1, bz = -1;
        double best = Double.MAX_VALUE;
        for (int i = 0; i < be.c.length; i++) {
            if (be.c[i] != id) continue;
            int x = i % sn, y = (i / sn) % sn, z = i / (sn * sn);
            double d2 = be.voxelCenter(x, y, z).distanceToSqr(target);
            if (d2 < best) { best = d2; bx = x; by = y; bz = z; }
        }
        return bx < 0 ? null : new int[]{bx, by, bz};
    }

    /**
     * Colour for one portal voxel: the back hemisphere (the side you will NOT come out of) is nearly
     * black, the front rim is the bright portal-frame colour, and the front interior is the bright
     * exit face. Shared by the sim pass and by placement so the dark side exists immediately.
     */
    public static int faceTint(ServerLevel level, int id, int lx, int ly, int lz, int sn) {
        net.minecraft.core.Direction facing = facing(level, id);
        int half = sn / 2;
        int relX = lx - half, relY = ly - half, relZ = lz - half;
        int dot = relX * facing.getStepX() + relY * facing.getStepY() + relZ * facing.getStepZ();
        float dist = (float) Math.sqrt(relX * relX + relY * relY + relZ * relZ);
        float rel = half <= 0 ? 0.0F : dist / half;
        int h = (lx * 73856093) ^ (ly * 19349663) ^ (lz * 83492791);
        boolean orange = isOrange(id);

        if (dot <= 0) {
            // Back side: the side you will NOT come out of. Nearly black with a dim outer edge and
            // rare bright glints so the dark face still reads as a surface rather than a hole.
            if ((h & 127) == 0) return orange ? 0x6A2A00 : 0x1B4E8C;
            if (rel >= 0.72F) return shade(orange ? 0x4A1E00 : 0x031E3C, h);
            return shade(orange ? 0x140300 : 0x01030C, h);
        }
        // Front/exit side: a bright frame, a mid ring, and a hot core, so the orb reads as a lens.
        if (rel >= 0.80F) return shade(orange ? 0xFF7000 : 0x2FA6FF, h);
        if (rel >= 0.55F) return shade(orange ? 0xFF9A20 : 0x5DC2FF, h);
        return shade(orange ? 0xFFE0B0 : 0xD8F4FF, h);
    }

    /** Small deterministic brightness variation so the orb has grain instead of flat colour bands. */
    private static int shade(int rgb, int h) {
        float k = 0.88F + ((h & 15) / 15.0F) * 0.20F;
        int r = Math.min(255, (int) (((rgb >> 16) & 255) * k));
        int g = Math.min(255, (int) (((rgb >> 8) & 255) * k));
        int b = Math.min(255, (int) ((rgb & 255) * k));
        return (r << 16) | (g << 8) | b;
    }

    public static void clearField(ServerLevel level, BlockPos field, int id) {
        if (!(level.getBlockEntity(field) instanceof VoxelBlockEntity be)) return;
        boolean changed = false;
        for (int i = 0; i < be.c.length; i++) {
            if ((be.c[i]) == id) {
                be.setCell(i, 0); be.t[i] = 22.0F; be.life[i] = 0; be.exposure[i] = 0;
                be.drops[i] = 0; be.press[i] = 0.0F; be.src[i] = 0; be.rainbow[i] = 0;
                be.tint[i] = 0; be.anchor[i] = 0; be.vx[i] = 0; be.vy[i] = 0; be.vz[i] = 0;
                changed = true;
            }
        }
        if (changed) {
            be.wake(); be.touch(); be.setChanged();
            level.sendBlockUpdated(field, be.getBlockState(), be.getBlockState(), 3);
            PortalManager.onVoxelRemoved(level, field, id);
        }
    }

    /** Teleport an entity to the opposite portal's location. Returns true on success. */
    public static boolean teleportToPartner(ServerLevel level, Entity entity, int id) {
        if (!isPortal(id) || entity == null) return false;
        long now = level.getGameTime();
        long next = entity.getPersistentData().getLong(CD_KEY);
        if (now < next) return false;
        int partnerId = isOrange(id) ? Voxels.PORTAL_BLUE : Voxels.PORTAL_ORANGE;
        PortalRef inRef = ref(level, id);
        PortalRef outRef = partnerRef(level, id);
        BlockPos destField = outRef != null ? outRef.pos : null;
        VoxelBlockEntity destBe = null;
        int[] dest = null;
        if (destField != null && level.getBlockEntity(destField) instanceof VoxelBlockEntity be) {
            destBe = be;
            dest = findPortalVoxel(be, partnerId);
        }
        // Fallback scans were removed: guessing at a nearby orb could hijack the link and drop the
        // traveller somewhere unrelated (e.g. beneath the platform). A stale link is cleared and
        // the traversal simply fails until a portal is placed again.
        if (destField != null && dest == null) {
            onVoxelRemoved(level, destField, partnerId);
            return false;
        }
        if (destField == null || dest == null) return false;
        net.minecraft.core.Direction inFront = inRef != null ? inRef.facing : facingFromMotion(entity.getDeltaMovement());
        net.minecraft.core.Direction outFront = outRef != null ? outRef.facing : inFront.getOpposite();
        // Stateless relative transform (Portal/Source model): entering the front of A means
        // travelling along -A.face, and leaving the front of B means travelling along +B.face.
        // Position, look and velocity are all re-expressed with this one rotation; nothing is
        // carried over from earlier hops.
        Vec3 from = dir(inFront).scale(-1.0D);
        Vec3 to = dir(outFront);
        Vec3 inCentre = inRef != null ? centre(level, inRef.pos, id) : entity.position();
        Vec3 outCentre = destBe != null ? centre(level, destField, partnerId) : Vec3.atCenterOf(destField);
        Vec3 offset = rotateBetween(entity.position().subtract(inCentre), from, to);
        // Clamp the mapped offset to the exit orb's aperture: an unbounded offset could put the
        // traveller a block off the orb (and off the platform) after a rotation.
        if (offset.lengthSqr() > 0.1225D) offset = offset.normalize().scale(0.35D);
        Vec3 mapped = outCentre.add(offset);
        // Emerge just past the exit face so stepping through feels continuous and the body is
        // clear of the orb before physics resumes.
        mapped = mapped.add(to.scale(0.40D));
        double dx = mapped.x, dy = mapped.y, dz = mapped.z;
        // If the exit lands in a solid block (portal painted on a wall/floor), walk out along the
        // exit direction first, then upward, so the entity is never left inside the frame.
        for (int i = 0; i < 16; i++) {
            BlockPos at = BlockPos.containing(dx, dy, dz);
            if (!level.getBlockState(at).isCollisionShapeFullBlock(level, at)) break;
            if (i < 10) {
                dx += to.x * 0.25D;
                dy += to.y * 0.25D;
                dz += to.z * 0.25D;
            } else {
                dy += 0.25D;
            }
        }

        // "Speedy thing goes in, speedy thing comes out": the speed magnitude is kept and only
        // the direction is re-expressed in the exit frame. A near-standing traveller gets a
        // small push out so they never re-enter the portal they just left.
        Vec3 inVel = entity.getDeltaMovement();
        double speed = inVel.length();
        Vec3 outVel = speed > 0.05D ? rotateBetween(inVel, from, to) : to.scale(0.35D);
        if (outVel.lengthSqr() < 1.0E-6D) outVel = to.scale(0.35D);
        // Always spit the traveller out of the exit face: keep the tangential motion but give
        // the normal component a floor, so a slow walk-in still leaves the portal instead of
        // being set down on the block in front of it.
        double normal = outVel.dot(to);
        if (normal < 0.30D) outVel = outVel.add(to.scale(0.30D - normal));

        // The camera is left exactly as it was: only position and velocity cross the portal.
        float yaw = entity.getYRot();
        float pitch = entity.getXRot();

        // Set the cooldown BEFORE moving so the destination portal cannot immediately bounce us back.
        entity.getPersistentData().putLong(CD_KEY, now + CD_TICKS);
        try {
            if (entity instanceof ServerPlayer sp) {
                // Exactly one teleport for players: ServerPlayer#teleportTo already forwards to the
                // connection, so calling both causes a double-teleport that can drop the player back.
                sp.connection.teleport(dx, dy, dz, yaw, pitch);
            } else {
                entity.teleportTo(dx, dy, dz);
            }
            entity.setDeltaMovement(outVel);
            entity.hurtMarked = true;
            entity.fallDistance = 0.0F;
        } catch (Throwable ignored) {
            // Never let a bad portal state take down the server tick; just clear the cooldown.
            entity.getPersistentData().putLong(CD_KEY, 0L);
            return false;
        }
        return true;
    }

    private static net.minecraft.core.Direction facingFromMotion(net.minecraft.world.phys.Vec3 vel) {
        if (vel.lengthSqr() < 1.0E-6) return net.minecraft.core.Direction.NORTH;
        double ax = Math.abs(vel.x), ay = Math.abs(vel.y), az = Math.abs(vel.z);
        if (ay > ax && ay > az) return vel.y > 0 ? net.minecraft.core.Direction.UP : net.minecraft.core.Direction.DOWN;
        if (ax >= az) return vel.x > 0 ? net.minecraft.core.Direction.EAST : net.minecraft.core.Direction.WEST;
        return vel.z > 0 ? net.minecraft.core.Direction.SOUTH : net.minecraft.core.Direction.NORTH;
    }

    /** Find a safe exit voxel near the top-middle of a portal glob. */
    public static int[] findPortalVoxel(VoxelBlockEntity be, int id) {
        int best = Integer.MIN_VALUE;
        boolean found = false;
        int sn = be.simN();
        int half = sn / 2;
        int bx = half, by = half, bz = half;
        // Use simN rather than the 16-voxel dust assumption: fields can be multi-block, and reading
        // x/y/z with a hardcoded mask used to return a voxel from the wrong part of the field
        // (which teleported players to the wrong place).
        for (int i = 0; i < be.c.length; i++) {
            if ((be.c[i]) != id) continue;
            int x = i % sn, y = (i / sn) % sn, z = i / (sn * sn);
            // Prefer a voxel with open space around it (so the entity is not teleported into a
            // wall), then one near the middle of the orb. The old score always chose the topmost
            // voxel, even when it was buried in the frame.
            int free = 0;
            for (int d = 0; d < 6; d++) {
                int nx = x + VoxelSim.DX[d], ny = y + VoxelSim.DY[d], nz = z + VoxelSim.DZ[d];
                if (nx < 0 || nx >= sn || ny < 0 || ny >= sn || nz < 0 || nz >= sn) free++;
                else if (be.c[nx + sn * (ny + sn * nz)] == 0) free++;
            }
            int score = free * 100 - Math.abs(x - half) - Math.abs(y - half) - Math.abs(z - half);
            if (!found || score > best) { best = score; bx = x; by = y; bz = z; found = true; }
        }
        return found ? new int[]{bx, by, bz} : null;
    }
}
