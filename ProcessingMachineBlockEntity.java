package com.ryzen.pyonder.blockentity;

import com.ryzen.pyonder.PyonderMod;
import com.ryzen.pyonder.block.ProcessingMachineBlock;
import com.ryzen.pyonder.menu.MachineMenuAccess;
import com.ryzen.pyonder.recipe.ProcessingRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.EnergyStorage;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;
import net.neoforged.neoforge.items.ItemStackHandler;

public class ProcessingMachineBlockEntity extends BlockEntity implements MachineMenuAccess {
    private final ItemStackHandler items = new ItemStackHandler(2) {
        @Override public boolean isItemValid(int slot, ItemStack stack) { return slot == 0; }
        @Override protected void onContentsChanged(int slot) { setChanged(); }
    };

    /** O que canos e funis veem: nao podem puxar o item da entrada. */
    private final ItemStackHandler automation = new ItemStackHandler(2) {
        @Override public ItemStack getStackInSlot(int slot) { return items.getStackInSlot(slot); }
        @Override public void setStackInSlot(int slot, ItemStack stack) { items.setStackInSlot(slot, stack); }
        @Override public ItemStack insertItem(int slot, ItemStack stack, boolean sim) { return items.insertItem(slot, stack, sim); }
        @Override public ItemStack extractItem(int slot, int amount, boolean sim) {
            return slot == 0 ? ItemStack.EMPTY : items.extractItem(slot, amount, sim);
        }
        @Override public boolean isItemValid(int slot, ItemStack stack) { return items.isItemValid(slot, stack); }
        @Override public int getSlotLimit(int slot) { return items.getSlotLimit(slot); }
    };

    private static final class MachineEnergy extends EnergyStorage {
        MachineEnergy(int capacity, int maxReceive) { super(capacity, maxReceive, 0); }
        void consume(int amount) { energy = Math.max(0, energy - amount); }
        void load(int amount) { energy = Math.max(0, Math.min(amount, capacity)); }
    }

    private final MachineEnergy energy;
    private int progress;
    private int recipeDuration;

    private final ContainerData menuData = new ContainerData() {
        @Override public int get(int index) {
            return switch (index) {
                case 0 -> energy.getEnergyStored();
                case 1 -> progress;
                case 2 -> energy.getMaxEnergyStored();
                case 3 -> recipeDuration;
                default -> 0;
            };
        }
        @Override public void set(int index, int value) { }
        @Override public int getCount() { return 4; }
    };

    public ProcessingMachineBlockEntity(BlockPos pos, BlockState state) {
        super(PyonderMod.MACHINE_ENTITY.get(), pos, state);
        ProcessingMachineBlock.Tier tier = ((ProcessingMachineBlock) state.getBlock()).tier();
        this.energy = new MachineEnergy(tier.capacity(), tier.maxReceive());
    }

    public ItemStackHandler getItemHandler() { return automation; }
    public EnergyStorage getEnergyStorage() { return energy; }
    public int getProgress() { return progress; }
    @Override public BlockPos menuPosition() { return worldPosition; }
    @Override public IItemHandler menuItems() { return items; }
    @Override public ContainerData menuData() { return menuData; }
    @Override public Component getDisplayName() { return getBlockState().getBlock().getName(); }

    public static void serverTick(Level level, BlockPos pos, BlockState state, ProcessingMachineBlockEntity be) {
        be.process(level, (ProcessingMachineBlock) state.getBlock());
        if (level.getGameTime() % 8L == 0L) be.eject(level, pos);
    }

    /** Ejecao automatica da saida, como no Mekanism. */
    private void eject(Level level, BlockPos pos) {
        for (Direction side : Direction.values()) {
            ItemStack out = items.getStackInSlot(1);
            if (out.isEmpty()) return;
            IItemHandler target = level.getCapability(Capabilities.ItemHandler.BLOCK, pos.relative(side), side.getOpposite());
            if (target == null) continue;
            ItemStack rest = ItemHandlerHelper.insertItemStacked(target, out.copy(), false);
            if (rest.getCount() != out.getCount()) items.setStackInSlot(1, rest);
        }
    }

    private void process(Level level, ProcessingMachineBlock machine) {
        ItemStack input = items.getStackInSlot(0);
        if (input.isEmpty()) { reset(); return; }
        SingleRecipeInput recipeInput = new SingleRecipeInput(input);
        ProcessingRecipe recipe = level.getRecipeManager()
                .getRecipesFor(PyonderMod.PROCESSING_TYPE.get(), recipeInput, level).stream()
                .map(RecipeHolder::value)
                .filter(r -> r.machine() == machine.kind())
                .findFirst().orElse(null);
        if (recipe == null || input.getCount() < recipe.ingredientCount()) { reset(); return; }
        recipeDuration = recipe.duration();
        ItemStack result = recipe.assemble(recipeInput, level.registryAccess());
        ItemStack output = items.getStackInSlot(1);
        boolean fits = !result.isEmpty() && (output.isEmpty()
                || ItemStack.isSameItemSameComponents(output, result)
                && output.getCount() + result.getCount() <= output.getMaxStackSize());
        if (!fits) { reset(); return; }
        int cost = recipe.energy() * machine.tier().energyMultiplier();
        if (energy.getEnergyStored() < cost) return;
        energy.consume(cost);
        progress += machine.tier().speedMultiplier();
        if (progress >= recipe.duration()) {
            ItemStack left = input.copy();
            left.shrink(recipe.ingredientCount());
            items.setStackInSlot(0, left);
            ItemStack made = result.copy();
            made.grow(output.getCount());
            items.setStackInSlot(1, made);
            progress = 0;
        }
        setChanged();
    }

    private void reset() {
        if (progress != 0 || recipeDuration != 0) {
            progress = 0;
            recipeDuration = 0;
            setChanged();
        }
    }

    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.put("Items", items.serializeNBT(registries));
        tag.putInt("Energy", energy.getEnergyStored());
        tag.putInt("Progress", progress);
    }

    @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        if (tag.contains("Items")) items.deserializeNBT(registries, tag.getCompound("Items"));
        energy.load(tag.getInt("Energy"));
        progress = Math.max(0, tag.getInt("Progress"));
    }
}
