package com.astranautics.client;

import com.astranautics.content.assembler.PhysicsAssemblerMenu;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;

public class PhysicsAssemblerScreen extends AbstractContainerScreen<PhysicsAssemblerMenu> {
    private float leverPos; // 0.0 = disassembled (bottom), 1.0 = assembled (top)
    private boolean draggingLever = false;
    private boolean actionSent = false;

    public PhysicsAssemblerScreen(PhysicsAssemblerMenu menu, Inventory playerInventory, Component title) {
        super(menu, playerInventory, title);
        this.imageWidth = 176;
        this.imageHeight = 140;
        this.leverPos = menu.isInitiallyAssembled() ? 1.0F : 0.0F;
    }

    @Override
    protected void init() {
        super.init();
        this.inventoryLabelY = 10000; // Hide default inventory label.
        this.titleLabelY = 8;
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        int x = this.leftPos;
        int y = this.topPos;
        int w = this.imageWidth;
        int h = this.imageHeight;

        // Panel background
        g.fill(x, y, x + w, y + h, 0xFF1E1E1E);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, 0xFF3A3A3A);
        g.fill(x + 2, y + 2, x + w - 2, y + h - 2, 0xFF2B2B2B);

        // Track
        int trackX = x + (w / 2) - 4;
        int trackTop = y + 44;
        int trackBottom = y + 104;
        g.fill(trackX, trackTop, trackX + 8, trackBottom, 0xFF111111);
        g.fill(trackX + 1, trackTop + 1, trackX + 7, trackBottom - 1, 0xFF555555);

        // Slot markers (top = assemble, bottom = disassemble)
        g.fill(trackX - 10, trackTop - 2, trackX + 18, trackTop + 2, 0xFF6AA84F);
        g.fill(trackX - 10, trackBottom - 2, trackX + 18, trackBottom + 2, 0xFFCC6666);

        // Handle
        int handleH = 14;
        int handleW = 28;
        int handleY = handleYForPos(trackTop, trackBottom, handleH, this.leverPos);
        int handleX = x + (w / 2) - (handleW / 2);
        int handleColor = this.draggingLever ? 0xFFE0C060 : 0xFFC8A84A;
        g.fill(handleX, handleY, handleX + handleW, handleY + handleH, 0xFF222222);
        g.fill(handleX + 1, handleY + 1, handleX + handleW - 1, handleY + handleH - 1, handleColor);

        // Status text
        Component status = this.leverPos > 0.5F
                ? Component.translatable("gui.astranautics.physics_assembler.state_assembled")
                : Component.translatable("gui.astranautics.physics_assembler.state_disassembled");
        int statusColor = this.leverPos > 0.5F ? 0xFF8FE38F : 0xFFE8A0A0;
        g.drawCenteredString(this.font, status, x + (w / 2), y + 116, statusColor);
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        g.drawCenteredString(this.font, this.title, this.imageWidth / 2, 8, 0xFFFFFF);

        Component assembleLabel = Component.translatable("gui.astranautics.physics_assembler.assemble");
        Component disassembleLabel = Component.translatable("gui.astranautics.physics_assembler.disassemble");
        g.drawCenteredString(this.font, assembleLabel, this.imageWidth / 2, 30, 0xFF9BE09B);
        g.drawCenteredString(this.font, disassembleLabel, this.imageWidth / 2, 106, 0xFFE2A0A0);

        Component hint = Component.translatable("gui.astranautics.physics_assembler.hint");
        g.drawCenteredString(this.font, hint, this.imageWidth / 2, 126, 0xFFB0B0B0);
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(guiGraphics);
        super.render(guiGraphics, mouseX, mouseY, partialTick);
        this.renderTooltip(guiGraphics, mouseX, mouseY);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && isOnHandle(mouseX, mouseY)) {
            this.draggingLever = true;
            return true;
        }

        if (button == 0 && isOnTrack(mouseX, mouseY)) {
            this.draggingLever = true;
            updateLeverFromMouse(mouseY);
            tryTriggerAction();
            return true;
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (this.draggingLever && button == 0) {
            updateLeverFromMouse(mouseY);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0 && this.draggingLever) {
            this.draggingLever = false;
            updateLeverFromMouse(mouseY);
            tryTriggerAction();
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    private void updateLeverFromMouse(double mouseY) {
        int trackTop = this.topPos + 44;
        int trackBottom = this.topPos + 104;
        int handleH = 14;
        int minY = trackTop;
        int maxY = trackBottom - handleH;
        if (maxY <= minY) {
            return;
        }
        double clamped = Mth.clamp(mouseY - (handleH / 2.0D), minY, maxY);
        // 0 = bottom, 1 = top
        this.leverPos = 1.0F - (float) ((clamped - minY) / (double) (maxY - minY));
        this.leverPos = Mth.clamp(this.leverPos, 0.0F, 1.0F);
    }

    private void tryTriggerAction() {
        if (this.actionSent) {
            return;
        }
        Minecraft mc = this.minecraft;
        if (mc == null || mc.gameMode == null) {
            return;
        }

        if (this.menu.getMode() == PhysicsAssemblerMenu.Mode.BLOCK && this.leverPos >= 0.85F) {
            this.actionSent = true;
            mc.gameMode.handleInventoryButtonClick(this.menu.containerId, PhysicsAssemblerMenu.BUTTON_ASSEMBLE);
        } else if (this.menu.getMode() == PhysicsAssemblerMenu.Mode.SHIP && this.leverPos <= 0.15F) {
            this.actionSent = true;
            mc.gameMode.handleInventoryButtonClick(this.menu.containerId, PhysicsAssemblerMenu.BUTTON_DISASSEMBLE);
        }
    }

    private boolean isOnHandle(double mouseX, double mouseY) {
        int trackTop = this.topPos + 44;
        int trackBottom = this.topPos + 104;
        int handleH = 14;
        int handleW = 28;
        int handleY = handleYForPos(trackTop, trackBottom, handleH, this.leverPos);
        int handleX = this.leftPos + (this.imageWidth / 2) - (handleW / 2);
        return mouseX >= handleX && mouseX < handleX + handleW && mouseY >= handleY && mouseY < handleY + handleH;
    }

    private boolean isOnTrack(double mouseX, double mouseY) {
        int trackX = this.leftPos + (this.imageWidth / 2) - 16;
        int trackTop = this.topPos + 40;
        int trackBottom = this.topPos + 112;
        return mouseX >= trackX && mouseX < trackX + 32 && mouseY >= trackTop && mouseY < trackBottom;
    }

    private static int handleYForPos(int trackTop, int trackBottom, int handleH, float leverPos) {
        int minY = trackTop;
        int maxY = trackBottom - handleH;
        float t = 1.0F - Mth.clamp(leverPos, 0.0F, 1.0F); // 0 at top, 1 at bottom
        return minY + Math.round((maxY - minY) * t);
    }
}
