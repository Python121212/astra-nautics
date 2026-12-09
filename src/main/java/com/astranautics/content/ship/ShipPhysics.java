package com.astranautics.content.ship;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight rigid-body solver for assembled ships.
 * Collision is block-based (per hull block AABB), not point-sampled.
 */
public final class ShipPhysics {
    private static final double GRAVITY = 0.04D;
    private static final double LINEAR_DRAG = 0.985D;
    private static final double ANGULAR_DRAG = 0.90D;
    private static final double FRICTION = 0.35D;
    private static final double RESTITUTION = 0.05D;
    private static final double MAX_SPEED = 1.5D;
    private static final double MAX_ANGULAR_SPEED = 18.0D; // degrees/tick
    private static final double MIN_LINEAR = 0.001D;
    private static final double MIN_ANGULAR = 0.01D;
    private static final int SOLVER_ITERATIONS = 4;
    private static final double POS_CORRECTION = 0.35D;
    private static final double SLOP = 0.01D;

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

        BodyState state = new BodyState(
                ship.position(),
                ship.getDeltaMovement(),
                ship.getShipRotPitch(),
                ship.getShipRotYaw(),
                ship.getShipRotRoll(),
                ship.getAngularVelocity()
        );

        // External forces.
        state.linearVelocity = state.linearVelocity.add(0.0D, -GRAVITY, 0.0D);

        // Integrate.
        state.linearVelocity = clamp(state.linearVelocity, -MAX_SPEED, MAX_SPEED);
        state.angularVelocity = clamp(state.angularVelocity, -MAX_ANGULAR_SPEED, MAX_ANGULAR_SPEED);
        state.position = state.position.add(state.linearVelocity);
        state.pitch += (float) state.angularVelocity.x;
        state.yaw += (float) state.angularVelocity.y;
        state.roll += (float) state.angularVelocity.z;

        boolean onGround = false;

        // Solve contacts iteratively.
        for (int iter = 0; iter < SOLVER_ITERATIONS; iter++) {
            boolean hadContact = false;
            for (BlockPos rel : hull) {
                AABB blockBox = blockWorldAabb(state, structure, rel);
                if (isOutOfBounds(level, blockBox)) {
                    // Push up from void/floor bounds.
                    state.position = state.position.add(0.0D, 0.25D, 0.0D);
                    state.linearVelocity = new Vec3(state.linearVelocity.x, Math.max(0.0D, state.linearVelocity.y), state.linearVelocity.z);
                    hadContact = true;
                    continue;
                }

                Contact contact = findContact(level, blockBox);
                if (contact == null) {
                    continue;
                }
                hadContact = true;
                if (contact.normal.y > 0.5D) {
                    onGround = true;
                }
                resolveContact(state, structure, rel, contact);
            }
            if (!hadContact) {
                break;
            }
        }

        // Damping.
        state.linearVelocity = state.linearVelocity.scale(LINEAR_DRAG);
        state.angularVelocity = state.angularVelocity.scale(ANGULAR_DRAG);
        if (onGround) {
            state.linearVelocity = new Vec3(state.linearVelocity.x * (1.0D - FRICTION * 0.2D), state.linearVelocity.y, state.linearVelocity.z * (1.0D - FRICTION * 0.2D));
            state.angularVelocity = new Vec3(state.angularVelocity.x * 0.85D, state.angularVelocity.y * 0.75D, state.angularVelocity.z * 0.85D);
        }

        // Sleep/settle.
        state.linearVelocity = zeroSmall(state.linearVelocity, MIN_LINEAR);
        state.angularVelocity = zeroSmall(state.angularVelocity, MIN_ANGULAR);
        if (onGround && state.linearVelocity.lengthSqr() < 0.0006D && state.angularVelocity.lengthSqr() < 0.02D) {
            state.linearVelocity = new Vec3(state.linearVelocity.x * 0.5D, state.linearVelocity.y, state.linearVelocity.z * 0.5D);
            state.angularVelocity = state.angularVelocity.scale(0.3D);
            state.pitch = approachAngle(state.pitch, 2.0F);
            state.roll = approachAngle(state.roll, 2.0F);
            if (Math.abs(normalizeAngle(state.pitch)) < 0.25F) state.pitch = snapToZero(state.pitch);
            if (Math.abs(normalizeAngle(state.roll)) < 0.25F) state.roll = snapToZero(state.roll);
        }

