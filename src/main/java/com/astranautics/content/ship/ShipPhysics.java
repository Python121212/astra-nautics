package com.astranautics.content.ship;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.List;

/**
 * Original lightweight rigid-body solver for Astra Nautics.
 * No Sable, no Rapier, no native physics dependency.
 *
 * Model:
 * - Rigid body state: position, linear velocity, Euler rotation, angular velocity
 * - Mass properties: mass, center of mass, diagonal inertia tensor
 * - Collision: per-hull-block AABB volumes against world block collision shapes
 * - Resolution: iterative contact impulses (normal + friction) with positional correction
 */
public final class ShipPhysics {
    private static final double GRAVITY = 0.04D;
    private static final double LINEAR_DAMPING = 0.985D;
    private static final double ANGULAR_DAMPING = 0.90D;
    private static final double RESTITUTION = 0.02D;
    private static final double FRICTION = 0.45D;
    private static final double MAX_LINEAR_SPEED = 1.5D;
    private static final double MAX_ANGULAR_SPEED = 20.0D; // deg/tick
    private static final double LINEAR_SLEEP_EPS = 0.002D;
    private static final double ANGULAR_SLEEP_EPS = 0.02D;
    private static final double PENETRATION_SLOP = 0.005D;
    private static final double POSITION_CORRECTION = 0.30D;
    private static final int SOLVER_ITERATIONS = 5;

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

        List<BlockPos> hull = structure.getHullBlocks();
        if (hull.isEmpty()) {
            hull = new ArrayList<>(structure.getBlocks().keySet());
        }

        Body body = new Body(
                ship.position(),
                ship.getDeltaMovement(),
                ship.getShipRotPitch(),
                ship.getShipRotYaw(),
                ship.getShipRotRoll(),
                ship.getAngularVelocity(),
                structure.getMass(),
                structure.getInvMass(),
                structure.getCenterOfMass(),
                structure.getInvInertia()
        );

        integrateForces(body);
        integrateVelocity(body);
        boolean onGround = solveContacts(level, hull, body);
        applyDamping(body, onGround);
        settle(body, onGround);

