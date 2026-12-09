package com.astranautics.content.assembler;

import com.astranautics.AstraNautics;
import com.astranautics.content.ship.ShipEntity;
import com.astranautics.content.ship.ShipStructure;
import com.astranautics.content.ship.ShipStructureScanner;
import com.astranautics.registry.ModBlocks;
import com.astranautics.registry.ModMenuTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public class PhysicsAssemblerMenu extends AbstractContainerMenu {
    public static final int BUTTON_DISASSEMBLE = 0;
    public static final int BUTTON_ASSEMBLE = 1;

    public enum Mode {
        BLOCK,
        SHIP
    }

    private final Mode mode;
    private final BlockPos blockPos;
    private final int shipEntityId;
    private final boolean initiallyAssembled;

    // Client constructor (from network buffer)
    public PhysicsAssemblerMenu(int windowId, Inventory playerInv, FriendlyByteBuf buf) {
        super(ModMenuTypes.PHYSICS_ASSEMBLER.get(), windowId);
        this.mode = buf.readEnum(Mode.class);
        this.blockPos = buf.readBlockPos();
        this.shipEntityId = buf.readVarInt();
        this.initiallyAssembled = buf.readBoolean();
    }

    // Server constructor (world block)
    public PhysicsAssemblerMenu(int windowId, Inventory playerInv, BlockPos blockPos) {
        super(ModMenuTypes.PHYSICS_ASSEMBLER.get(), windowId);
        this.mode = Mode.BLOCK;
        this.blockPos = blockPos.immutable();
        this.shipEntityId = -1;
        this.initiallyAssembled = false;
    }

    // Server constructor (assembled ship)
    public PhysicsAssemblerMenu(int windowId, Inventory playerInv, int shipEntityId) {
        super(ModMenuTypes.PHYSICS_ASSEMBLER.get(), windowId);
        this.mode = Mode.SHIP;
        this.blockPos = BlockPos.ZERO;
        this.shipEntityId = shipEntityId;
        this.initiallyAssembled = true;
    }

    @Override
    public boolean clickMenuButton(Player player, int id) {
        if (player.level().isClientSide) {
            return true;
        }

        if (id == BUTTON_ASSEMBLE) {
            return assemble(player);
        }
        if (id == BUTTON_DISASSEMBLE) {
            return disassemble(player);
        }
        return false;
    }

    private boolean assemble(Player player) {
        if (this.mode != Mode.BLOCK) {
            return false;
        }

        Level level = player.level();
        if (!(level instanceof ServerLevel serverLevel)) {
            return false;
        }
        if (!level.isLoaded(this.blockPos)) {
            return false;
        }
        if (!level.getBlockState(this.blockPos).is(ModBlocks.PHYSICS_ASSEMBLER.get())) {
            return false;
        }

        // No-glue mode: assembler + block directly below.
        ShipStructureScanner.ScanResult result = ShipStructureScanner.scanAssemblerAndBelow(level, this.blockPos);
        if (!result.success()) {
            player.displayClientMessage(errorMessage(result.error()), true);
            return false;
        }

        ShipStructure structure = result.structure();
        if (structure.size() < 2) {
            player.displayClientMessage(Component.translatable("message.astranautics.too_small"), true);
            return false;
        }

        // Remove assembled blocks from the world before spawning the entity.
        // Flags: UPDATE_CLIENTS | UPDATE_KNOWN_SHAPE | UPDATE_SUPPRESS_DROPS
        for (BlockPos relative : structure.getBlocks().keySet()) {
            BlockPos worldPos = this.blockPos.offset(relative);
            level.setBlock(worldPos, Blocks.AIR.defaultBlockState(), 2 | 16 | 32);
        }

        ShipEntity ship = new ShipEntity(serverLevel, structure, Vec3.atLowerCornerOf(this.blockPos));
        serverLevel.addFreshEntity(ship);

        AstraNautics.LOGGER.info("[Astra Nautics] Assembled ship ({} blocks) at {} by {}.",
                structure.size(), this.blockPos, player.getGameProfile().getName());
        player.displayClientMessage(Component.translatable("message.astranautics.assembled", structure.size()), true);

        player.closeContainer();
        return true;
    }

    private boolean disassemble(Player player) {
        if (this.mode != Mode.SHIP) {
            return false;
        }

        Level level = player.level();
        if (level.isClientSide) {
            return false;
        }

        if (!(level.getEntity(this.shipEntityId) instanceof ShipEntity ship)) {
            player.displayClientMessage(Component.translatable("message.astranautics.ship_not_found"), true);
            return false;
        }

        if (ship.getDeltaMovement().lengthSqr() > 0.25D) {
            player.displayClientMessage(Component.translatable("message.astranautics.ship_moving"), true);
            return false;
        }

        ship.disassemble();
        player.closeContainer();
        return true;
    }

    private static Component errorMessage(String error) {
        if (error == null) {
            return Component.translatable("message.astranautics.assemble_failed");
        }
        return switch (error) {
            case "too_many_blocks" -> Component.translatable("message.astranautics.too_many_blocks");
            case "no_blocks" -> Component.translatable("message.astranautics.no_blocks");
            case "no_support_block" -> Component.translatable("message.astranautics.no_support_block");
            case "block_entity_unsupported" -> Component.translatable("message.astranautics.block_entity_unsupported");
            default -> Component.translatable("message.astranautics.assemble_failed");
        };
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        return ItemStack.EMPTY;
    }

    @Override
    public boolean stillValid(Player player) {
        if (this.mode == Mode.BLOCK) {
            if (!player.level().getBlockState(this.blockPos).is(ModBlocks.PHYSICS_ASSEMBLER.get())) {
                return false;
            }
            return player.distanceToSqr(
                    (double) this.blockPos.getX() + 0.5D,
                    (double) this.blockPos.getY() + 0.5D,
                    (double) this.blockPos.getZ() + 0.5D
            ) <= 64.0D;
        }

        if (!(player.level().getEntity(this.shipEntityId) instanceof ShipEntity ship) || !ship.isAlive()) {
            return false;
        }
        return player.distanceToSqr(ship) <= 256.0D;
    }

    public Mode getMode() {
        return this.mode;
    }

    public BlockPos getBlockPos() {
        return this.blockPos;
    }

    public int getShipEntityId() {
        return this.shipEntityId;
    }

    public boolean isInitiallyAssembled() {
        return this.initiallyAssembled;
    }
}