        ship.setOnGroundShip(onGround);
        ship.setDeltaMovement(state.linearVelocity);
        ship.setPos(state.position.x, state.position.y, state.position.z);
        ship.setShipRotPitch(state.pitch);
        ship.setShipRotYaw(state.yaw);
        ship.setShipRotRoll(state.roll);
        ship.setAngularVelocity(state.angularVelocity);
    }

    private static void resolveContact(BodyState state, ShipStructure structure, BlockPos rel, Contact contact) {
        // Positional correction (separate overlapping bodies).
        double correctionMag = Math.max(0.0D, contact.depth - SLOP) * POS_CORRECTION;
        if (correctionMag > 0.0D) {
            state.position = state.position.add(contact.normal.scale(correctionMag));
        }

        Vec3 comWorld = comWorld(state, structure);
        Vec3 contactPoint = blockWorldCenter(state, structure, rel);
        Vec3 r = contactPoint.subtract(comWorld);

        Vec3 velAtPoint = velocityAtPoint(state, structure, r);
        double relVelN = velAtPoint.dot(contact.normal);
        if (relVelN >= 0.0D) {
            return; // separating already
        }

        double invMass = structure.getInvMass();
        Vec3 invInertia = structure.getInvInertia();

        Vec3 rCrossN = r.cross(contact.normal);
        Vec3 inertiaTerm = mulComponents(rCrossN, invInertia).cross(r);
        double denom = invMass + contact.normal.dot(inertiaTerm);
        if (denom <= 1.0E-8D) {
            return;
        }

        double j = -(1.0D + RESTITUTION) * relVelN / denom;
        Vec3 impulse = contact.normal.scale(j);

        state.linearVelocity = state.linearVelocity.add(impulse.scale(invMass));
        state.angularVelocity = state.angularVelocity.add(toAngularDegrees(r.cross(impulse), invInertia));

        // Friction impulse.
        Vec3 tangent = velAtPoint.subtract(contact.normal.scale(relVelN));
        double tangentLen = tangent.length();
        if (tangentLen > 1.0E-6D) {
            Vec3 t = tangent.scale(1.0D / tangentLen);
            Vec3 rCrossT = r.cross(t);
            Vec3 inertiaTermT = mulComponents(rCrossT, invInertia).cross(r);
            double denomT = invMass + t.dot(inertiaTermT);
            if (denomT > 1.0E-8D) {
                double jt = -velAtPoint.dot(t) / denomT;
                double maxFriction = Math.abs(j) * FRICTION;
                jt = clamp(jt, -maxFriction, maxFriction);
                Vec3 frictionImpulse = t.scale(jt);
                state.linearVelocity = state.linearVelocity.add(frictionImpulse.scale(invMass));
                state.angularVelocity = state.angularVelocity.add(toAngularDegrees(r.cross(frictionImpulse), invInertia));
            }
        }
    }

    private static Vec3 velocityAtPoint(BodyState state, ShipStructure structure, Vec3 r) {
        // angular velocity is stored in degrees/tick; convert to radians/tick for cross product.
        Vec3 omegaRad = new Vec3(
                Math.toRadians(state.angularVelocity.x),
                Math.toRadians(state.angularVelocity.y),
                Math.toRadians(state.angularVelocity.z)
        );
        return state.linearVelocity.add(omegaRad.cross(r));
    }

    private static Vec3 toAngularDegrees(Vec3 angularImpulse, Vec3 invInertia) {
        // Convert torque impulse to angular velocity delta in degrees/tick.
        return new Vec3(
                Math.toDegrees(angularImpulse.x * invInertia.x),
                Math.toDegrees(angularImpulse.y * invInertia.y),
                Math.toDegrees(angularImpulse.z * invInertia.z)
        );
    }

    private static Contact findContact(Level level, AABB blockBox) {
        AABB query = blockBox.deflate(1.0E-5);
        if (!level.hasChunksAt(
                BlockPos.containing(blockBox.minX, blockBox.minY, blockBox.minZ),
                BlockPos.containing(blockBox.maxX, blockBox.maxY, blockBox.maxZ))) {
            return new Contact(new Vec3(0.0D, 1.0D, 0.0D), 0.05D);
        }

        Contact best = null;
        Iterable<VoxelShape> collisions = level.getBlockCollisions(null, query);
        for (VoxelShape shape : collisions) {
            if (shape.isEmpty()) continue;
            for (AABB worldBox : shape.toAabbs()) {
                if (!worldBox.intersects(blockBox)) continue;
                Contact c = contactBetween(blockBox, worldBox);
                if (c == null) continue;
                if (best == null || c.depth > best.depth) {
                    best = c;
                }
            }
        }
        return best;
    }

    private static Contact contactBetween(AABB moving, AABB solid) {
        double overlapX1 = solid.maxX - moving.minX; // push +X
        double overlapX2 = moving.maxX - solid.minX; // push -X
        double overlapY1 = solid.maxY - moving.minY; // push +Y
        double overlapY2 = moving.maxY - solid.minY; // push -Y
        double overlapZ1 = solid.maxZ - moving.minZ; // push +Z
        double overlapZ2 = moving.maxZ - solid.minZ; // push -Z

        if (overlapX1 <= 0.0D || overlapX2 <= 0.0D || overlapY1 <= 0.0D || overlapY2 <= 0.0D || overlapZ1 <= 0.0D || overlapZ2 <= 0.0D) {
            return null;
        }

        double minX = Math.min(overlapX1, overlapX2);
        double minY = Math.min(overlapY1, overlapY2);
        double minZ = Math.min(overlapZ1, overlapZ2);

        if (minY <= minX && minY <= minZ) {
            return new Contact(new Vec3(0.0D, overlapY1 < overlapY2 ? 1.0D : -1.0D, 0.0D), minY);
        } else if (minX <= minZ) {
            return new Contact(new Vec3(overlapX1 < overlapX2 ? 1.0D : -1.0D, 0.0D, 0.0D), minX);
        } else {
            return new Contact(new Vec3(0.0D, 0.0D, overlapZ1 < overlapZ2 ? 1.0D : -1.0D), minZ);
        }
    }

    private static boolean isOutOfBounds(Level level, AABB box) {
        return box.minY < level.getMinBuildHeight() - 1 || box.maxY > level.getMaxBuildHeight() + 1;
    }

    private static AABB blockWorldAabb(BodyState state, ShipStructure structure, BlockPos rel) {
        Vec3 worldCenter = blockWorldCenter(state, structure, rel);
        return new AABB(worldCenter.x - 0.5D, worldCenter.y - 0.5D, worldCenter.z - 0.5D,
                worldCenter.x + 0.5D, worldCenter.y + 0.5D, worldCenter.z + 0.5D);
    }

    private static Vec3 blockWorldCenter(BodyState state, ShipStructure structure, BlockPos rel) {
        Vec3 local = new Vec3(rel.getX() + 0.5D, rel.getY() + 0.5D, rel.getZ() + 0.5D).subtract(structure.getCenterOfMass());
        Vec3 rotated = rotateLocal(local, state.pitch, state.yaw, state.roll);
        return comWorld(state, structure).add(rotated);
    }

    private static Vec3 comWorld(BodyState state, ShipStructure structure) {
        return state.position.add(structure.getCenterOfMass());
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

    private static Vec3 mulComponents(Vec3 a, Vec3 b) {
        return new Vec3(a.x * b.x, a.y * b.y, a.z * b.z);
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

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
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
        float delta = (float) Math.copySign(Math.min(step, Math.abs(diff)), diff);
        return angle + delta;
    }

    private static float snapToZero(float angle) {
        float base = angle - normalizeAngle(angle);
        return base;
    }

    private static final class BodyState {
        private Vec3 position;
        private Vec3 linearVelocity;
        private float pitch;
        private float yaw;
        private float roll;
        private Vec3 angularVelocity;

        private BodyState(Vec3 position, Vec3 linearVelocity, float pitch, float yaw, float roll, Vec3 angularVelocity) {
            this.position = position;
            this.linearVelocity = linearVelocity;
            this.pitch = pitch;
            this.yaw = yaw;
            this.roll = roll;
            this.angularVelocity = angularVelocity;
        }
    }

    private record Contact(Vec3 normal, double depth) {
    }
}
