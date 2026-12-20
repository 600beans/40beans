package com.powdercraft.compat;

import com.powdercraft.PowderConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.energy.IEnergyStorage;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Soft, reflection-based bridge from Powdercraft blasts to Mekanism's real machines.
 *
 * <p>No Mekanism class is imported: the project deliberately compiles without it. When Mekanism is
 * installed we look up its already-registered capability objects and gas providers reflectively, then
 * push water vapour into an existing chemical tank and FE into an existing energy buffer. Nothing is
 * registered here — the evaporation plant, gas tank, turbine valve and condenser are all the mod's own
 * blocks. Without Mekanism the calls are harmless no-ops, so Powdercraft keeps working standalone.</p>
 */
public final class SteamLoop {
    private static final boolean MEKANISM = ModList.get().isLoaded("mekanism");
    private static final boolean GENERATORS = ModList.get().isLoaded("mekanismgenerators");

    private static final Object GAS_CAP = capability("mekanism.common.capabilities.Capabilities", "GAS_HANDLER");
    private static final Object HEAT_CAP = capability("mekanism.common.capabilities.Capabilities", "HEAT_HANDLER");
    private static final Object EXECUTE = action("EXECUTE");

    private SteamLoop() {}

    public static boolean mekanismLoaded() { return MEKANISM; }
    public static boolean generatorsLoaded() { return GENERATORS; }

