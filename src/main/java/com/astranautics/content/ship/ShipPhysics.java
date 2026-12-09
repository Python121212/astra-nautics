package com.astranautics.content.ship;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class ShipPhysics {
    private static final double GRAVITY = 0.04;
    private static final double AIR_DRAG = 0.98;
    private static final double GROUND_FRICTION = 0.80;
    private static final double MAX_SPEED = 1.5;
    private static final double MIN_VELOCITY = 0.001;
    private static final double STEP = 0.2;

    private ShipPhysics() {
    }

    public static void tick(ShipEntity ship) {
        ShipStructure structure = ship.getStructure();
        if (structure == null || structure.isEmpty()) {
            return;
        }

        Level level = ship.level();
        if (level.isClientSide) {
            return;
        }

        Vec3 velocity = ship.getDeltaMovement();

        // Apply gravity.
        velocity = velocity.add(0.0, -GRAVITY, 0.0);

        // Clamp speed.
        velocity = clamp(velocity, -MAX_SPEED, MAX_SPEED);

        // Air drag.
        velocity = new Vec3(velocity.x * AIR_DRAG, velocity.y * AIR_DRAG, velocity.z * AIR_DRAG);
        if (Math.abs(velocity.x) < MIN_VELOCITY) velocity = new Vec3(0.0, velocity.y, velocity.z);
        if (Math.abs(velocity.y) < MIN_VELOCITY) velocity = new Vec3(velocity.x, 0.0, velocity.z);
        if (Math.abs(velocity.z) < MIN_VELOCITY) velocity = new Vec3(velocity.x, velocity.y, 0.0);

        List<BlockPos> hull = structure.getHullBlocks();
        if (hull.isEmpty()) {
            hull = new ArrayList<>(structure.getBlocks().keySet());
        }

        Vec3 origin = ship.position();
        boolean onGround = false;

        MoveResult xResult = moveAxis(level, structure, hull, origin, velocity.x, Axis.X);
        origin = xResult.origin;
        if (xResult.hit) {
            velocity = new Vec3(0.0, velocity.y, velocity.z);
        }

        MoveResult yResult = moveAxis(level, structure, hull, origin, velocity.y, Axis.Y);
        origin = yResult.origin;
        if (yResult.hit) {
            if (velocity.y < 0.0) {
                onGround = true;
            }
            velocity = new Vec3(velocity.x, 0.0, velocity.z);
        }

        MoveResult zResult = moveAxis(level, structure, hull, origin, velocity.z, Axis.Z);
        origin = zResult.origin;
        if (zResult.hit) {
            velocity = new Vec3(velocity.x, velocity.y, 0.0);
        }

        if (onGround) {
            velocity = new Vec3(velocity.x * GROUND_FRICTION, velocity.y, velocity.z * GROUND_FRICTION);
            if (Math.abs(velocity.x) < MIN_VELOCITY) velocity = new Vec3(0.0, velocity.y, velocity.z);
            if (Math.abs(velocity.z) < MIN_VELOCITY) velocity = new Vec3(velocity.x, velocity.y, 0.0);
        }

        ship.setOnGroundShip(onGround);
        ship.setDeltaMovement(velocity);
        ship.setPos(origin.x, origin.y, origin.z);
    }

    private static MoveResult moveAxis(Level level, ShipStructure structure, List<BlockPos> hull,
                                       Vec3 origin, double amount, Axis axis) {
        if (Math.abs(amount) < 1.0E-7) {
            return new MoveResult(origin, false);
        }

        double remaining = amount;
        Vec3 current = origin;
        boolean hit = false;

        while (Math.abs(remaining) > 1.0E-7) {
            double step = Math.copySign(Math.min(Math.abs(remaining), STEP), amount);
            Vec3 next = offset(current, axis, step);

            if (collidesAt(level, hull, next)) {
                hit = true;
                break;
            }

            current = next;
            remaining -= step;
        }

        return new MoveResult(current, hit);
    }

    /**
     * Block-based collision check: treats every ship hull block as a full 1x1x1 collider.
     * This is intentionally per-block (voxel) collision, not point collision.
     */
    private static boolean collidesAt(Level level, List<BlockPos> hull, Vec3 origin) {
        for (BlockPos rel : hull) {
            AABB blockBox = blockWorldAabb(origin, rel);

            // Defensive: skip if far outside world bounds.
            if (blockBox.minY < level.getMinBuildHeight() - 1 || blockBox.maxY > level.getMaxBuildHeight() + 1) {
                return true;
            }

            if (!level.hasChunksAt(
                    BlockPos.containing(blockBox.minX, blockBox.minY, blockBox.minZ),
                    BlockPos.containing(blockBox.maxX, blockBox.maxY, blockBox.maxZ))) {
                // Treat unloaded chunks as solid to avoid falling into void / desync.
                return true;
            }

            if (collidesWithWorld(level, blockBox)) {
                return true;
            }
        }
        return false;
    }

    private static boolean collidesWithWorld(Level level, AABB box) {
        // Shrink slightly to avoid false positives on exact-touching faces.
        AABB query = box.deflate(1.0E-5);
        Iterable<VoxelShape> collisions = level.getBlockCollisions(null, query);
        for (VoxelShape shape : collisions) {
            if (!shape.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static AABB blockWorldAabb(Vec3 origin, BlockPos rel) {
        double x = origin.x + rel.getX();
        double y = origin.y + rel.getY();
        double z = origin.z + rel.getZ();
        return new AABB(x, y, z, x + 1.0, y + 1.0, z + 1.0);
    }

    private static Vec3 offset(Vec3 origin, Axis axis, double amount) {
        return switch (axis) {
            case X -> origin.add(amount, 0.0, 0.0);
            case Y -> origin.add(0.0, amount, 0.0);
            case Z -> origin.add(0.0, 0.0, amount);
        };
    }

    private static Vec3 clamp(Vec3 v, double min, double max) {
        return new Vec3(
                Math.max(min, Math.min(max, v.x)),
                Math.max(min, Math.min(max, v.y)),
                Math.max(min, Math.min(max, v.z))
        );
    }

    private static List<BlockPos> getHullBlocks(ShipStructure structure) {
        List<BlockPos> hull = new ArrayList<>();
        Map<BlockPos, ?> blocks = structure.getBlocks();
        for (BlockPos pos : blocks.keySet()) {
            for (Direction dir : Direction.values()) {
                if (!blocks.containsKey(pos.relative(dir))) {
                    hull.add(pos);
                    break;
                }
            }
        }
        return hull;
    }

    private enum Axis {
        X, Y, Z
    }

    private record MoveResult(Vec3 origin, boolean hit) {
    }
}
