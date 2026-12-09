package com.astranautics.content.assembler;

import com.astranautics.AstraNautics;
import com.astranautics.content.ship.ShipEntity;
import com.astranautics.content.ship.ShipStructure;
import com.astranautics.content.ship.ShipStructureScanner;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.network.NetworkHooks;

public class PhysicsAssemblerBlock extends Block {
    public static final EnumProperty<AttachFace> FACE = BlockStateProperties.ATTACH_FACE;
    public static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;

    private static final VoxelShape FLOOR_SHAPE = Shapes.or(
            Block.box(0, 0, 0, 16, 2, 16),
            Block.box(1, 2, 1, 15, 12, 15),
            Block.box(6, 12, 5, 10, 16, 11)
    );

    private static final VoxelShape NORTH_WALL_SHAPE = Shapes.or(
            Block.box(0, 0, 14, 16, 16, 16),
            Block.box(1, 1, 4, 15, 15, 14),
            Block.box(6, 5, 0, 10, 10, 4)
    );

    private static final VoxelShape SOUTH_WALL_SHAPE = Shapes.or(
            Block.box(0, 0, 0, 16, 16, 2),
            Block.box(1, 1, 2, 15, 15, 12),
            Block.box(6, 5, 12, 10, 10, 16)
    );

    private static final VoxelShape WEST_WALL_SHAPE = Shapes.or(
            Block.box(14, 0, 0, 16, 16, 16),
            Block.box(4, 1, 1, 14, 15, 15),
            Block.box(0, 5, 6, 4, 10, 10)
    );

    private static final VoxelShape EAST_WALL_SHAPE = Shapes.or(
            Block.box(0, 0, 0, 2, 16, 16),
            Block.box(2, 1, 1, 12, 15, 15),
            Block.box(12, 5, 6, 16, 10, 10)
    );

    public PhysicsAssemblerBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any()
                .setValue(FACE, AttachFace.FLOOR)
                .setValue(FACING, Direction.NORTH));
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return switch (state.getValue(FACE)) {
            case FLOOR -> FLOOR_SHAPE;
            case WALL -> switch (state.getValue(FACING)) {
                case NORTH -> NORTH_WALL_SHAPE;
                case SOUTH -> SOUTH_WALL_SHAPE;
                case WEST -> WEST_WALL_SHAPE;
                case EAST -> EAST_WALL_SHAPE;
                default -> FLOOR_SHAPE;
            };
            default -> FLOOR_SHAPE; // Ceiling is not supported, but keep a safe fallback.
        };
    }

    @Override
    public VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return getShape(state, level, pos, context);
    }

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player,
                                 InteractionHand hand, BlockHitResult hit) {
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }

        if (player instanceof ServerPlayer serverPlayer) {
            openAssemblerGui(serverPlayer, pos);
        }

        return InteractionResult.CONSUME;
    }

    @Override
    public void attack(BlockState state, Level level, BlockPos pos, Player player) {
        if (level.isClientSide) {
            return;
        }
        // Sneak-hit keeps normal breaking behavior; normal hit triggers assembly.
        if (player.isShiftKeyDown()) {
            return;
        }
        tryAssemble(level, pos, player);
    }

    public static void openAssemblerGui(ServerPlayer serverPlayer, BlockPos pos) {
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

    public static boolean tryAssemble(Level level, BlockPos pos, Player player) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return false;
        }

        ShipStructureScanner.ScanResult result = ShipStructureScanner.scanAssemblerAndBelow(level, pos);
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
            BlockPos worldPos = pos.offset(relative);
            level.setBlock(worldPos, Blocks.AIR.defaultBlockState(), 2 | 16 | 32);
        }

        ShipEntity ship = new ShipEntity(serverLevel, structure, Vec3.atLowerCornerOf(pos));
        serverLevel.addFreshEntity(ship);

        AstraNautics.LOGGER.info("[Astra Nautics] Assembled ship ({} blocks) at {} by {}.",
                structure.size(), pos, player.getGameProfile().getName());
        player.displayClientMessage(Component.translatable("message.astranautics.assembled", structure.size()), true);
        return true;
    }

    public static Component errorMessage(String error) {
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
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        for (Direction direction : context.getNearestLookingDirections()) {
            BlockState blockstate;
            if (direction.getAxis() == Direction.Axis.Y) {
                if (direction == Direction.UP) {
                    // Ceiling placement is not supported.
                    continue;
                }
                blockstate = this.defaultBlockState()
                        .setValue(FACE, AttachFace.FLOOR)
                        .setValue(FACING, context.getHorizontalDirection());
            } else {
                blockstate = this.defaultBlockState()
                        .setValue(FACE, AttachFace.WALL)
                        .setValue(FACING, direction.getOpposite());
            }

            if (blockstate.canSurvive(context.getLevel(), context.getClickedPos())) {
                return blockstate;
            }
        }
        return null;
    }

    @Override
    public boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
        return canAttach(level, pos, getConnectedDirection(state).getOpposite());
    }

    public static boolean canAttach(LevelReader reader, BlockPos pos, Direction direction) {
        BlockPos supportPos = pos.relative(direction);
        return reader.getBlockState(supportPos).isFaceSturdy(reader, supportPos, direction.getOpposite());
    }

    protected static Direction getConnectedDirection(BlockState state) {
        return switch (state.getValue(FACE)) {
            case CEILING -> Direction.DOWN;
            case FLOOR -> Direction.UP;
            case WALL -> state.getValue(FACING);
        };
    }

    @Override
    public BlockState updateShape(BlockState state, Direction direction, BlockState neighborState,
                                  LevelAccessor level, BlockPos pos, BlockPos neighborPos) {
        return getConnectedDirection(state).getOpposite() == direction && !state.canSurvive(level, pos)
                ? Blocks.AIR.defaultBlockState()
                : super.updateShape(state, direction, neighborState, level, pos, neighborPos);
    }

    @Override
    public BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    public BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(FACING)));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACE, FACING);
    }
}
