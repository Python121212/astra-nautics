package com.astranautics.content.ship;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.List;

public final class ShipPhysics {
    private static final double GRAVITY = 0.04;
    private static final double AIR_DRAG = 0.98;
    private static final double GROUND_FRICTION = 0.80;
    private static final double MAX_SPEED = 1.5;
    private static final double MIN_VELOCITY = 0.001;
    private static final double STEP = 0.2;
    private static final double ANGULAR_DAMPING = 0.90;
    private static final double MIN_ANGULAR_VELOCITY = 0.01;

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
        float pitch = ship.getShipRotPitch();
        float yaw = ship.getShipRotYaw();
        float roll = ship.getShipRotRoll();
        Vec3 center = structure.getCenterOfMass();

        boolean onGround = false;

        MoveResult xResult = moveAxis(level, hull, origin, center, pitch, yaw, roll, velocity.x, Axis.X);
        origin = xResult.origin;
        if (xResult.hit) {
            velocity = new Vec3(0.0, velocity.y, velocity.z);
        }

        MoveResult yResult = moveAxis(level, hull, origin, center, pitch, yaw, roll, velocity.y, Axis.Y);
        origin = yResult.origin;
        if (yResult.hit) {
            if (velocity.y < 0.0) {
                onGround = true;
            }
            velocity = new Vec3(velocity.x, 0.0, velocity.z);
        }

        MoveResult zResult = moveAxis(level, hull, origin, center, pitch, yaw, roll, velocity.z, Axis.Z);
        origin = zResult.origin;
        if (zResult.hit) {
            velocity = new Vec3(velocity.x, velocity.y, 0.0);
        }

        if (onGround) {
            velocity = new Vec3(velocity.x * GROUND_FRICTION, velocity.y, velocity.z * GROUND_FRICTION);
            if (Math.abs(velocity.x) < MIN_VELOCITY) velocity = new Vec3(0.0, velocity.y, velocity.z);
            if (Math.abs(velocity.z) < MIN_VELOCITY) velocity = new Vec3(velocity.x, velocity.y, 0.0);
        }

        // Angular integration (tipping/rolling).
        Vec3 angVel = ship.getAngularVelocity();
        angVel = angVel.scale(ANGULAR_DAMPING);
        if (Math.abs(angVel.x) < MIN_ANGULAR_VELOCITY) angVel = new Vec3(0.0D, angVel.y, angVel.z);
        if (Math.abs(angVel.y) < MIN_ANGULAR_VELOCITY) angVel = new Vec3(angVel.x, 0.0D, angVel.z);
        if (Math.abs(angVel.z) < MIN_ANGULAR_VELOCITY) angVel = new Vec3(angVel.x, angVel.y, 0.0D);

        float newPitch = pitch + (float) angVel.x;
        float newYaw = yaw + (float) angVel.y;
        float newRoll = roll + (float) angVel.z;

        // If rotation causes collision, revert rotation and damp angular velocity.
        if (collidesAt(level, hull, origin, center, newPitch, newYaw, newRoll)) {
            newPitch = pitch;
            newYaw = yaw;
            newRoll = roll;
            angVel = angVel.scale(-0.2D);
            if (Math.abs(angVel.x) < MIN_ANGULAR_VELOCITY) angVel = new Vec3(0.0D, angVel.y, angVel.z);
            if (Math.abs(angVel.y) < MIN_ANGULAR_VELOCITY) angVel = new Vec3(angVel.x, 0.0D, angVel.z);
            if (Math.abs(angVel.z) < MIN_ANGULAR_VELOCITY) angVel = new Vec3(angVel.x, angVel.y, 0.0D);
        }

        // Simple settling: if nearly still and on ground, ease rotation toward nearest 90 degrees.
        if (onGround && velocity.lengthSqr() < 0.0004D && angVel.lengthSqr() < 0.01D) {
            newPitch = approachAngle(newPitch);
            newRoll = approachAngle(newRoll);
            if (Math.abs(normalizeAngle(newPitch)) < 0.5F) newPitch = 0.0F;
            if (Math.abs(normalizeAngle(newRoll)) < 0.5F) newRoll = 0.0F;
            angVel = Vec3.ZERO;
        }

