package com.ryzen.pyonder.blockentity;

import com.ryzen.pyonder.PyonderMod;
import com.ryzen.pyonder.block.TransportPipeBlock;
import com.ryzen.pyonder.content.PipeUpgradeItem;
import com.ryzen.pyonder.menu.PyonderPipeMenu;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;
import net.neoforged.neoforge.items.ItemStackHandler;

public class TransportPipeBlockEntity extends BlockEntity implements MenuProvider {
    private static final int MAX_PIPES = 256;

    private final boolean[] allowed = {true, true, true, true, true, true};
    private final boolean[] pull = new boolean[6];
    private final ItemStackHandler upgradeItems = new ItemStackHandler(1) {
        @Override public boolean isItemValid(int slot, ItemStack stack) { return stack.getItem() instanceof PipeUpgradeItem; }
        @Override public int getSlotLimit(int slot) { return 1; }
        @Override protected void onContentsChanged(int slot) { setChanged(); }
    };

    private record End(TransportPipeBlockEntity pipe, BlockPos pos, Direction side, boolean pull) { }

    public TransportPipeBlockEntity(BlockPos pos, BlockState state) {
        super(PyonderMod.PIPE_ENTITY.get(), pos, state);
    }

    private TransportPipeBlock block() { return (TransportPipeBlock) getBlockState().getBlock(); }

    public static void serverTick(Level level, BlockPos pos, BlockState state, TransportPipeBlockEntity pipe) {
        if (level.getGameTime() % 8L != Math.floorMod(pos.asLong(), 8L)) return;
        TransportPipeBlock.Kind kind = pipe.block().kind();
        List<TransportPipeBlockEntity> pipes = new ArrayList<>();
        List<End> ends = new ArrayList<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> seen = new HashSet<>();
        queue.add(pos);
        seen.add(pos);
        while (!queue.isEmpty()) {
            BlockPos current = queue.removeFirst();
            if (!(level.getBlockEntity(current) instanceof TransportPipeBlockEntity member)) continue;
            // so o cano de menor posicao comanda a rede
            if (current.compareTo(pos) < 0) return;
            pipes.add(member);
            for (Direction side : Direction.values()) {
                BlockPos next = current.relative(side);
                if (!member.isConnectionAllowed(side) || !level.hasChunkAt(next)) continue;
                if (level.getBlockEntity(next) instanceof TransportPipeBlockEntity other) {
                    if (other.block().kind() == kind && other.isConnectionAllowed(side.getOpposite())
                            && seen.size() < MAX_PIPES && seen.add(next)) queue.add(next);
                } else {
                    ends.add(new End(member, next, side.getOpposite(), member.pull[side.ordinal()]));
                }
            }
        }
        switch (kind) {
            case ITEM -> moveItems(level, ends);
            case ENERGY -> moveEnergy(level, pipes, ends);
            case FLUID -> moveFluids(level, ends);
        }
    }

    private int rate(int base) {
        return (int) Math.min(Integer.MAX_VALUE, (long) base * upgradeMultiplier());
    }

    private static void moveItems(Level level, List<End> ends) {
        for (End from : ends) {
            if (!from.pull()) continue;
            IItemHandler source = level.getCapability(Capabilities.ItemHandler.BLOCK, from.pos(), from.side());
            if (source == null) continue;
            int budget = from.pipe().rate(from.pipe().block().tier().itemRate());
            for (int slot = 0; slot < source.getSlots() && budget > 0; slot++) {
                for (End to : ends) {
                    if (budget <= 0) break;
                    if (to.pull() || to.pos().equals(from.pos())) continue;
                    IItemHandler target = level.getCapability(Capabilities.ItemHandler.BLOCK, to.pos(), to.side());
                    if (target == null) continue;
                    ItemStack offer = source.extractItem(slot, budget, true);
                    if (offer.isEmpty()) break;
                    int fits = offer.getCount() - ItemHandlerHelper.insertItemStacked(target, offer, true).getCount();
                    if (fits <= 0) continue;
                    ItemStack taken = source.extractItem(slot, fits, false);
                    ItemStack rest = ItemHandlerHelper.insertItemStacked(target, taken, false);
                    if (!rest.isEmpty()) ItemHandlerHelper.insertItemStacked(source, rest, false);
                    budget -= taken.getCount() - rest.getCount();
                }
            }
        }
    }

