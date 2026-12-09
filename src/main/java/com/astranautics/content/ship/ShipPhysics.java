package com.astranautics.content.ship;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.List;

public final class ShipPhysics {
    private static final double GRAVITY = 0.04D;
    private static final double LINEAR_DRAG = 0.985D;
    private static final double GROUND_FRICTION = 0.82D;
    private static final double ANGULAR_DAMPING = 0.92D;
    private static final double MAX_SPEED = 1.5D;
    private static final double MAX_ANGULAR_SPEED = 12.0D; // degrees/tick
    private static final double MIN_VELOCITY = 0.001D;
    private static final double MIN_ANGULAR_VELOCITY = 0.01D;
    private static final double STEP = 0.2D;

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
        Vec3 angularVelocity = ship.getAngularVelocity(); // degrees/tick (pitch, yaw, roll)

        // Apply gravity.
        velocity = velocity.add(0.0D, -GRAVITY, 0.0D);

        // Clamp speeds.
        velocity = clamp(velocity, -MAX_SPEED, MAX_SPEED);
        angularVelocity = clamp(angularVelocity, -MAX_ANGULAR_SPEED, MAX_ANGULAR_SPEED);

        // Drag.
        velocity = new Vec3(velocity.x * LINEAR_DRAG, velocity.y * LINEAR_DRAG, velocity.z * LINEAR_DRAG);
        angularVelocity = angularVelocity.scale(ANGULAR_DAMPING);

        velocity = zeroSmall(velocity, MIN_VELOCITY);
        angularVelocity = zeroSmall(angularVelocity, MIN_ANGULAR_VELOCITY);

        List<BlockPos> hull = structure.getHullBlocks();
        if (hull.isEmpty()) {
            hull = new ArrayList<>(structure.getBlocks().keySet());
        }

        Vec3 origin = ship.position();
        float pitch = ship.getShipRotPitch();
        float yaw = ship.getShipRotYaw();
        float roll = ship.getShipRotRoll();
        Vec3 comLocal = structure.getCenterOfMass();
        Vec3 inertia = structure.getInertia();

        boolean onGround = false;
        int solverIterations = 2;

        // Linear movement with per-block collision response.
        for (int i = 0; i < solverIterations; i++) {
            MoveResult xResult = moveAxis(level, structure, hull, origin, comLocal, pitch, yaw, roll, velocity.x, Axis.X);
            origin = xResult.origin;
            if (xResult.hit) {
                velocity = new Vec3(0.0D, velocity.y, velocity.z);
                angularVelocity = dampAngularOnLinearHit(angularVelocity, Axis.X);
            }

            MoveResult yResult = moveAxis(level, structure, hull, origin, comLocal, pitch, yaw, roll, velocity.y, Axis.Y);
            origin = yResult.origin;
            if (yResult.hit) {
                if (velocity.y < 0.0D) {
                    onGround = true;
                    // Ground support creates tipping torque when COM is off support.
                    angularVelocity = applySupportTorque(level, structure, hull, origin, comLocal, pitch, yaw, roll, velocity, angularVelocity, inertia);
                    velocity = new Vec3(velocity.x * GROUND_FRICTION, 0.0D, velocity.z * GROUND_FRICTION);
                } else {
                    velocity = new Vec3(velocity.x, 0.0D, velocity.z);
                }
            }

            MoveResult zResult = moveAxis(level, structure, hull, origin, comLocal, pitch, yaw, roll, velocity.z, Axis.Z);
            origin = zResult.origin;
            if (zResult.hit) {
                velocity = new Vec3(velocity.x, velocity.y, 0.0D);
                angularVelocity = dampAngularOnLinearHit(angularVelocity, Axis.Z);
            }
        }

        // Angular integration.
        float newPitch = pitch + (float) angularVelocity.x;
        float newYaw = yaw + (float) angularVelocity.y;
        float newRoll = roll + (float) angularVelocity.z;