        ship.setOnGroundShip(onGround);
        ship.setDeltaMovement(velocity);
        ship.setPos(origin.x, origin.y, origin.z);
        ship.setShipRotPitch(newPitch);
        ship.setShipRotYaw(newYaw);
        ship.setShipRotRoll(newRoll);
        ship.setAngularVelocity(angVel);
    }

    private static MoveResult moveAxis(Level level, List<BlockPos> hull, Vec3 origin, Vec3 center,
                                       float pitch, float yaw, float roll,
                                       double amount, Axis axis) {
        if (Math.abs(amount) < 1.0E-7) {
            return new MoveResult(origin, false);
        }

        double remaining = amount;
        Vec3 current = origin;
        boolean hit = false;

        while (Math.abs(remaining) > 1.0E-7) {
            double step = Math.copySign(Math.min(Math.abs(remaining), STEP), amount);
            Vec3 next = offset(current, axis, step);

            if (collidesAt(level, hull, next, center, pitch, yaw, roll)) {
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
     * Block positions are rotated around the structure center of mass.
     */
    private static boolean collidesAt(Level level, List<BlockPos> hull, Vec3 origin, Vec3 center,
                                      float pitchDeg, float yawDeg, float rollDeg) {
        for (BlockPos rel : hull) {
            AABB blockBox = blockWorldAabb(origin, rel, center, pitchDeg, yawDeg, rollDeg);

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

    private static AABB blockWorldAabb(Vec3 origin, BlockPos rel, Vec3 center,
                                       float pitchDeg, float yawDeg, float rollDeg) {
        Vec3 local = new Vec3(rel.getX() + 0.5D, rel.getY() + 0.5D, rel.getZ() + 0.5D).subtract(center);
        Vec3 rotated = rotateLocal(local, pitchDeg, yawDeg, rollDeg);
        Vec3 worldCenter = origin.add(center).add(rotated);
        return new AABB(worldCenter.x - 0.5D, worldCenter.y - 0.5D, worldCenter.z - 0.5D,
                worldCenter.x + 0.5D, worldCenter.y + 0.5D, worldCenter.z + 0.5D);
    }

    private static Vec3 rotateLocal(Vec3 v, float pitchDeg, float yawDeg, float rollDeg) {
        double x = v.x;
        double y = v.y;
        double z = v.z;

        double yaw = Math.toRadians(yawDeg);
        double pitch = Math.toRadians(pitchDeg);
        double roll = Math.toRadians(rollDeg);

        // Yaw around Y
        double cosY = Math.cos(yaw);
        double sinY = Math.sin(yaw);
        double x1 = x * cosY + z * sinY;
        double z1 = -x * sinY + z * cosY;
        double y1 = y;

        // Pitch around X
        double cosP = Math.cos(pitch);
        double sinP = Math.sin(pitch);
        double y2 = y1 * cosP - z1 * sinP;
        double z2 = y1 * sinP + z1 * cosP;
        double x2 = x1;

        // Roll around Z
        double cosR = Math.cos(roll);
        double sinR = Math.sin(roll);
        double x3 = x2 * cosR - y2 * sinR;
        double y3 = x2 * sinR + y2 * cosR;
        double z3 = z2;

        return new Vec3(x3, y3, z3);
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

    private static float normalizeAngle(float angle) {
        float a = angle % 360.0F;
        if (a > 180.0F) a -= 360.0F;
        if (a < -180.0F) a += 360.0F;
        return a;
    }

    private static float approachAngle(float angle) {
        float normalized = normalizeAngle(angle);
        float target = Math.round(normalized / 90.0F) * 90.0F;
        float diff = target - normalized;
        if (Math.abs(diff) < 0.5F) {
            return target + (angle - normalized);
        }
        float step = Math.copySign(Math.min(2.0F, Math.abs(diff)), diff);
        return angle + step;
    }

    private enum Axis {
        X, Y, Z
    }

    private record MoveResult(Vec3 origin, boolean hit) {
    }
}
