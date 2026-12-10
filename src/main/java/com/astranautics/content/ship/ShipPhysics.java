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
 * - Collision: per-hull-block OBB volumes against world block collision shapes (SAT)
 * - Resolution: iterative contact impulses (normal + friction) with linear+angular positional correction
 */
public final class ShipPhysics {
    private static final double GRAVITY = 0.08D;
    private static final double LINEAR_DAMPING = 0.98D;
    private static final double ANGULAR_DAMPING = 0.88D;
    private static final double RESTITUTION = 0.02D;
    private static final double FRICTION = 0.55D;
    private static final double MAX_LINEAR_SPEED = 1.5D;
    private static final double MAX_ANGULAR_SPEED = 20.0D; // deg/tick
    private static final double LINEAR_SLEEP_EPS = 0.002D;
    private static final double ANGULAR_SLEEP_EPS = 0.02D;
    private static final double PENETRATION_SLOP = 0.01D;
    private static final double POSITION_CORRECTION = 0.55D;
    private static final double MAX_CORRECTION = 0.25D;
    private static final int SOLVER_ITERATIONS = 10;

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
        updateAxes(body);

        // Apply gravity once per tick (full strength), then substep integration/collision.
        integrateForces(body);

        boolean onGround = false;
        final int subSteps = 2;
        for (int step = 0; step < subSteps; step++) {
            integrateVelocity(body, 1.0D / subSteps);
            updateAxes(body);

            onGround = solveContacts(level, hull, body) || onGround;
            if (onGround && body.linearVelocity.y < 0.0D) {
                body.linearVelocity = new Vec3(body.linearVelocity.x, 0.0D, body.linearVelocity.z);
            }
        }

        applyDamping(body, onGround);
        settle(body, onGround);
        if (onGround && body.linearVelocity.y < 0.0D) {
            body.linearVelocity = new Vec3(body.linearVelocity.x, 0.0D, body.linearVelocity.z);
        }
        updateAxes(body);