        // Resolve rotational collisions with a few correction attempts.
        if (collidesAt(level, hull, origin, comLocal, newPitch, newYaw, newRoll)) {
            CollisionPush push = computeCollisionPush(level, hull, origin, comLocal, newPitch, newYaw, newRoll);
            if (push != null) {
                origin = origin.add(push.translation);
                velocity = velocity.add(push.velocityImpulse);
            }

            if (collidesAt(level, hull, origin, comLocal, newPitch, newYaw, newRoll)) {
                // Revert rotation if still colliding; keep linear correction.
                newPitch = pitch;
                newYaw = yaw;
                newRoll = roll;
                angularVelocity = angularVelocity.scale(-0.15D);
            } else {
                angularVelocity = angularVelocity.scale(0.75D);
            }
        }

        // Small settling when resting.
        if (onGround && velocity.lengthSqr() < 0.0008D && angularVelocity.lengthSqr() < 0.04D) {
            newPitch = approachAngle(newPitch, 2.0F);
            newRoll = approachAngle(newRoll, 2.0F);
            angularVelocity = angularVelocity.scale(0.5D);
            velocity = new Vec3(velocity.x * 0.7D, velocity.y, velocity.z * 0.7D);
            if (Math.abs(normalizeAngle(newPitch)) < 0.3F) newPitch = snapToZero(newPitch);
            if (Math.abs(normalizeAngle(newRoll)) < 0.3F) newRoll = snapToZero(newRoll);
        }

        velocity = zeroSmall(velocity, MIN_VELOCITY);
        angularVelocity = zeroSmall(angularVelocity, MIN_ANGULAR_VELOCITY);

