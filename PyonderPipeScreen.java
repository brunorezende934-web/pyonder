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
