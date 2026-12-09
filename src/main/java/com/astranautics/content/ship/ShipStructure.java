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
    private transient double mass;
    private transient double invMass;
    private transient Vec3 inertia;
    private transient Vec3 invInertia;

    public void put(BlockPos relativePos, BlockState state) {
        blocks.put(relativePos.immutable(), state);
        invalidateCache();
    }

    private void invalidateCache() {
        hullCache = null;
        centerOfMass = null;
        mass = 0.0D;
        invMass = 0.0D;
        inertia = null;
        invInertia = null;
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
        ensurePhysicsProps();
        return centerOfMass;
    }

    public double getMass() {
        ensurePhysicsProps();
        return mass;
    }

    public double getInvMass() {
        ensurePhysicsProps();
        return invMass;
    }

    public Vec3 getInertia() {
        ensurePhysicsProps();
        return inertia;
    }

    public Vec3 getInvInertia() {
        ensurePhysicsProps();
        return invInertia;
    }

    private void ensurePhysicsProps() {
        if (centerOfMass != null && mass > 0.0D && inertia != null && invInertia != null) {
            return;
        }

        if (blocks.isEmpty()) {
            centerOfMass = Vec3.ZERO;
            mass = 1.0D;
            invMass = 1.0D;
            inertia = new Vec3(1.0D, 1.0D, 1.0D);
            invInertia = new Vec3(1.0D, 1.0D, 1.0D);
            return;
        }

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
        mass = n;
        invMass = 1.0D / mass;

        double ixx = 0.0D;
        double iyy = 0.0D;
        double izz = 0.0D;
        for (BlockPos pos : blocks.keySet()) {
            double dx = (pos.getX() + 0.5D) - centerOfMass.x;
            double dy = (pos.getY() + 0.5D) - centerOfMass.y;
            double dz = (pos.getZ() + 0.5D) - centerOfMass.z;
            // Unit cube (mass=1) inertia about center: 1/6 on each axis.
            ixx += (dy * dy + dz * dz) + (1.0D / 6.0D);
            iyy += (dx * dx + dz * dz) + (1.0D / 6.0D);
            izz += (dx * dx + dy * dy) + (1.0D / 6.0D);
        }

        ixx = Math.max(1.0D, ixx);
        iyy = Math.max(1.0D, iyy);
        izz = Math.max(1.0D, izz);
        inertia = new Vec3(ixx, iyy, izz);
        invInertia = new Vec3(1.0D / ixx, 1.0D / iyy, 1.0D / izz);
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
