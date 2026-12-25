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