    /** Energia sai de quem permite extrair (geradores) e vai para todos que aceitam. */
    private static void moveEnergy(Level level, List<TransportPipeBlockEntity> pipes, List<End> ends) {
        for (End from : ends) {
            IEnergyStorage source = level.getCapability(Capabilities.EnergyStorage.BLOCK, from.pos(), from.side());
            if (source == null || !source.canExtract()) continue;
            int rate = from.pipe().rate(from.pipe().block().tier().energyRate());
            long budget = rate * 8L;
            for (End to : ends) {
                if (to.pos().equals(from.pos())) continue;
                IEnergyStorage target = level.getCapability(Capabilities.EnergyStorage.BLOCK, to.pos(), to.side());
                // nao passa energia entre baterias, para nao ficar indo e voltando
                if (target == null || !target.canReceive() || target.canExtract()) continue;
                for (int i = 0; i < 8 && budget > 0; i++) {
                    int offer = source.extractEnergy((int) Math.min(budget, rate), true);
                    int taken = offer > 0 ? target.receiveEnergy(offer, false) : 0;
                    if (taken <= 0) break;
                    source.extractEnergy(taken, false);
                    budget -= taken;
                }
            }
        }
    }

    private static void moveFluids(Level level, List<End> ends) {
        for (End from : ends) {
            if (!from.pull()) continue;
            IFluidHandler source = level.getCapability(Capabilities.FluidHandler.BLOCK, from.pos(), from.side());
            if (source == null) continue;
            int rate = from.pipe().rate(from.pipe().block().tier().fluidRate());
            for (End to : ends) {
                if (to.pull() || to.pos().equals(from.pos())) continue;
                IFluidHandler target = level.getCapability(Capabilities.FluidHandler.BLOCK, to.pos(), to.side());
                if (target == null) continue;
                FluidStack offer = source.drain(rate, IFluidHandler.FluidAction.SIMULATE);
                if (offer.isEmpty()) break;
                int fits = target.fill(offer, IFluidHandler.FluidAction.SIMULATE);
                if (fits <= 0) continue;
                FluidStack taken = source.drain(fits, IFluidHandler.FluidAction.EXECUTE);
                target.fill(taken, IFluidHandler.FluidAction.EXECUTE);
                break;
            }
        }
    }

    public static boolean hasCapability(Level level, BlockPos pos, Direction side, TransportPipeBlock.Kind kind) {
        return switch (kind) {
            case ITEM -> level.getCapability(Capabilities.ItemHandler.BLOCK, pos, side) != null;
            case ENERGY -> level.getCapability(Capabilities.EnergyStorage.BLOCK, pos, side) != null;
            case FLUID -> level.getCapability(Capabilities.FluidHandler.BLOCK, pos, side) != null;
        };
    }

    public boolean togglePull(Direction side) {
        pull[side.ordinal()] = !pull[side.ordinal()];
        setChanged();
        return pull[side.ordinal()];
    }

    public boolean isConnectionAllowed(Direction side) {
        int i = TransportPipeBlock.CONNECTION_DIRECTIONS.indexOf(side);
        return i >= 0 && allowed[i];
    }

    public void toggleConnection(Direction side) {
        int i = TransportPipeBlock.CONNECTION_DIRECTIONS.indexOf(side);
        if (i < 0) return;
        allowed[i] = !allowed[i];
        setChanged();
        if (level != null && !level.isClientSide()) block().refreshConnections(level, worldPosition);
    }

    public ItemStackHandler upgradeItems() { return upgradeItems; }

    public int upgradeMultiplier() {
        return upgradeItems.getStackInSlot(0).getItem() instanceof PipeUpgradeItem u ? u.multiplier() : 1;
    }

    @Override public Component getDisplayName() { return Component.translatable("gui.pyonder.pipe.title"); }

    @Override public AbstractContainerMenu createMenu(int id, Inventory inventory, Player player) {
        return new PyonderPipeMenu(id, inventory, this, new ContainerData() {
            @Override public int get(int i) { return i >= 0 && i < 6 && allowed[i] ? 1 : 0; }
            @Override public void set(int i, int value) { if (i >= 0 && i < 6) allowed[i] = value != 0; }
            @Override public int getCount() { return 6; }
        });
    }

    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.put("upgrade_items", upgradeItems.serializeNBT(registries));
        int mask = 0;
        int pullMask = 0;
        for (int i = 0; i < 6; i++) {
            if (allowed[i]) mask |= 1 << i;
            if (pull[i]) pullMask |= 1 << i;
        }
        tag.putInt("connection_mask", mask);
        tag.putInt("pull_mask", pullMask);
    }

    @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        if (tag.contains("upgrade_items")) upgradeItems.deserializeNBT(registries, tag.getCompound("upgrade_items"));
        int mask = tag.contains("connection_mask") ? tag.getInt("connection_mask") : 63;
        int pullMask = tag.getInt("pull_mask");
        for (int i = 0; i < 6; i++) {
            allowed[i] = (mask & 1 << i) != 0;
            pull[i] = (pullMask & 1 << i) != 0;
        }
    }
}