        ship.setOnGroundShip(onGround);
        ship.setDeltaMovement(body.linearVelocity);
        ship.setPos(body.position.x, body.position.y, body.position.z);
        ship.setShipRotPitch(body.pitch);
        ship.setShipRotYaw(body.yaw);
        ship.setShipRotRoll(body.roll);
        ship.setAngularVelocity(body.angularVelocity);
    }

    private static void integrateForces(Body body) {
        // Full gravity for realistic falling/tipping. Solver + post-contact clamping prevent sinking.
        body.linearVelocity = body.linearVelocity.add(0.0D, -GRAVITY, 0.0D);
    }

    private static void integrateVelocity(Body body, double dt) {
        body.linearVelocity = clampMagnitude(body.linearVelocity, MAX_LINEAR_SPEED);
        body.angularVelocity = clampMagnitude(body.angularVelocity, MAX_ANGULAR_SPEED);

        body.position = body.position.add(body.linearVelocity.scale(dt));
        body.pitch += (float) (body.angularVelocity.x * dt);
        body.yaw += (float) (body.angularVelocity.y * dt);
        body.roll += (float) (body.angularVelocity.z * dt);
    }

    private static boolean solveContacts(Level level, List<BlockPos> hull, Body body) {
        boolean onGround = false;

        for (int iter = 0; iter < SOLVER_ITERATIONS; iter++) {
            boolean anyContact = false;

            for (BlockPos rel : hull) {
                OBB obb = blockObb(body, rel);
                List<Contact> contacts = findContacts(level, obb);
                if (contacts.isEmpty()) {
                    continue;
                }

                for (Contact contact : contacts) {
                    anyContact = true;
                    if (contact.normal.y > 0.5D) {
                        onGround = true;
                    }
                    applyContact(body, contact);
                }
            }

            if (!anyContact) {
                break;
            }
        }

        // Extra positional-only cleanup passes to reduce visible sinking.
        for (int iter = 0; iter < 2; iter++) {
            boolean any = false;
            for (BlockPos rel : hull) {
                OBB obb = blockObb(body, rel);
                List<Contact> contacts = findContacts(level, obb);
                for (Contact contact : contacts) {
                    any = true;
                    if (contact.normal.y > 0.5D) {
                        onGround = true;
                    }
                    applyPositionalCorrectionOnly(body, contact);
                }
            }
            if (!any) break;
        }

        return onGround;
    }

    private static void applyContact(Body body, Contact contact) {
        Vec3 r = contact.point.subtract(worldCenterOfMass(body));

        applyPositionalCorrection(body, r, contact.normal, contact.depth);

        // Recompute r after correction (body moved/rotated).
        r = contact.point.subtract(worldCenterOfMass(body));

        Vec3 pointVelocity = pointVelocity(body, r);
        double normalSpeed = pointVelocity.dot(contact.normal);

        // Only resolve when moving into the contact.
        if (normalSpeed < 0.0D) {
            double invMassSum = effectiveMass(body, r, contact.normal);
            if (invMassSum <= 1.0E-9D) {
                return;
            }

            double normalImpulseScalar = -(1.0D + RESTITUTION) * normalSpeed / invMassSum;
            normalImpulseScalar = clamp(normalImpulseScalar, 0.0D, 4.0D);
            Vec3 normalImpulse = contact.normal.scale(normalImpulseScalar);
            applyImpulse(body, normalImpulse, r);

            // Recompute after normal impulse for friction.
            pointVelocity = pointVelocity(body, r);
            double tangentVelX = pointVelocity.x - contact.normal.x * pointVelocity.dot(contact.normal);
            double tangentVelY = pointVelocity.y - contact.normal.y * pointVelocity.dot(contact.normal);
            double tangentVelZ = pointVelocity.z - contact.normal.z * pointVelocity.dot(contact.normal);
            Vec3 tangent = new Vec3(tangentVelX, tangentVelY, tangentVelZ);
            double tangentSpeed = tangent.length();
            if (tangentSpeed > 1.0E-5D) {
                Vec3 tangentDir = tangent.scale(1.0D / tangentSpeed);
                double tangentInvMass = effectiveMass(body, r, tangentDir);
                if (tangentInvMass <= 1.0E-9D) {
                    return;
                }
                double frictionScalar = -tangentSpeed / tangentInvMass;

                // Coulomb clamp.
                double maxFriction = Math.abs(normalImpulseScalar) * FRICTION;
                frictionScalar = clamp(frictionScalar, -maxFriction, maxFriction);

                Vec3 frictionImpulse = tangentDir.scale(frictionScalar);
                applyImpulse(body, frictionImpulse, r);
            }
        }
    }

    private static void applyPositionalCorrection(Body body, Vec3 r, Vec3 normal, double depth) {
        double correctionMag = Math.max(0.0D, depth - PENETRATION_SLOP) * POSITION_CORRECTION;
        correctionMag = Math.min(correctionMag, MAX_CORRECTION);
        if (correctionMag <= 0.0D) {
            return;
        }

        double invMassSum = effectiveMass(body, r, normal);
        if (invMassSum <= 1.0E-9D) {
            return;
        }

        double lambda = correctionMag / invMassSum;
        body.position = body.position.add(normal.scale(body.invMass * lambda));

        Vec3 angular = mulComponents(r.cross(normal.scale(lambda)), body.invInertia);
        body.pitch += (float) Math.toDegrees(angular.x);
        body.yaw += (float) Math.toDegrees(angular.y);
        body.roll += (float) Math.toDegrees(angular.z);
        updateAxes(body);
    }

    private static void applyPositionalCorrectionOnly(Body body, Contact contact) {
        Vec3 r = contact.point.subtract(worldCenterOfMass(body));
        double depth = contact.depth;
        double correctionMag = Math.max(0.0D, depth - PENETRATION_SLOP) * 0.70D;
        correctionMag = Math.min(correctionMag, MAX_CORRECTION);
        if (correctionMag <= 0.0D) {
            return;
        }
        double invMassSum = effectiveMass(body, r, contact.normal);
        if (invMassSum <= 1.0E-9D) {
            return;
        }
        double lambda = correctionMag / invMassSum;
        body.position = body.position.add(contact.normal.scale(body.invMass * lambda));
        Vec3 angular = mulComponents(r.cross(contact.normal.scale(lambda)), body.invInertia);
        body.pitch += (float) Math.toDegrees(angular.x);
        body.yaw += (float) Math.toDegrees(angular.y);
        body.roll += (float) Math.toDegrees(angular.z);
        updateAxes(body);

        // Remove velocity pushing into the contact to prevent jitter.
        r = contact.point.subtract(worldCenterOfMass(body));
        Vec3 pointVel = pointVelocity(body, r);
        double vn = pointVel.dot(contact.normal);
        if (vn < 0.0D) {
            double impulse = -vn / invMassSum;
            applyImpulse(body, contact.normal.scale(impulse * 0.8D), r);
        }
    }

    private static void applyImpulse(Body body, Vec3 impulse, Vec3 r) {
        body.linearVelocity = body.linearVelocity.add(impulse.scale(body.invMass));
        body.linearVelocity = clampMagnitude(body.linearVelocity, MAX_LINEAR_SPEED);

        Vec3 angularImpulse = r.cross(impulse);
        Vec3 angularDeltaDeg = new Vec3(
                Math.toDegrees(angularImpulse.x * body.invInertia.x),
                Math.toDegrees(angularImpulse.y * body.invInertia.y),
                Math.toDegrees(angularImpulse.z * body.invInertia.z)
        );
        body.angularVelocity = body.angularVelocity.add(angularDeltaDeg);
        body.angularVelocity = clampMagnitude(body.angularVelocity, MAX_ANGULAR_SPEED);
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
            body.linearVelocity = new Vec3(body.linearVelocity.x * 0.85D, body.linearVelocity.y, body.linearVelocity.z * 0.85D);

            float tilt = Math.max(Math.abs(normalizeAngle(body.pitch)), Math.abs(normalizeAngle(body.roll)));
            float tiltFrom90 = tilt % 90.0F;
            tiltFrom90 = Math.min(tiltFrom90, 90.0F - tiltFrom90);
            boolean stableTilt = tiltFrom90 < 8.0F;

            if (stableTilt) {
                body.angularVelocity = new Vec3(body.angularVelocity.x * 0.60D, body.angularVelocity.y * 0.55D, body.angularVelocity.z * 0.60D);
                body.linearVelocity = new Vec3(body.linearVelocity.x * 0.70D, body.linearVelocity.y, body.linearVelocity.z * 0.70D);
            } else {
                // Unstable tilt: let gravity tip it over naturally.
                body.angularVelocity = new Vec3(body.angularVelocity.x * 0.96D, body.angularVelocity.y * 0.93D, body.angularVelocity.z * 0.96D);
            }
        }
    }

    private static void settle(Body body, boolean onGround) {
        body.linearVelocity = zeroSmall(body.linearVelocity, LINEAR_SLEEP_EPS);
        body.angularVelocity = zeroSmall(body.angularVelocity, ANGULAR_SLEEP_EPS);

        if (onGround && Math.abs(body.linearVelocity.y) < 0.01D) {
            body.linearVelocity = new Vec3(body.linearVelocity.x, 0.0D, body.linearVelocity.z);
        }

        if (onGround && body.linearVelocity.lengthSqr() < 0.003D && body.angularVelocity.lengthSqr() < 0.08D) {
            float tilt = Math.max(Math.abs(normalizeAngle(body.pitch)), Math.abs(normalizeAngle(body.roll)));
            float tiltFrom90 = tilt % 90.0F;
            tiltFrom90 = Math.min(tiltFrom90, 90.0F - tiltFrom90);
            boolean stableTilt = tiltFrom90 < 8.0F;

            if (stableTilt) {
                body.linearVelocity = new Vec3(body.linearVelocity.x * 0.10D, Math.min(0.0D, body.linearVelocity.y), body.linearVelocity.z * 0.10D);
                body.angularVelocity = body.angularVelocity.scale(0.05D);
                body.pitch = settleAngle(body.pitch);
                body.roll = settleAngle(body.roll);
                if (body.linearVelocity.lengthSqr() < 0.001D && body.angularVelocity.lengthSqr() < 0.05D) {
                    body.linearVelocity = Vec3.ZERO;
                    body.angularVelocity = Vec3.ZERO;
                }
            } else {
                // Unstable: only mild damping; do not snap upright.
                body.linearVelocity = new Vec3(body.linearVelocity.x * 0.75D, Math.min(0.0D, body.linearVelocity.y), body.linearVelocity.z * 0.75D);
                body.angularVelocity = body.angularVelocity.scale(0.85D);
            }
        }
    }

    private static List<Contact> findContacts(Level level, OBB obb) {
        AABB broad = obb.bounds().inflate(0.05D);
        if (!level.hasChunksAt(
                BlockPos.containing(broad.minX, broad.minY, broad.minZ),
                BlockPos.containing(broad.maxX, broad.maxY, broad.maxZ))) {
            List<Contact> fallback = new ArrayList<>(1);
            fallback.add(new Contact(new Vec3(0.0D, 1.0D, 0.0D), 0.05D, obb.center));
            return fallback;
        }

        AABB query = broad.deflate(1.0E-5D);
        Iterable<VoxelShape> collisions = level.getBlockCollisions(null, query);

        List<Contact> contacts = new ArrayList<>();
        for (VoxelShape shape : collisions) {
            if (shape.isEmpty()) continue;
            for (AABB worldBox : shape.toAabbs()) {
                if (!worldBox.inflate(1.0E-6D).intersects(broad)) continue;
                Contact contact = satContact(obb, worldBox);
                if (contact != null) {
                    contacts.add(contact);
                }
            }
        }
        return contacts;
    }

    private static Contact satContact(OBB obb, AABB box) {
        Vec3 bCenter = box.getCenter();
        Vec3 bHalf = new Vec3(box.getXsize() * 0.5D, box.getYsize() * 0.5D, box.getZsize() * 0.5D);
        Vec3 d = obb.center.subtract(bCenter);

        double minOverlap = Double.MAX_VALUE;
        Vec3 bestAxis = null;
        double bestObbExtent = 0.0D;

        // OBB axes
        for (int i = 0; i < 3; i++) {
            Vec3 axis = obb.axis[i];
            AxisProjection proj = projectionOnAxis(axis, d, obb, bHalf);
            if (proj.overlap < 0.0D) return null;
            if (proj.overlap < minOverlap) {
                minOverlap = proj.overlap;
                bestAxis = proj.normal;
                bestObbExtent = proj.obbExtent;
            }
        }

        // World axes
        Vec3[] wAxes = {new Vec3(1.0D, 0.0D, 0.0D), new Vec3(0.0D, 1.0D, 0.0D), new Vec3(0.0D, 0.0D, 1.0D)};
        for (int i = 0; i < 3; i++) {
            Vec3 axis = wAxes[i];
            AxisProjection proj = projectionOnAxis(axis, d, obb, bHalf);
            if (proj.overlap < 0.0D) return null;

            double overlap = proj.overlap;
            Vec3 normal = proj.normal;

            // Prevent sinking through floors/ceilings: prefer the stable separation direction.
            if (i == 1) {
                double signedDist = d.y;
                double pushUpOverlap = (proj.obbExtent + bHalf.y) - signedDist;
                double pushDownOverlap = (proj.obbExtent + bHalf.y) + signedDist;
                // Strong floor bias: only treat as ceiling when clearly below the block.
                if (signedDist > -(bHalf.y + Math.min(1.0D, proj.obbExtent))) {
                    normal = new Vec3(0.0D, 1.0D, 0.0D);
                    overlap = pushUpOverlap;
                } else {
                    normal = new Vec3(0.0D, -1.0D, 0.0D);
                    overlap = pushDownOverlap;
                }
            } else {
                // For X/Z world faces, if the minimum-overlap direction would push very deep,
                // prefer the side the ship center is on.
                double signedDist = (i == 0) ? d.x : d.z;
                double extent = (i == 0) ? (proj.obbExtent + bHalf.x) : (proj.obbExtent + bHalf.z);
                double pushPosOverlap = extent - signedDist;
                double pushNegOverlap = extent + signedDist;
                if (signedDist >= -0.2D && signedDist <= 0.2D) {
                    // near center: keep SAT minimum direction (proj.normal already set)
                } else if (signedDist > 0.2D) {
                    normal = (i == 0) ? new Vec3(1.0D, 0.0D, 0.0D) : new Vec3(0.0D, 0.0D, 1.0D);
                    overlap = pushPosOverlap;
                } else {
                    normal = (i == 0) ? new Vec3(-1.0D, 0.0D, 0.0D) : new Vec3(0.0D, 0.0D, -1.0D);
                    overlap = pushNegOverlap;
                }
            }

            // Small bias to prefer world-face contacts for stability.
            double biased = overlap - 1.0E-4D;
            if (biased < minOverlap) {
                minOverlap = overlap;
                bestAxis = normal;
                bestObbExtent = proj.obbExtent;
            }
        }

        // Cross axes (edge-edge)
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                Vec3 axis = obb.axis[i].cross(wAxes[j]);
                double lenSqr = axis.lengthSqr();
                if (lenSqr < 1.0E-6D) {
                    continue;
                }
                axis = axis.scale(1.0D / Math.sqrt(lenSqr));
                AxisProjection proj = projectionOnAxis(axis, d, obb, bHalf);
                if (proj.overlap < 0.0D) return null;
                // Bias against edge-edge contacts.
                double biased = proj.overlap + 0.002D;
                if (biased < minOverlap) {
                    minOverlap = proj.overlap;
                    bestAxis = proj.normal;
                    bestObbExtent = proj.obbExtent;
                }
            }
        }

        if (bestAxis == null) {
            return null;
        }

        // Contact point: for stable face-face contacts use center projection; for tilted/edge
        // contacts use the deepest OBB support point so torque/tipping is physically meaningful.
        Vec3 contactPoint;
        if (isAxisAligned(bestAxis) && isFaceAligned(obb, bestAxis)) {
            contactPoint = obb.center.add(bestAxis.scale(-bestObbExtent + minOverlap * 0.5D));
        } else {
            contactPoint = supportPoint(obb, bestAxis.scale(-1.0D));
            // Pull slightly toward the penetration midpoint for stability.
            Vec3 mid = obb.center.add(bestAxis.scale(-bestObbExtent + minOverlap * 0.5D));
            contactPoint = contactPoint.add(mid.subtract(contactPoint).scale(0.35D));
        }

        // Clamp contact point to the world box to avoid extreme lever arms.
        contactPoint = new Vec3(
                clamp(contactPoint.x, box.minX - 0.02D, box.maxX + 0.02D),
                clamp(contactPoint.y, box.minY - 0.02D, box.maxY + 0.02D),
                clamp(contactPoint.z, box.minZ - 0.02D, box.maxZ + 0.02D)
        );

        return new Contact(bestAxis, minOverlap, contactPoint);
    }

    private static AxisProjection projectionOnAxis(Vec3 axis, Vec3 d, OBB obb, Vec3 bHalf) {
        double signedDist = d.dot(axis);
        double dist = Math.abs(signedDist);
        double obbExtent = obb.half[0] * Math.abs(obb.axis[0].dot(axis))
                + obb.half[1] * Math.abs(obb.axis[1].dot(axis))
                + obb.half[2] * Math.abs(obb.axis[2].dot(axis));
        double boxExtent = bHalf.x * Math.abs(axis.x) + bHalf.y * Math.abs(axis.y) + bHalf.z * Math.abs(axis.z);
        double overlap = (obbExtent + boxExtent) - dist;
        Vec3 normal = signedDist < 0.0D ? axis.scale(-1.0D) : axis;
        return new AxisProjection(overlap, obbExtent, normal);
    }

    private static OBB blockObb(Body body, BlockPos rel) {
        Vec3 center = toWorldCenter(body, rel);
        return new OBB(center, new Vec3[]{body.axisX, body.axisY, body.axisZ}, new double[]{0.5D, 0.5D, 0.5D});
    }

    private static Vec3 toWorldCenter(Body body, BlockPos rel) {
        Vec3 local = new Vec3(rel.getX() + 0.5D, rel.getY() + 0.5D, rel.getZ() + 0.5D).subtract(body.localCenterOfMass);
        Vec3 rotated = body.axisX.scale(local.x).add(body.axisY.scale(local.y)).add(body.axisZ.scale(local.z));
        return worldCenterOfMass(body).add(rotated);
    }

    private static Vec3 worldCenterOfMass(Body body) {
        return body.position.add(body.localCenterOfMass);
    }

    private static void updateAxes(Body body) {
        body.axisX = rotateLocal(new Vec3(1.0D, 0.0D, 0.0D), body.pitch, body.yaw, body.roll);
        body.axisY = rotateLocal(new Vec3(0.0D, 1.0D, 0.0D), body.pitch, body.yaw, body.roll);
        body.axisZ = rotateLocal(new Vec3(0.0D, 0.0D, 1.0D), body.pitch, body.yaw, body.roll);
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

    private static boolean isAxisAligned(Vec3 n) {
        double ax = Math.abs(n.x);
        double ay = Math.abs(n.y);
        double az = Math.abs(n.z);
        return (ax > 0.98D && ay < 0.15D && az < 0.15D)
                || (ay > 0.98D && ax < 0.15D && az < 0.15D)
                || (az > 0.98D && ax < 0.15D && ay < 0.15D);
    }

    private static boolean isFaceAligned(OBB obb, Vec3 normal) {
        for (int i = 0; i < 3; i++) {
            double dot = Math.abs(obb.axis[i].dot(normal));
            if (dot > 0.98D) {
                return true;
            }
        }
        return false;
    }

    private static Vec3 supportPoint(OBB obb, Vec3 dir) {
        // Farthest point on OBB in direction dir.
        // Soft sign avoids corner-jumping jitter when an axis is nearly perpendicular to dir.
        double sx = softSign(dir.dot(obb.axis[0]));
        double sy = softSign(dir.dot(obb.axis[1]));
        double sz = softSign(dir.dot(obb.axis[2]));
        return obb.center
                .add(obb.axis[0].scale(sx * obb.half[0]))
                .add(obb.axis[1].scale(sy * obb.half[1]))
                .add(obb.axis[2].scale(sz * obb.half[2]));
    }

    private static double softSign(double v) {
        double scaled = v * 8.0D;
        if (scaled > 1.0D) return 1.0D;
        if (scaled < -1.0D) return -1.0D;
        return scaled;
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
        if (Math.abs(diff) < 2.0F) {
            return angle + diff * 0.15F;
        }
        return angle;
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
        private Vec3 axisX = new Vec3(1.0D, 0.0D, 0.0D);
        private Vec3 axisY = new Vec3(0.0D, 1.0D, 0.0D);
        private Vec3 axisZ = new Vec3(0.0D, 0.0D, 1.0D);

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

    private static final class OBB {
        private final Vec3 center;
        private final Vec3[] axis;
        private final double[] half;

        private OBB(Vec3 center, Vec3[] axis, double[] half) {
            this.center = center;
            this.axis = axis;
            this.half = half;
        }

        private AABB bounds() {
            double ex = half[0] * Math.abs(axis[0].x) + half[1] * Math.abs(axis[1].x) + half[2] * Math.abs(axis[2].x);
            double ey = half[0] * Math.abs(axis[0].y) + half[1] * Math.abs(axis[1].y) + half[2] * Math.abs(axis[2].y);
            double ez = half[0] * Math.abs(axis[0].z) + half[1] * Math.abs(axis[1].z) + half[2] * Math.abs(axis[2].z);
            return new AABB(center.x - ex, center.y - ey, center.z - ez, center.x + ex, center.y + ey, center.z + ez);
        }
    }

    private record Contact(Vec3 normal, double depth, Vec3 point) {
    }

    private record AxisProjection(double overlap, double obbExtent, Vec3 normal) {
    }
}