        ship.setOnGroundShip(onGround);
        ship.setDeltaMovement(body.linearVelocity);
        ship.setPos(body.position.x, body.position.y, body.position.z);
        ship.setShipRotPitch(body.pitch);
        ship.setShipRotYaw(body.yaw);
        ship.setShipRotRoll(body.roll);
        ship.setAngularVelocity(body.angularVelocity);
    }

    private static void integrateForces(Body body) {
        // Gravity (world-space force).
        body.linearVelocity = body.linearVelocity.add(0.0D, -GRAVITY, 0.0D);
    }

    private static void integrateVelocity(Body body) {
        body.linearVelocity = clampMagnitude(body.linearVelocity, MAX_LINEAR_SPEED);
        body.angularVelocity = clampMagnitude(body.angularVelocity, MAX_ANGULAR_SPEED);

        body.position = body.position.add(body.linearVelocity);
        body.pitch += (float) body.angularVelocity.x;
        body.yaw += (float) body.angularVelocity.y;
        body.roll += (float) body.angularVelocity.z;
    }

    private static boolean solveContacts(Level level, List<BlockPos> hull, Body body) {
        boolean onGround = false;

        for (int iter = 0; iter < SOLVER_ITERATIONS; iter++) {
            boolean anyContact = false;

            for (BlockPos rel : hull) {
                AABB shipBlockBox = toWorldAabb(body, rel);
                Contact contact = findDeepestContact(level, shipBlockBox);
                if (contact == null) {
                    continue;
                }

                anyContact = true;
                if (contact.normal.y > 0.5D) {
                    onGround = true;
                }

                applyContact(body, rel, contact);
            }

            if (!anyContact) {
                break;
            }
        }

        return onGround;
    }

    private static void applyContact(Body body, BlockPos rel, Contact contact) {
        // Positional correction (prevents sinking/jitter).
        double correction = Math.max(0.0D, contact.depth - PENETRATION_SLOP) * POSITION_CORRECTION;
        if (correction > 0.0D) {
            body.position = body.position.add(contact.normal.scale(correction));
        }

        Vec3 r = toWorldCenter(body, rel).subtract(worldCenterOfMass(body));
        Vec3 pointVelocity = pointVelocity(body, r);
        double normalSpeed = pointVelocity.dot(contact.normal);

        // Only resolve when moving into the contact.
        if (normalSpeed < 0.0D) {
            double normalImpulseScalar = -(1.0D + RESTITUTION) * normalSpeed;
            normalImpulseScalar /= effectiveMass(body, r, contact.normal);
            Vec3 normalImpulse = contact.normal.scale(normalImpulseScalar);
            applyImpulse(body, normalImpulse, r);

            // Recompute after normal impulse for friction.
            pointVelocity = pointVelocity(body, r);
            normalSpeed = pointVelocity.dot(contact.normal);

            Vec3 tangent = pointVelocity.subtract(contact.normal.scale(normalSpeed));
            double tangentSpeed = tangent.length();
            if (tangentSpeed > 1.0E-5D) {
                Vec3 tangentDir = tangent.scale(1.0D / tangentSpeed);
                double frictionScalar = -tangentSpeed / effectiveMass(body, r, tangentDir);

                // Coulomb clamp.
                double maxFriction = Math.abs(normalImpulseScalar) * FRICTION;
                frictionScalar = clamp(frictionScalar, -maxFriction, maxFriction);

                Vec3 frictionImpulse = tangentDir.scale(frictionScalar);
                applyImpulse(body, frictionImpulse, r);
            }
        }
    }

    private static void applyImpulse(Body body, Vec3 impulse, Vec3 r) {
        body.linearVelocity = body.linearVelocity.add(impulse.scale(body.invMass));

        Vec3 angularImpulse = r.cross(impulse);
        Vec3 angularDeltaDeg = new Vec3(
                Math.toDegrees(angularImpulse.x * body.invInertia.x),
                Math.toDegrees(angularImpulse.y * body.invInertia.y),
                Math.toDegrees(angularImpulse.z * body.invInertia.z)
        );
        body.angularVelocity = body.angularVelocity.add(angularDeltaDeg);
    }

    private static double effectiveMass(Body body, Vec3 r, Vec3 direction) {
        Vec3 rCrossDir = r.cross(direction);
        Vec3 angular = mulComponents(rCrossDir, body.invInertia).cross(r);
        return body.invMass + direction.dot(angular);
    }

    private static Vec3 pointVelocity(Body body, Vec3 r) {
        Vec3 omegaRad = new Vec3(
                Math.toRadians(body.angularVelocity.x),
                Math.toRadians(body.angularVelocity.y),
                Math.toRadians(body.angularVelocity.z)
        );
        return body.linearVelocity.add(omegaRad.cross(r));
    }

    private static void applyDamping(Body body, boolean onGround) {
        body.linearVelocity = body.linearVelocity.scale(LINEAR_DAMPING);
        body.angularVelocity = body.angularVelocity.scale(ANGULAR_DAMPING);

        if (onGround) {
            body.linearVelocity = new Vec3(body.linearVelocity.x * 0.90D, body.linearVelocity.y, body.linearVelocity.z * 0.90D);
            body.angularVelocity = new Vec3(body.angularVelocity.x * 0.85D, body.angularVelocity.y * 0.80D, body.angularVelocity.z * 0.85D);
        }
    }

    private static void settle(Body body, boolean onGround) {
        body.linearVelocity = zeroSmall(body.linearVelocity, LINEAR_SLEEP_EPS);
        body.angularVelocity = zeroSmall(body.angularVelocity, ANGULAR_SLEEP_EPS);

        if (onGround && body.linearVelocity.lengthSqr() < 0.0004D && body.angularVelocity.lengthSqr() < 0.01D) {
            body.linearVelocity = new Vec3(body.linearVelocity.x * 0.4D, body.linearVelocity.y, body.linearVelocity.z * 0.4D);
            body.angularVelocity = body.angularVelocity.scale(0.2D);
            body.pitch = settleAngle(body.pitch);
            body.roll = settleAngle(body.roll);
        }
    }

    private static Contact findDeepestContact(Level level, AABB shipBlockBox) {
        if (!level.hasChunksAt(
                BlockPos.containing(shipBlockBox.minX, shipBlockBox.minY, shipBlockBox.minZ),
                BlockPos.containing(shipBlockBox.maxX, shipBlockBox.maxY, shipBlockBox.maxZ))) {
            return new Contact(new Vec3(0.0D, 1.0D, 0.0D), 0.05D);
        }

        AABB query = shipBlockBox.deflate(1.0E-5);
        Iterable<VoxelShape> collisions = level.getBlockCollisions(null, query);

        Contact best = null;
        for (VoxelShape shape : collisions) {
            if (shape.isEmpty()) continue;
            for (AABB worldBox : shape.toAabbs()) {
                if (!worldBox.intersects(shipBlockBox)) continue;
                Contact contact = contactBetween(shipBlockBox, worldBox);
                if (contact == null) continue;
                if (best == null || contact.depth > best.depth) {
                    best = contact;
                }
            }
        }
        return best;
    }

    private static Contact contactBetween(AABB moving, AABB solid) {
        double overlapXPos = solid.maxX - moving.minX;
        double overlapXNeg = moving.maxX - solid.minX;
        double overlapYPos = solid.maxY - moving.minY;
        double overlapYNeg = moving.maxY - solid.minY;
        double overlapZPos = solid.maxZ - moving.minZ;
        double overlapZNeg = moving.maxZ - solid.minZ;

        if (overlapXPos <= 0.0D || overlapXNeg <= 0.0D || overlapYPos <= 0.0D || overlapYNeg <= 0.0D || overlapZPos <= 0.0D || overlapZNeg <= 0.0D) {
            return null;
        }

        double minX = Math.min(overlapXPos, overlapXNeg);
        double minY = Math.min(overlapYPos, overlapYNeg);
        double minZ = Math.min(overlapZPos, overlapZNeg);

        if (minY <= minX && minY <= minZ) {
            return new Contact(new Vec3(0.0D, overlapYPos < overlapYNeg ? 1.0D : -1.0D, 0.0D), minY);
        }
        if (minX <= minZ) {
            return new Contact(new Vec3(overlapXPos < overlapXNeg ? 1.0D : -1.0D, 0.0D, 0.0D), minX);
        }
        return new Contact(new Vec3(0.0D, 0.0D, overlapZPos < overlapZNeg ? 1.0D : -1.0D), minZ);
    }

    private static AABB toWorldAabb(Body body, BlockPos rel) {
        Vec3 center = toWorldCenter(body, rel);
        return new AABB(center.x - 0.5D, center.y - 0.5D, center.z - 0.5D,
                center.x + 0.5D, center.y + 0.5D, center.z + 0.5D);
    }

    private static Vec3 toWorldCenter(Body body, BlockPos rel) {
        Vec3 local = new Vec3(rel.getX() + 0.5D, rel.getY() + 0.5D, rel.getZ() + 0.5D).subtract(body.localCenterOfMass);
        Vec3 rotated = rotateLocal(local, body.pitch, body.yaw, body.roll);
        return worldCenterOfMass(body).add(rotated);
    }

    private static Vec3 worldCenterOfMass(Body body) {
        return body.position.add(body.localCenterOfMass);
    }

    private static Vec3 rotateLocal(Vec3 v, float pitchDeg, float yawDeg, float rollDeg) {
        double x = v.x;
        double y = v.y;
        double z = v.z;

        double yawRad = Math.toRadians(yawDeg);
        double pitchRad = Math.toRadians(pitchDeg);
        double rollRad = Math.toRadians(rollDeg);

        // Yaw (Y)
        double cosY = Math.cos(yawRad);
        double sinY = Math.sin(yawRad);
        double x1 = x * cosY + z * sinY;
        double z1 = -x * sinY + z * cosY;
        double y1 = y;

        // Pitch (X)
        double cosP = Math.cos(pitchRad);
        double sinP = Math.sin(pitchRad);
        double y2 = y1 * cosP - z1 * sinP;
        double z2 = y1 * sinP + z1 * cosP;
        double x2 = x1;

        // Roll (Z)
        double cosR = Math.cos(rollRad);
        double sinR = Math.sin(rollRad);
        double x3 = x2 * cosR - y2 * sinR;
        double y3 = x2 * sinR + y2 * cosR;

        return new Vec3(x3, y3, z2);
    }

    private static Vec3 clampMagnitude(Vec3 v, double max) {
        return new Vec3(
                clamp(v.x, -max, max),
                clamp(v.y, -max, max),
                clamp(v.z, -max, max)
        );
    }

    private static Vec3 zeroSmall(Vec3 v, double eps) {
        return new Vec3(
                Math.abs(v.x) < eps ? 0.0D : v.x,
                Math.abs(v.y) < eps ? 0.0D : v.y,
                Math.abs(v.z) < eps ? 0.0D : v.z
        );
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float normalizeAngle(float angle) {
        float a = angle % 360.0F;
        if (a > 180.0F) a -= 360.0F;
        if (a < -180.0F) a += 360.0F;
        return a;
    }

    private static float settleAngle(float angle) {
        float normalized = normalizeAngle(angle);
        float target = Math.round(normalized / 90.0F) * 90.0F;
        float diff = target - normalized;
        if (Math.abs(diff) < 0.2F) {
            return angle - normalized + target;
        }
        float step = Math.copySign(Math.min(2.0F, Math.abs(diff)), diff);
        return angle + step;
    }

    private static Vec3 mulComponents(Vec3 a, Vec3 b) {
        return new Vec3(a.x * b.x, a.y * b.y, a.z * b.z);
    }

    private static final class Body {
        private Vec3 position;
        private Vec3 linearVelocity;
        private float pitch;
        private float yaw;
        private float roll;
        private Vec3 angularVelocity;
        private final double mass;
        private final double invMass;
        private final Vec3 localCenterOfMass;
        private final Vec3 invInertia;

        private Body(Vec3 position, Vec3 linearVelocity, float pitch, float yaw, float roll, Vec3 angularVelocity,
                     double mass, double invMass, Vec3 localCenterOfMass, Vec3 invInertia) {
            this.position = position;
            this.linearVelocity = linearVelocity;
            this.pitch = pitch;
            this.yaw = yaw;
            this.roll = roll;
            this.angularVelocity = angularVelocity;
            this.mass = mass;
            this.invMass = invMass;
            this.localCenterOfMass = localCenterOfMass;
            this.invInertia = invInertia;
        }
    }

    private record Contact(Vec3 normal, double depth) {
    }
}
