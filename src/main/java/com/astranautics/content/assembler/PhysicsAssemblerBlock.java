package com.astranautics.content.assembler;

import com.astranautics.AstraNautics;
import com.astranautics.content.ship.ShipEntity;
import com.astranautics.content.ship.ShipStructure;
import com.astranautics.content.ship.ShipStructureScanner;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public class PhysicsAssemblerBlock extends Block {
    public PhysicsAssemblerBlock(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player,
                                 InteractionHand hand, BlockHitResult hit) {
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (!(level instanceof ServerLevel serverLevel)) {
            return InteractionResult.CONSUME;
        }

        ShipStructureScanner.ScanResult result = ShipStructureScanner.scan(level, pos);
        if (!result.success()) {
            player.displayClientMessage(errorMessage(result.error()), true);
            return InteractionResult.CONSUME;
        }

        ShipStructure structure = result.structure();
        if (structure.size() < 2) {
            player.displayClientMessage(Component.translatable("message.astranautics.too_small"), true);
            return InteractionResult.CONSUME;
        }

        // Remove assembled blocks from the world before spawning the entity.
        // Flags: UPDATE_CLIENTS | UPDATE_KNOWN_SHAPE | UPDATE_SUPPRESS_DROPS
        for (BlockPos relative : structure.getBlocks().keySet()) {
            BlockPos worldPos = pos.offset(relative);
            level.setBlock(worldPos, Blocks.AIR.defaultBlockState(), 2 | 16 | 32);
        }

        ShipEntity ship = new ShipEntity(serverLevel, structure, Vec3.atLowerCornerOf(pos));
        serverLevel.addFreshEntity(ship);

        AstraNautics.LOGGER.info("[Astra Nautics] Assembled ship ({} blocks) at {} by {}.",
                structure.size(), pos, player.getGameProfile().getName());
        player.displayClientMessage(
                Component.translatable("message.astranautics.assembled", structure.size()), true);

        return InteractionResult.CONSUME;
    }

    private static Component errorMessage(String error) {
        if (error == null) {
            return Component.translatable("message.astranautics.assemble_failed");
        }
        return switch (error) {
            case "too_many_blocks" -> Component.translatable("message.astranautics.too_many_blocks");
            case "no_blocks" -> Component.translatable("message.astranautics.no_blocks");
            case "block_entity_unsupported" -> Component.translatable("message.astranautics.block_entity_unsupported");
            default -> Component.translatable("message.astranautics.assemble_failed");
        };
    }
}
