
plugins {
    id 'java-library'
    id 'net.neoforged.moddev' version '2.0.151'
}
version = '1.1.0'
group = 'com.ryzen.pyonder'
base { archivesName = 'pyonder' }
java.toolchain.languageVersion = JavaLanguageVersion.of(21)
neoForge { version = '21.1.268' }

def original = file('libs/pyonder-base.jar')
dependencies { compileOnly files(original) }

tasks.withType(JavaCompile).configureEach { options.encoding = 'UTF-8' }

// Junta as classes novas com o resto do mod original
jar {
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(zipTree(original)) {
        exclude 'META-INF/MANIFEST.MF'
        ['ProcessingMachineBlockEntity', 'PowerGeneratorBlockEntity', 'TransportPipeBlockEntity',
         'PyonderPipeScreen', 'PipeWrenchItem'].each { n ->
            exclude "**/${n}.class", "**/${n}\$*.class"
        }
    }
}

pluginManagement {
    repositories { gradlePluginPortal() }
}
rootProject.name = 'pyonder'

name: Compilar Pyonder
on: [push, workflow_dispatch]
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: 21
      - uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: 9.2.1
      - run: gradle build --stacktrace
      - uses: actions/upload-artifact@v4
        with:
          name: pyonder-mod
          path: build/libs/*.jar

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

package com.ryzen.pyonder.event;

import com.ryzen.pyonder.blockentity.PowerGeneratorBlockEntity;
import com.ryzen.pyonder.blockentity.ProcessingMachineBlockEntity;
import com.ryzen.pyonder.blockentity.TransportPipeBlockEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemStackHandler;

/** Solta o que esta dentro do bloco quando um jogador o quebra. */
@EventBusSubscriber(modid = "pyonder")
public class DropContents {
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onBreak(BlockEvent.BreakEvent event) {
        if (!(event.getLevel() instanceof Level level) || level.isClientSide()) return;
        BlockEntity be = level.getBlockEntity(event.getPos());
        IItemHandler items = null;
        if (be instanceof ProcessingMachineBlockEntity m) items = m.menuItems();
        else if (be instanceof PowerGeneratorBlockEntity g) items = g.getItemHandler();
        else if (be instanceof TransportPipeBlockEntity p) items = p.upgradeItems();
        if (!(items instanceof ItemStackHandler handler)) return;
        for (int i = 0; i < handler.getSlots(); i++) {
            Block.popResource(level, event.getPos(), handler.getStackInSlot(i).copy());
            handler.setStackInSlot(i, net.minecraft.world.item.ItemStack.EMPTY);
        }
    }
}

package com.ryzen.pyonder.content;

import com.ryzen.pyonder.blockentity.TransportPipeBlockEntity;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;

public class PipeWrenchItem extends Item {
    public PipeWrenchItem() {
        super(new Item.Properties().stacksTo(1));
    }

    @Override public InteractionResult useOn(UseOnContext context) {
        if (!(context.getLevel().getBlockEntity(context.getClickedPos()) instanceof TransportPipeBlockEntity pipe)) {
            return InteractionResult.PASS;
        }
        Player player = context.getPlayer();
        if (!context.getLevel().isClientSide() && player != null) {
            if (player.isShiftKeyDown()) {
                Direction side = context.getClickedFace();
                boolean pulling = pipe.togglePull(side);
                player.displayClientMessage(Component.literal("Lado " + side.getName() + ": " + (pulling ? "PUXAR" : "enviar")), true);
            } else {
                player.openMenu(pipe, context.getClickedPos());
            }
        }
        return InteractionResult.sidedSuccess(context.getLevel().isClientSide());
    }
}

package com.ryzen.pyonder.client;

import com.ryzen.pyonder.block.TransportPipeBlock;
import com.ryzen.pyonder.menu.PyonderPipeMenu;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

public class PyonderPipeScreen extends AbstractContainerScreen<PyonderPipeMenu> {
    private final List<Button> buttons = new ArrayList<>();
    // norte, sul, oeste, leste, cima, baixo
    private static final int[][] POS = {{72, 41}, {72, 69}, {46, 55}, {98, 55}, {130, 41}, {130, 69}};

    public PyonderPipeScreen(PyonderPipeMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = 176;
        this.imageHeight = 222;
        this.inventoryLabelY = 128;
    }

    @Override protected void init() {
        super.init();
        buttons.clear();
        for (int i = 0; i < 6; i++) {
            int id = i;
            buttons.add(addRenderableWidget(Button.builder(Component.empty(),
                    b -> minecraft.gameMode.handleInventoryButtonClick(menu.containerId, id))
                    .bounds(leftPos + POS[i][0], topPos + POS[i][1], 24, 20).build()));
        }
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        for (int i = 0; i < buttons.size(); i++) {
            Direction d = TransportPipeBlock.CONNECTION_DIRECTIONS.get(i);
            String name = Component.translatable("gui.pyonder.pipe.direction." + d.getName()).getString();
            buttons.get(i).setMessage(Component.literal(name + (menu.connectionAllowed(d) ? "+" : "-")));
        }
        super.render(graphics, mouseX, mouseY, partialTick);
        renderTooltip(graphics, mouseX, mouseY);
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        int left = this.leftPos;
        int top = this.topPos;
        graphics.fill(left, top, left + this.imageWidth, top + this.imageHeight, -15265505);
        graphics.fill(left + 4, top + 4, left + this.imageWidth - 4, top + 23, -13622723);
        graphics.fill(left + 7, top + 26, left + this.imageWidth - 7, top + 94, -14411216);
        graphics.fill(left + 7, top + 97, left + this.imageWidth - 7, top + 128, -14411216);
        graphics.fill(left + 7, top + 132, left + this.imageWidth - 7, top + this.imageHeight - 4, -13950920);
        graphics.fill(left + 79, top + 103, left + 97, top + 121, -15594215);
        graphics.fill(left + 80, top + 104, left + 96, top + 120, -11978921);
        graphics.fill(left + 8, top + 24, left + this.imageWidth - 8, top + 25, -8826458);
    }
    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(this.font, this.title, 8, 8, -1379595, false);
        graphics.drawString(this.font, Component.translatable("gui.pyonder.pipe.connections"), 10, 30, -2569752, false);
        graphics.drawString(this.font, Component.translatable("gui.pyonder.pipe.upgrade"), 10, 108, -2569752, false);
        graphics.drawString(this.font, Component.translatable("gui.pyonder.pipe.multiplier", new Object[]{this.menu.upgradeMultiplier()}), 104, 108, -1379595, false);
        graphics.drawString(this.font, this.playerInventoryTitle, 8, this.inventoryLabelY, -2563611, false);
    }
}
