package com.astranautics.content.ship;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

public final class ShipStructureScanner {
    public static final int DEFAULT_MAX_BLOCKS = 4096;
    public static final int DEFAULT_MAX_RADIUS = 64;

    public record ScanResult(ShipStructure structure, String error) {
        public boolean success() {
            return structure != null && error == null;
        }

        public static ScanResult ok(ShipStructure structure) {
            return new ScanResult(structure, null);
        }

        public static ScanResult fail(String error) {
            return new ScanResult(null, error);
        }
    }

    private ShipStructureScanner() {
    }

    /**
     * No-glue assembly mode (default): assembles the assembler itself and the attached support block.
     * The support block direction depends on how the assembler is placed (floor/wall).
     * This matches the base Create Aeronautics behavior where glue is required to include more blocks.
     */
    public static ScanResult scanAssemblerAndBelow(Level level, BlockPos assemblerPos) {
        return scanAssemblerAndAttachedBlock(level, assemblerPos, Direction.DOWN);
    }

    public static ScanResult scanAssemblerAndAttachedBlock(Level level, BlockPos assemblerPos, Direction supportDirection) {
        BlockState assemblerState = level.getBlockState(assemblerPos);
        if (!canAssemble(level, assemblerPos, assemblerState)) {
            return ScanResult.fail("no_blocks");
        }
        if (assemblerState.hasBlockEntity()) {
            return ScanResult.fail("block_entity_unsupported");
        }

        BlockPos supportPos = assemblerPos.relative(supportDirection);
        BlockState supportState = level.getBlockState(supportPos);
        if (!canAssemble(level, supportPos, supportState)) {
            return ScanResult.fail("no_support_block");
        }
        if (supportState.hasBlockEntity()) {
            return ScanResult.fail("block_entity_unsupported");
        }

        ShipStructure structure = new ShipStructure();
        structure.put(BlockPos.ZERO, assemblerState);
        structure.put(supportPos.subtract(assemblerPos), supportState);
        return ScanResult.ok(structure);
    }

    public static ScanResult scan(Level level, BlockPos assemblerPos) {
        return scan(level, assemblerPos, DEFAULT_MAX_BLOCKS, DEFAULT_MAX_RADIUS);
    }

    public static ScanResult scan(Level level, BlockPos assemblerPos, int maxBlocks, int maxRadius) {
        Set<BlockPos> visited = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        ShipStructure structure = new ShipStructure();

        queue.add(assemblerPos.immutable());
        visited.add(assemblerPos.immutable());

        while (!queue.isEmpty()) {
            BlockPos current = queue.poll();
            BlockState state = level.getBlockState(current);

            if (!canAssemble(level, current, state)) {
                continue;
            }
            if (state.hasBlockEntity()) {
                return ScanResult.fail("block_entity_unsupported");
            }

            BlockPos relative = current.subtract(assemblerPos);
            structure.put(relative, state);

            if (structure.size() > maxBlocks) {
                return ScanResult.fail("too_many_blocks");
            }

            for (Direction dir : Direction.values()) {
                BlockPos next = current.relative(dir);
                if (!visited.add(next)) {
                    continue;
                }
                if (isOutOfRange(assemblerPos, next, maxRadius)) {
                    continue;
                }
                BlockState nextState = level.getBlockState(next);
                if (canAssemble(level, next, nextState)) {
                    queue.add(next);
                }
            }
        }

        if (structure.isEmpty()) {
            return ScanResult.fail("no_blocks");
        }

        return ScanResult.ok(structure);
    }

    private static boolean isOutOfRange(BlockPos origin, BlockPos pos, int maxRadius) {
        return Math.abs(pos.getX() - origin.getX()) > maxRadius
                || Math.abs(pos.getY() - origin.getY()) > maxRadius
                || Math.abs(pos.getZ() - origin.getZ()) > maxRadius;
    }

    private static boolean canAssemble(Level level, BlockPos pos, BlockState state) {
        if (state.isAir()) {
            return false;
        }
        // Fluids (standalone fluid blocks) are not assembled.
        if (!state.getFluidState().isEmpty() && (state.getBlock() == Blocks.WATER || state.getBlock() == Blocks.LAVA)) {
            return false;
        }
        // Unbreakable/terrain-anchor blocks should not be pulled into ships.
        if (state.getDestroySpeed(level, pos) < 0.0F) {
            return false;
        }
        if (isTerrainBlock(state)) {
            return false;
        }
        return true;
    }

    private static boolean isTerrainBlock(BlockState state) {
        Block b = state.getBlock();
        return b == Blocks.BEDROCK
                || b == Blocks.DIRT
                || b == Blocks.GRASS_BLOCK
                || b == Blocks.DIRT_PATH
                || b == Blocks.COARSE_DIRT
                || b == Blocks.ROOTED_DIRT
                || b == Blocks.STONE
                || b == Blocks.DEEPSLATE
                || b == Blocks.GRANITE
                || b == Blocks.DIORITE
                || b == Blocks.ANDESITE
                || b == Blocks.TUFF
                || b == Blocks.SAND
                || b == Blocks.RED_SAND
                || b == Blocks.GRAVEL
                || b == Blocks.SANDSTONE
                || b == Blocks.RED_SANDSTONE
                || b == Blocks.NETHERRACK
                || b == Blocks.END_STONE
                || b == Blocks.OBSIDIAN
                || b == Blocks.CRYING_OBSIDIAN
                || b == Blocks.SNOW_BLOCK
                || b == Blocks.ICE
                || b == Blocks.PACKED_ICE
                || b == Blocks.BLUE_ICE
                || b == Blocks.CLAY;
    }
}