    private static Object capability(String className, String field) {
        if (!MEKANISM) return null;
        try {
            Field f = Class.forName(className).getField(field);
            return f.get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object action(String name) {
        if (!MEKANISM) return null;
        try {
            @SuppressWarnings({"unchecked", "rawtypes"})
            Class<? extends Enum> e = (Class<? extends Enum>) Class.forName("mekanism.api.Action");
            return Enum.valueOf(e, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object gasProvider(String field) {
        if (!MEKANISM) return null;
        try {
            return Class.forName("mekanism.common.registries.MekanismGases").getField(field).get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object gasStack(Object provider, long amount) {
        if (provider == null || amount <= 0) return null;
        try {
            Class<?> providerType = Class.forName("mekanism.api.providers.IGasProvider");
            Constructor<?> ctor = Class.forName("mekanism.api.chemical.gas.GasStack")
                    .getConstructor(providerType, long.class);
            return ctor.newInstance(provider, amount);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object handler(BlockEntity be, Object cap, Direction side) {
        if (be == null || cap == null) return null;
        try {
            Method m = BlockEntity.class.getMethod("getCapability", Capability.class, Direction.class);
            Object lazy = m.invoke(be, cap, side);
            if (lazy == null) return null;
            Method orElse = lazy.getClass().getMethod("orElse", Object.class);
            Object result = orElse.invoke(lazy, (Object) null);
            return result == null ? null : result;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object call(Object target, String name, Class<?>[] params, Object... args) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(name, params);
            return m.invoke(target, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int tanks(Object handler) {
        Object n = call(handler, "getTanks", new Class<?>[0]);
        return n instanceof Integer i ? i : 0;
    }

    private static long stackAmount(Object stack) {
        Object n = call(stack, "getAmount", new Class<?>[0]);
        return n instanceof Long l ? l : 0L;
    }

    private static boolean isGasDevice(BlockEntity be) {
        ResourceLocation id = be == null ? null : ForgeRegistries.BLOCKS.getKey(be.getBlockState().getBlock());
        if (id == null) return false;
        String ns = id.getNamespace();
        if (!"mekanism".equals(ns) && !"mekanismgenerators".equals(ns)) return false;
        String path = id.getPath();
        return path.contains("chemical_tank") || path.contains("pressurized_tube")
                || path.equals("turbine_valve") || path.equals("rotary_condensentrator")
                || path.contains("evaporation") || path.contains("fusion_reactor")
                || path.contains("condenser");
    }

    private static List<BlockEntity> nearby(ServerLevel level, BlockPos centre, boolean gasDevices) {
        List<BlockEntity> out = new ArrayList<>();
        int radius = Math.max(1, PowderConfig.STEAM_DEVICE_RANGE.get());
        for (int dy = -radius; dy <= radius; dy++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    BlockPos p = centre.offset(dx, dy, dz);
                    if (p.equals(centre) || !level.hasChunkAt(p)) continue;
                    BlockEntity be = level.getBlockEntity(p);
                    if (be == null) continue;
                    if (gasDevices ? isGasDevice(be) : true) out.add(be);
                }
            }
        }
        return out;
    }

    /** Pushes blast pressure into a nearby existing Mekanism gas tank as water vapour (WTRV), then steam. */
    public static long addPressure(ServerLevel level, BlockPos pos, double pressure) {
        if (!MEKANISM || GAS_CAP == null || EXECUTE == null) return 0L;
        long amount = Math.max(0L, Math.round(pressure * PowderConfig.PRESSURE_TO_STEAM_RATIO.get()));
        if (amount <= 0L) return 0L;
        long inserted = insert(level, pos, gasProvider("WATER_VAPOR"), amount);
        if (inserted < amount) inserted += insert(level, pos, gasProvider("STEAM"), amount - inserted);
        if (inserted > 0L) enforceTurbineLimit(level, pos);
        return inserted;
    }

    private static long insert(ServerLevel level, BlockPos pos, Object provider, long amount) {
        Object stack = gasStack(provider, amount);
        if (stack == null) return 0L;
        try {
            Class<?> stackType = Class.forName("mekanism.api.chemical.ChemicalStack");
            Class<?> actionType = Class.forName("mekanism.api.Action");
            long left = amount;
            for (BlockEntity be : nearby(level, pos, true)) {
                for (Direction side : Direction.values()) {
                    Object h = handler(be, GAS_CAP, side);
                    if (h == null) continue;
                    int count = tanks(h);
                    for (int i = 0; i < count && left > 0; i++) {
                        Method insert = h.getClass().getMethod("insertChemical",
                                int.class, stackType, actionType);
                        Object remainder = insert.invoke(h, i, gasStack(provider, left), EXECUTE);
                        long remain = stackAmount(remainder);
                        left -= Math.max(0L, left - remain);
                    }
                }
                if (left <= 0) break;
            }
            return amount - left;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    /**
     * Sends the chamber's FE yield into adjacent existing buffers. The cap keeps one blast from ever
     * filling more than the configured fraction of a buffer, no matter how large the raw yield is.
     */
    public static long addEnergy(ServerLevel level, BlockPos pos, long yield) {
        return addEnergy(level, pos, yield, PowderConfig.BLAST_ENERGY_CAP_FRACTION.get().floatValue());
    }

    /** Same generic Forge-energy push with an explicit per-buffer cap, used by the heat chamber. */
    public static long addEnergy(ServerLevel level, BlockPos pos, long yield, float fraction) {
        if (yield <= 0) return 0L;
        long total = 0L;
        for (BlockEntity be : nearby(level, pos, false)) {
            for (Direction side : Direction.values()) {
                IEnergyStorage storage = be.getCapability(ForgeCapabilities.ENERGY, side).orElse(null);
                if (storage == null || storage.getMaxEnergyStored() <= 0) continue;
                int room = Math.min(storage.getMaxEnergyStored() - storage.getEnergyStored(),
                        Math.max(1, Math.round(storage.getMaxEnergyStored() * Math.max(0.0F, fraction))));
                room = Math.min(room, storage.receiveEnergy(room, true));
                if (room > 0) {
                    storage.receiveEnergy(room, false);
                    total += room;
                    if (total >= yield) return total;
                }
            }
        }
        return total;
    }

    /** One blast: pressure becomes water vapour/steam in a tank, yield becomes capped FE. */
    public static void blast(ServerLevel level, BlockPos pos, long energy, double pressure) {
        addPressure(level, pos, pressure);
        addEnergy(level, pos, energy);
    }

    /** Feed a nearby Thermal Evaporation Plant from fire/lava/Fusion Reactor heat. */
    public static void heat(ServerLevel level, BlockPos pos, boolean fusion) {
        if (!MEKANISM || HEAT_CAP == null) return;
        double joules = fusion ? PowderConfig.FUSION_HEAT_PER_EVENT.get() : PowderConfig.EVAPORATOR_HEAT_PER_EVENT.get();
        if (joules <= 0) return;
        for (BlockEntity be : nearby(level, pos, false)) {
            ResourceLocation id = ForgeRegistries.BLOCKS.getKey(be.getBlockState().getBlock());
            if (id == null) continue;
            String ns = id.getNamespace();
            boolean generators = "mekanismgenerators".equals(ns);
            if (!"mekanism".equals(ns) && !generators) continue;
            String path = id.getPath();
            boolean evaporator = "mekanism".equals(ns)
                    && (path.equals("thermal_evaporation_controller") || path.equals("thermal_evaporation_valve"));
            boolean fusionPort = generators
                    && (path.equals("fusion_reactor_port") || path.contains("fusion_reactor"));
            if (fusion ? !fusionPort : !evaporator) continue;
            Object heat = handler(be, HEAT_CAP, Direction.UP);
            if (heat != null) call(heat, "handleHeat", new Class<?>[]{double.class}, joules);
            if (evaporator) {
                IFluidHandler fluids = be.getCapability(ForgeCapabilities.FLUID_HANDLER, Direction.UP).orElse(null);
                if (fluids != null) fluids.fill(new FluidStack(Fluids.WATER, 1000), IFluidHandler.FluidAction.EXECUTE);
            }
        }
    }

    /** True when this device participates in the water/steam return side of the loop. */
    private static boolean isReturnDevice(BlockEntity be) {
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(be.getBlockState().getBlock());
        if (id == null) return false;
        String path = id.getPath();
        return path.contains("condenser") || path.contains("condensentrator")
                || path.contains("evaporation") || path.contains("tank") || path.contains("turbine");
    }

    private static boolean isSteamChemical(Object stack) {
        if (stack == null) return false;
        // Mekanism 10.4 names the chemical on the stack, not on a getChemical() accessor.
        Object name = call(stack, "getTypeRegistryName", new Class<?>[0]);
        if (name instanceof ResourceLocation id && "mekanism".equals(id.getNamespace())
                && ("steam".equals(id.getPath()) || "water_vapor".equals(id.getPath()))) return true;
        Object chem = call(stack, "getType", new Class<?>[0]);
        if (chem == null) chem = call(stack, "getRaw", new Class<?>[0]);
        if (chem == null) return false;
        for (String field : new String[]{"STEAM", "WATER_VAPOR"}) {
            Object provider = gasProvider(field);
            if (provider == null) continue;
            if (chem.equals(provider)) return true;
            Object gas = call(provider, "get", new Class<?>[0]);
            if (gas != null && chem.equals(gas)) return true;
        }
        return false;
    }

    private static Object enumConstant(Class<?> type, String name) {
        if (type == null || !type.isEnum()) return null;
        for (Object value : type.getEnumConstants()) {
            if (name.equals(((Enum<?>) value).name())) return value;
        }
        return null;
    }

    /**
     * Condenser side of the loop: steam in a nearby Mekanism gas device is extracted and fed back as
     * water into the condenser/evaporation plant's Forge fluid tank. Nothing is registered here.
     */
    public static long condense(ServerLevel level, BlockPos pos) {
        if (!MEKANISM || GAS_CAP == null || EXECUTE == null) return 0L;
        long returned = 0L;
        try {
            Class<?> chemicalType = Class.forName("mekanism.api.chemical.ChemicalStack");
            Class<?> actionType = Class.forName("mekanism.api.Action");
            for (BlockEntity be : nearby(level, pos, true)) {
                if (!isReturnDevice(be)) continue;
                for (Direction side : Direction.values()) {
                    Object h = handler(be, GAS_CAP, side);
                    if (h == null) continue;
                    int count = tanks(h);
                    for (int i = 0; i < count; i++) {
                        Object inside = call(h, "getChemicalInTank", new Class<?>[]{int.class}, i);
                        if (!isSteamChemical(inside)) continue;
                        long available = stackAmount(inside);
                        if (available <= 0L) continue;
                        // Mekanism 10.4 exposes extractChemical(int, long, Action); the stack-taking
                        // overload has a different arity and silently fails through reflection.
                        Object extracted = call(h, "extractChemical",
                                new Class<?>[]{int.class, long.class, actionType}, i, available, EXECUTE);
                        long moved = stackAmount(extracted);
                        if (moved <= 0L) continue;
                        long accepted = fillWater(level, be.getBlockPos(), moved);
                        returned += accepted;
                        if (accepted < moved) {
                            Object rest = gasStack(gasProvider("STEAM"), moved - accepted);
                            if (rest != null) call(h, "insertChemical",
                                    new Class<?>[]{int.class, chemicalType, actionType}, i, rest, EXECUTE);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Older/partial Mekanism builds simply skip the condenser return.
        }
        return returned;
    }

    private static long fillWater(ServerLevel level, BlockPos centre, long amount) {
        if (amount <= 0L) return 0L;
        int millibuckets = (int) Math.min(Integer.MAX_VALUE, amount);
        long left = amount;
        for (BlockEntity be : nearby(level, centre, false)) {
            if (!isReturnDevice(be)) continue;
            for (Direction side : Direction.values()) {
                IFluidHandler fluids = be.getCapability(ForgeCapabilities.FLUID_HANDLER, side).orElse(null);
                if (fluids == null) continue;
                int accepted = fluids.fill(new FluidStack(Fluids.WATER, millibuckets),
                        IFluidHandler.FluidAction.EXECUTE);
                if (accepted <= 0) continue;
                left -= accepted;
                millibuckets -= accepted;
                if (left <= 0 || millibuckets <= 0) return amount - left;
            }
        }
        return amount - left;
    }

    /**
     * Overpressure never explodes a turbine. The real turbine has no active flag, so we use its own
     * supported dump mode and close its gas intake from the outside — no registration, no block edits.
     */
    private static void stopTurbine(BlockEntity be, int hits) {
        CompoundTag data = be.getPersistentData();
        data.putBoolean("powdercraft_turbine_stopped", true);
        data.putInt("powdercraft_turbine_damage", hits);
        dumpTurbine(be);
        disableGasIntake(be);
        for (Class<?> type = be.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            try {
                java.lang.reflect.Method m = type.getDeclaredMethod("setActive", boolean.class);
                m.setAccessible(true);
                m.invoke(be, false);
                break;
            } catch (Throwable ignored) {
                // Turbine blocks do not carry an active state; durable work is done above.
            }
        }
        be.setChanged();
    }

    /** Tell the formed turbine to dump surplus steam through its own vent logic. */
    private static void dumpTurbine(BlockEntity be) {
        try {
            Object data = call(be, "getMultiblock", new Class<?>[0]);
            if (data == null) return;
            Class<?> gasMode = Class.forName("mekanism.common.tile.TileEntityChemicalTank$GasMode");
            Object dumping = enumConstant(gasMode, "DUMPING");
            if (dumping != null) call(data, "setDumpMode", new Class<?>[]{gasMode}, dumping);
        } catch (Throwable ignored) {
            // Older/partial builds keep the persistent damage flag even if dump mode is unavailable.
        }
    }

    /** Close every gas-facing side of the valve so a damaged turbine stops drawing new steam. */
    private static void disableGasIntake(BlockEntity be) {
        try {
            Object components = call(be, "getComponents", new Class<?>[0]);
            if (!(components instanceof Iterable<?> list)) return;
            Class<?> transmission = Class.forName("mekanism.common.lib.transmitter.TransmissionType");
            Class<?> dataType = Class.forName("mekanism.common.tile.component.config.DataType");
            Class<?> relativeSide = Class.forName("mekanism.api.RelativeSide");
            Object gas = enumConstant(transmission, "GAS");
            Object none = enumConstant(dataType, "NONE");
            Object facingObj = call(be, "getDirection", new Class<?>[0]);
            if (gas == null || none == null || !(facingObj instanceof Direction facing)) return;
            Method fromDirections = relativeSide.getMethod("fromDirections", Direction.class, Direction.class);
            Class<?> relativeArray = java.lang.reflect.Array.newInstance(relativeSide, 0).getClass();
            for (Object component : list) {
                if (component == null || !component.getClass().getName().contains("TileComponentConfig")) continue;
                Object info = call(component, "getConfig", new Class<?>[]{transmission}, gas);
                if (info == null) continue;
                for (Direction side : Direction.values()) {
                    Object sideValue = fromDirections.invoke(null, facing, side);
                    Object sides = java.lang.reflect.Array.newInstance(relativeSide, 1);
                    java.lang.reflect.Array.set(sides, 0, sideValue);
                    call(info, "setDataType", new Class<?>[]{dataType, relativeArray}, none, sides);
                    call(be, "invalidateCapability", new Class<?>[]{Capability.class, Direction.class}, GAS_CAP, side);
                }
            }
        } catch (Throwable ignored) {
            // Reflection is best-effort; the turbine is already vented and marked at this point.
        }
    }

    /**
     * Overpressure vents steam, forces the turbine's dump mode and closes its gas ports instead of
     * exploding it. This runs only after steam is inserted, not on every tick.
     */
    public static void enforceTurbineLimit(ServerLevel level, BlockPos pos) {
        if (!MEKANISM || GAS_CAP == null) return;
        double safe = PowderConfig.TURBINE_SAFE_FILL.get();
        int damage = Math.max(0, PowderConfig.TURBINE_OVERPRESSURE_DAMAGE.get());
        if (damage == 0) return;
        try {
            Class<?> stackType = Class.forName("mekanism.api.chemical.ChemicalStack");
            Class<?> actionType = Class.forName("mekanism.api.Action");
            for (BlockEntity be : nearby(level, pos, true)) {
                ResourceLocation id = ForgeRegistries.BLOCKS.getKey(be.getBlockState().getBlock());
                if (id == null || !"mekanismgenerators".equals(id.getNamespace())
                        || !id.getPath().equals("turbine_valve")) continue;
                for (Direction side : Direction.values()) {
                    Object h = handler(be, GAS_CAP, side);
                    if (h == null) continue;
                    int count = tanks(h);
                    for (int i = 0; i < count; i++) {
                        Object tank = call(h, "getChemicalInTank", new Class<?>[]{int.class}, i);
                        long amount = stackAmount(tank);
                        Object capacityObj = call(h, "getTankCapacity", new Class<?>[]{int.class}, i);
                        long capacity = capacityObj instanceof Long c ? c : 0L;
                        if (capacity <= 0 || amount <= (long) (capacity * safe)) continue;
                        long excess = amount - (long) (capacity * safe);
                        Method extract = h.getClass().getMethod("extractChemical",
                                int.class, long.class, actionType);
                        extract.invoke(h, i, excess, EXECUTE);
                        CompoundTag data = be.getPersistentData();
                        int hits = data.getInt("powdercraft_turbine_damage") + damage;
                        stopTurbine(be, hits);
                    }
                }
            }
        } catch (Throwable ignored) {
            // A partially different Mekanism build simply skips turbine enforcement.
        }
    }

    /** Exposed for reaction hooks that release fission energy into the steam loop. */
    public static void fissionEnergy(ServerLevel level, BlockPos pos, double joules) {
        heat(level, pos, true);
        addEnergy(level, pos, Math.max(0L, Math.round(joules)));
    }

    /** True when the given level has a usable steam destination nearby. */
    public static boolean hasSteamNetwork(Level level, BlockPos pos) {
        if (!MEKANISM || !(level instanceof ServerLevel server)) return false;
        for (BlockEntity be : nearby(server, pos, true)) {
            if (handler(be, GAS_CAP, Direction.UP) != null) return true;
        }
        return false;
    }
}
