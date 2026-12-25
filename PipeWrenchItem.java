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
