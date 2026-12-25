package com.ryzen.pyonder.blockentity;

import com.ryzen.pyonder.PyonderMod;
import com.ryzen.pyonder.block.PowerGeneratorBlock;
import com.ryzen.pyonder.menu.MachineMenuAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.EnergyStorage;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemStackHandler;

public class PowerGeneratorBlockEntity extends BlockEntity implements MachineMenuAccess {
    public enum Tier {
        BASIC("basic", 100000, 40),
        ADVANCED("advanced", 500000, 160),
        ELITE("elite", 2000000, 640),
        ULTIMATE("ultimate", 16000000, 2560),
        QUANTUM("quantum", 128000000, 10240),
        INFINITE("infinite", Integer.MAX_VALUE, 1000000);
        private final String id;
        private final int capacity;
        private final int generationPerTick;
        Tier(String id, int capacity, int generationPerTick) {
            this.id = id;
            this.capacity = capacity;
            this.generationPerTick = generationPerTick;
        }
        public String id() { return id; }
        public int capacity() { return capacity; }
        public int generationPerTick() { return generationPerTick; }
    }

    private static final class Buffer extends EnergyStorage {
        Buffer(int capacity, int rate) { super(capacity, rate, rate); }
        @Override public int receiveEnergy(int amount, boolean simulate) { return 0; }
        @Override public boolean canReceive() { return false; }
        void generate(int amount) { energy = (int) Math.min((long) capacity, (long) energy + amount); }
        void load(int amount) { energy = Math.max(0, Math.min(amount, capacity)); }
    }

    private final ItemStackHandler fuel = new ItemStackHandler(1) {
        @Override public boolean isItemValid(int slot, ItemStack stack) { return stack.getBurnTime(RecipeType.SMELTING) > 0; }
        @Override protected void onContentsChanged(int slot) { setChanged(); }
    };
    private final Buffer energy;
    private int burnRemaining;
    private int burnDuration;

    private final ContainerData menuData = new ContainerData() {
        @Override public int get(int index) {
            return switch (index) {
                case 0 -> energy.getEnergyStored();
                case 1 -> burnRemaining;
                case 2 -> energy.getMaxEnergyStored();
                case 3 -> burnDuration;
                default -> 0;
            };
        }
        @Override public void set(int index, int value) { }
        @Override public int getCount() { return 4; }
    };

    public PowerGeneratorBlockEntity(BlockPos pos, BlockState state) {
        super(PyonderMod.GENERATOR_ENTITY.get(), pos, state);
        Tier tier = ((PowerGeneratorBlock) state.getBlock()).tier();
        this.energy = new Buffer(tier.capacity(), tier.generationPerTick());
    }

    public ItemStackHandler getItemHandler() { return fuel; }
    public EnergyStorage getEnergyStorage() { return energy; }
    @Override public BlockPos menuPosition() { return worldPosition; }
    @Override public IItemHandler menuItems() { return fuel; }
    @Override public ContainerData menuData() { return menuData; }
    @Override public Component getDisplayName() { return getBlockState().getBlock().getName(); }

    public static void serverTick(Level level, BlockPos pos, BlockState state, PowerGeneratorBlockEntity be) {
        be.burn(((PowerGeneratorBlock) state.getBlock()).tier().generationPerTick());
        be.push(level, pos);
    }

    private void burn(int rate) {
        if (energy.getEnergyStored() >= energy.getMaxEnergyStored()) return;
        if (burnRemaining <= 0) {
            ItemStack stack = fuel.getStackInSlot(0);
            int time = stack.getBurnTime(RecipeType.SMELTING);
            if (time <= 0) return;
            burnRemaining = time;
            burnDuration = time;
            ItemStack remainder = stack.getCraftingRemainingItem();
            ItemStack left = stack.copy();
            left.shrink(1);
            fuel.setStackInSlot(0, left.isEmpty() ? remainder : left);
        }
        energy.generate(rate);
        burnRemaining--;
        setChanged();
    }

    /** Entrega energia para as maquinas encostadas. */
    private void push(Level level, BlockPos pos) {
        for (Direction side : Direction.values()) {
            if (energy.getEnergyStored() <= 0) return;
            IEnergyStorage target = level.getCapability(Capabilities.EnergyStorage.BLOCK, pos.relative(side), side.getOpposite());
            if (target == null || !target.canReceive()) continue;
            int accepted = target.receiveEnergy(energy.extractEnergy(Integer.MAX_VALUE, true), false);
            if (accepted > 0) {
                energy.extractEnergy(accepted, false);
                setChanged();
            }
        }
    }

    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.put("Fuel", fuel.serializeNBT(registries));
        tag.putInt("Energy", energy.getEnergyStored());
        tag.putInt("BurnRemaining", burnRemaining);
        tag.putInt("BurnDuration", burnDuration);
    }

    @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        if (tag.contains("Fuel")) fuel.deserializeNBT(registries, tag.getCompound("Fuel"));
        energy.load(tag.getInt("Energy"));
        burnRemaining = Math.max(0, tag.getInt("BurnRemaining"));
        burnDuration = Math.max(0, tag.getInt("BurnDuration"));
    }
}
