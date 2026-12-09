package com.astranautics.content.ship;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ShipStructure {
    private final Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
    private transient List<BlockPos> hullCache;
    private transient Vec3 centerOfMass;

    public void put(BlockPos relativePos, BlockState state) {
        blocks.put(relativePos.immutable(), state);
        hullCache = null;
        centerOfMass = null;
    }

    public BlockState get(BlockPos relativePos) {
        return blocks.get(relativePos);
    }

    public Map<BlockPos, BlockState> getBlocks() {
        return Collections.unmodifiableMap(blocks);
    }

    public boolean contains(BlockPos relativePos) {
        return blocks.containsKey(relativePos);
    }

    public int size() {
        return blocks.size();
    }

    public boolean isEmpty() {
        return blocks.isEmpty();
    }

    public Vec3 getCenterOfMass() {
        if (centerOfMass == null) {
            if (blocks.isEmpty()) {
                centerOfMass = Vec3.ZERO;
            } else {
                double sx = 0.0D;
                double sy = 0.0D;
                double sz = 0.0D;
                for (BlockPos pos : blocks.keySet()) {
                    sx += pos.getX() + 0.5D;
                    sy += pos.getY() + 0.5D;
                    sz += pos.getZ() + 0.5D;
                }
                double n = blocks.size();
                centerOfMass = new Vec3(sx / n, sy / n, sz / n);
            }
        }
        return centerOfMass;
    }

    /**
     * Returns the subset of blocks that have at least one exposed face.
     * Used for block-based collision checks (each block is treated as a collider).
     */
    public List<BlockPos> getHullBlocks() {
        if (hullCache == null) {
            List<BlockPos> hull = new ArrayList<>();
            for (BlockPos pos : blocks.keySet()) {
                for (Direction dir : Direction.values()) {
                    if (!blocks.containsKey(pos.relative(dir))) {
                        hull.add(pos);
                        break;
                    }
                }
            }
            hullCache = Collections.unmodifiableList(hull);
        }
        return hullCache;
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        ListTag list = new ListTag();
        for (Map.Entry<BlockPos, BlockState> entry : blocks.entrySet()) {
            CompoundTag b = new CompoundTag();
            b.putLong("pos", entry.getKey().asLong());
            b.put("state", NbtUtils.writeBlockState(entry.getValue()));
            list.add(b);
        }
        tag.put("blocks", list);
        return tag;
    }

    public static ShipStructure load(CompoundTag tag) {
        ShipStructure structure = new ShipStructure();
        ListTag list = tag.getList("blocks", 10); // 10 = CompoundTag
        for (int i = 0; i < list.size(); i++) {
            CompoundTag b = list.getCompound(i);
            BlockPos pos = BlockPos.of(b.getLong("pos"));
            BlockState state = NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), b.getCompound("state"));
            if (state.isAir()) {
                continue;
            }
            structure.put(pos, state);
        }
        return structure;
    }
}