        ship.setOnGroundShip(onGround);
        ship.setDeltaMovement(velocity);
        ship.setPos(origin.x, origin.y, origin.z);
        ship.setShipRotPitch(newPitch);
        ship.setShipRotYaw(newYaw);
        ship.setShipRotRoll(newRoll);
        ship.setAngularVelocity(angularVelocity);
    }

    private static MoveResult moveAxis(Level level, ShipStructure structure, List<BlockPos> hull,
                                       Vec3 origin, Vec3 center,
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

    private static Vec3 applySupportTorque(Level level, ShipStructure structure, List<BlockPos> hull,
                                           Vec3 origin, Vec3 comLocal,
                                           float pitch, float yaw, float roll,
                                           Vec3 velocity, Vec3 angularVelocity, Vec3 inertia) {
        // When landing, unsupported mass around the COM creates tipping torque.
        int supportCount = 0;
        double supportAvgX = 0.0D;
        double supportAvgZ = 0.0D;

        for (BlockPos rel : hull) {
            Vec3 worldCenter = blockWorldCenter(origin, rel, comLocal, pitch, yaw, roll);
            AABB blockBox = aabbAt(worldCenter);
            // Support if there is solid world just below this block.
            AABB belowProbe = blockBox.move(0.0D, -0.15D, 0.0D).deflate(0.05D);
            if (collidesWithWorld(level, belowProbe)) {
                supportCount++;
                supportAvgX += worldCenter.x;
                supportAvgZ += worldCenter.z;
            }
        }

        if (supportCount == 0) {
            // No direct support: let it fall/rotate naturally.
            return angularVelocity.add(0.0D, 0.0D, 0.0D);
        }

        Vec3 comWorld = origin.add(comLocal);
        double supportX = supportAvgX / supportCount;
        double supportZ = supportAvgZ / supportCount;

        double leverX = comWorld.x - supportX;
        double leverZ = comWorld.z - supportZ;

        // Larger lever arm => stronger tipping tendency.
        double pitchTorque = -leverZ * 1.8D;
        double rollTorque = leverX * 1.8D;

        // Dampen yaw when resting on ground.
        Vec3 result = angularVelocity.add(pitchTorque, -angularVelocity.y * 0.2D, rollTorque);

        // If mostly centered over support, settle.
        if (Math.abs(leverX) < 0.2D && Math.abs(leverZ) < 0.2D && Math.abs(velocity.x) < 0.05D && Math.abs(velocity.z) < 0.05D) {
            result = new Vec3(result.x * 0.6D, result.y * 0.4D, result.z * 0.6D);
        }

        // Limit by inertia-ish factor so big ships tip slower.
        double inertiaFactor = Math.max(1.0D, (inertia.x + inertia.z) / 40.0D);
        return result.scale(1.0D / Math.min(2.5D, inertiaFactor));
    }

    private static CollisionPush computeCollisionPush(Level level, List<BlockPos> hull, Vec3 origin, Vec3 center,
                                                      float pitchDeg, float yawDeg, float rollDeg) {
        double pushX = 0.0D;
        double pushY = 0.0D;
        double pushZ = 0.0D;
        int count = 0;

        for (BlockPos rel : hull) {
            AABB blockBox = blockWorldAabb(origin, rel, center, pitchDeg, yawDeg, rollDeg);
            AABB query = blockBox.deflate(1.0E-5);
            for (VoxelShape shape : level.getBlockCollisions(null, query)) {
                if (shape.isEmpty()) continue;
                for (AABB worldBox : shape.toAabbs()) {
                    if (!worldBox.intersects(blockBox)) continue;
                    double ox1 = worldBox.maxX - blockBox.minX;
                    double ox2 = blockBox.maxX - worldBox.minX;
                    double oy1 = worldBox.maxY - blockBox.minY;
                    double oy2 = blockBox.maxY - worldBox.minY;
                    double oz1 = worldBox.maxZ - blockBox.minZ;
                    double oz2 = blockBox.maxZ - worldBox.minZ;

                    double minX = Math.min(ox1, ox2);
                    double minY = Math.min(oy1, oy2);
                    double minZ = Math.min(oz1, oz2);

                    if (minY <= minX && minY <= minZ) {
                        pushY += (oy1 < oy2) ? oy1 : -oy2;
                    } else if (minX <= minZ) {
                        pushX += (ox1 < ox2) ? ox1 : -ox2;
                    } else {
                        pushZ += (oz1 < oz2) ? oz1 : -oz2;
                    }
                    count++;
                }
            }
        }

        if (count == 0) {
            return null;
        }

        // Small correction only; linear solver handles most of it.
        double scale = 0.15D;
        Vec3 translation = new Vec3(pushX * scale, pushY * scale, pushZ * scale);
        Vec3 velImpulse = new Vec3(
                Math.abs(pushX) > 0 ? Math.copySign(0.02D, pushX) : 0.0D,
                Math.abs(pushY) > 0 ? Math.copySign(0.02D, pushY) : 0.0D,
                Math.abs(pushZ) > 0 ? Math.copySign(0.02D, pushZ) : 0.0D
        );
        return new CollisionPush(translation, velImpulse);
    }

    /**
     * Block-based collision check: treats every ship hull block as a full 1x1x1 collider.
     * Block positions are rotated around the structure center of mass.
     */
    private static boolean collidesAt(Level level, List<BlockPos> hull, Vec3 origin, Vec3 center,
                                      float pitchDeg, float yawDeg, float rollDeg) {
        for (BlockPos rel : hull) {
            AABB blockBox = blockWorldAabb(origin, rel, center, pitchDeg, yawDeg, rollDeg);

            if (blockBox.minY < level.getMinBuildHeight() - 1 || blockBox.maxY > level.getMaxBuildHeight() + 1) {
                return true;
            }

            if (!level.hasChunksAt(
                    BlockPos.containing(blockBox.minX, blockBox.minY, blockBox.minZ),
                    BlockPos.containing(blockBox.maxX, blockBox.maxY, blockBox.maxZ))) {
                return true;
            }

            if (collidesWithWorld(level, blockBox)) {
                return true;
            }
        }
        return false;
    }

    private static boolean collidesWithWorld(Level level, AABB box) {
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
        Vec3 worldCenter = blockWorldCenter(origin, rel, center, pitchDeg, yawDeg, rollDeg);
        return aabbAt(worldCenter);
    }

    private static Vec3 blockWorldCenter(Vec3 origin, BlockPos rel, Vec3 center,
                                         float pitchDeg, float yawDeg, float rollDeg) {
        Vec3 local = new Vec3(rel.getX() + 0.5D, rel.getY() + 0.5D, rel.getZ() + 0.5D).subtract(center);
        Vec3 rotated = rotateLocal(local, pitchDeg, yawDeg, rollDeg);
        return origin.add(center).add(rotated);
    }

    private static AABB aabbAt(Vec3 worldCenter) {
        return new AABB(worldCenter.x - 0.5D, worldCenter.y - 0.5D, worldCenter.z - 0.5D,
                worldCenter.x + 0.5D, worldCenter.y + 0.5D, worldCenter.z + 0.5D);
    }

    private static Vec3 rotateLocal(Vec3 v, float pitchDeg, float yawDeg, float rollDeg) {
        double x = v.x;
        double y = v.y;
        double z = v.z;

        double yawRad = Math.toRadians(yawDeg);
        double pitchRad = Math.toRadians(pitchDeg);
        double rollRad = Math.toRadians(rollDeg);

        // Yaw around Y
        double cosY = Math.cos(yawRad);
        double sinY = Math.sin(yawRad);
        double x1 = x * cosY + z * sinY;
        double z1 = -x * sinY + z * cosY;
        double y1 = y;

        // Pitch around X
        double cosP = Math.cos(pitchRad);
        double sinP = Math.sin(pitchRad);
        double y2 = y1 * cosP - z1 * sinP;
        double z2 = y1 * sinP + z1 * cosP;
        double x2 = x1;

        // Roll around Z
        double cosR = Math.cos(rollRad);
        double sinR = Math.sin(rollRad);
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

    private static Vec3 zeroSmall(Vec3 v, double eps) {
        double x = Math.abs(v.x) < eps ? 0.0D : v.x;
        double y = Math.abs(v.y) < eps ? 0.0D : v.y;
        double z = Math.abs(v.z) < eps ? 0.0D : v.z;
        return new Vec3(x, y, z);
    }

    private static Vec3 dampAngularOnLinearHit(Vec3 angularVelocity, Axis axis) {
        return switch (axis) {
            case X -> new Vec3(angularVelocity.x, angularVelocity.y * 0.9D, angularVelocity.z * 0.7D);
            case Y -> new Vec3(angularVelocity.x * 0.8D, angularVelocity.y * 0.8D, angularVelocity.z * 0.8D);
            case Z -> new Vec3(angularVelocity.x * 0.7D, angularVelocity.y * 0.9D, angularVelocity.z);
        };
    }

    private static float normalizeAngle(float angle) {
        float a = angle % 360.0F;
        if (a > 180.0F) a -= 360.0F;
        if (a < -180.0F) a += 360.0F;
        return a;
    }

    private static float approachAngle(float angle, float step) {
        float normalized = normalizeAngle(angle);
        float target = Math.round(normalized / 90.0F) * 90.0F;
        float diff = target - normalized;
        if (Math.abs(diff) < 0.2F) {
            return angle - normalized + target;
        }
        float delta = Math.copySign(Math.min(step, Math.abs(diff)), diff);
        return angle + delta;
    }

    private static float snapToZero(float angle) {
        float base = angle - normalizeAngle(angle);
        return base;
    }

    private enum Axis {
        X, Y, Z
    }

    private record MoveResult(Vec3 origin, boolean hit) {
    }

    private record CollisionPush(Vec3 translation, Vec3 velocityImpulse) {
    }
}
