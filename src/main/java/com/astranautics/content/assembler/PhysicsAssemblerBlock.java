package com.astranautics.content.assembler;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraftforge.network.NetworkHooks;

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

        if (player instanceof ServerPlayer serverPlayer) {
            NetworkHooks.openScreen(serverPlayer,
                    new SimpleMenuProvider(
                            (windowId, inv, p) -> new PhysicsAssemblerMenu(windowId, inv, pos),
                            Component.translatable("gui.astranautics.physics_assembler")),
                    buf -> {
                        buf.writeEnum(PhysicsAssemblerMenu.Mode.BLOCK);
                        buf.writeBlockPos(pos);
                        buf.writeVarInt(-1);
                        buf.writeBoolean(false);
                    });
        }

        return InteractionResult.CONSUME;
    }
}
