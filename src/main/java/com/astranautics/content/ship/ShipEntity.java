package com.astranautics.content.ship;

import com.astranautics.AstraNautics;
import com.astranautics.content.assembler.PhysicsAssemblerMenu;
import com.astranautics.registry.ModEntityTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.core.Direction;
import net.minecraftforge.entity.IEntityAdditionalSpawnData;
import net.minecraftforge.network.NetworkHooks;

import java.util.List;
import java.util.Map;

public class ShipEntity extends Entity implements IEntityAdditionalSpawnData {
    private static final EntityDataAccessor<Float> DATA_ROT_PITCH = SynchedEntityData.defineId(ShipEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_ROT_YAW = SynchedEntityData.defineId(ShipEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_ROT_ROLL = SynchedEntityData.defineId(ShipEntity.class, EntityDataSerializers.FLOAT);

    private ShipStructure structure = new ShipStructure();
    private boolean onGroundShip = false;
    private Vec3 angularVelocity = Vec3.ZERO; // degrees per tick (pitch, yaw, roll)

    public ShipEntity(EntityType<?> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setNoGravity(true);
    }

    public ShipEntity(Level level, ShipStructure structure, Vec3 position) {
        this(ModEntityTypes.SHIP.get(), level);
        this.structure = structure;
        this.setPos(position.x, position.y, position.z);
        this.setDeltaMovement(Vec3.ZERO);
        this.refreshBoundingBox();
    }

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_ROT_PITCH, 0.0F);
        this.entityData.define(DATA_ROT_YAW, 0.0F);
        this.entityData.define(DATA_ROT_ROLL, 0.0F);
    }

    @Override
    public void tick() {
        this.xo = this.getX();
        this.yo = this.getY();
        this.zo = this.getZ();
        super.tick();

        if (this.structure == null || this.structure.isEmpty()) {
            if (!this.level().isClientSide) {
                this.discard();
            }
            return;
        }

        if (!this.level().isClientSide) {
            ShipPhysics.tick(this);
            this.collideWithNearbyEntities();
        }

        this.refreshBoundingBox();
    }

    public void refreshBoundingBox() {
        if (this.structure == null || this.structure.isEmpty()) {
            return;
        }

        Vec3 origin = this.position();
        Vec3 com = this.structure.getCenterOfMass();
        float pitch = this.getShipRotPitch();
        float yaw = this.getShipRotYaw();
        float roll = this.getShipRotRoll();
        Vec3 axisX = rotateLocalStatic(new Vec3(1.0D, 0.0D, 0.0D), pitch, yaw, roll);
        Vec3 axisY = rotateLocalStatic(new Vec3(0.0D, 1.0D, 0.0D), pitch, yaw, roll);
        Vec3 axisZ = rotateLocalStatic(new Vec3(0.0D, 0.0D, 1.0D), pitch, yaw, roll);

        double ex = 0.5D * (Math.abs(axisX.x) + Math.abs(axisY.x) + Math.abs(axisZ.x));
        double ey = 0.5D * (Math.abs(axisX.y) + Math.abs(axisY.y) + Math.abs(axisZ.y));
        double ez = 0.5D * (Math.abs(axisX.z) + Math.abs(axisY.z) + Math.abs(axisZ.z));

        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;

        for (BlockPos pos : this.structure.getBlocks().keySet()) {
            double lx = pos.getX() + 0.5D - com.x;
            double ly = pos.getY() + 0.5D - com.y;
            double lz = pos.getZ() + 0.5D - com.z;
            Vec3 center = origin.add(com).add(axisX.scale(lx)).add(axisY.scale(ly)).add(axisZ.scale(lz));
            minX = Math.min(minX, center.x - ex);
            minY = Math.min(minY, center.y - ey);
            minZ = Math.min(minZ, center.z - ez);
            maxX = Math.max(maxX, center.x + ex);
            maxY = Math.max(maxY, center.y + ey);
            maxZ = Math.max(maxZ, center.z + ez);
        }

        this.setBoundingBox(new AABB(minX, minY, minZ, maxX, maxY, maxZ).inflate(0.02D));
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (this.level().isClientSide) {
            return InteractionResult.SUCCESS;
        }

        // Sneak-right-click: quick disassemble.
        if (player.isSecondaryUseActive()) {
            this.disassemble();
            return InteractionResult.CONSUME;
        }

        if (player instanceof ServerPlayer serverPlayer) {
            NetworkHooks.openScreen(serverPlayer,
                    new SimpleMenuProvider(
                            (windowId, inv, p) -> new PhysicsAssemblerMenu(windowId, inv, this.getId()),
                            Component.translatable("gui.astranautics.physics_assembler")),
                    buf -> {
                        buf.writeEnum(PhysicsAssemblerMenu.Mode.SHIP);
                        buf.writeBlockPos(BlockPos.ZERO);
                        buf.writeVarInt(this.getId());
                        buf.writeBoolean(true);
                    });
        }

        return InteractionResult.CONSUME;
    }

    @Override
    public InteractionResult interactAt(Player player, Vec3 vec, InteractionHand hand) {
        return this.interact(player, hand);
    }

    public void disassemble() {
        if (this.level().isClientSide || this.isRemoved()) {
            return;
        }

        if (this.structure == null || this.structure.isEmpty()) {
            this.discard();
            return;
        }

        BlockPos origin = BlockPos.containing(this.position());
        for (Map.Entry<BlockPos, BlockState> entry : this.structure.getBlocks().entrySet()) {
            BlockPos worldPos = origin.offset(entry.getKey());
            BlockState existing = this.level().getBlockState(worldPos);
            if (existing.canBeReplaced()) {
                this.level().setBlock(worldPos, entry.getValue(), 3);
            } else {
                Block.dropResources(entry.getValue(), this.level(), worldPos);
            }
        }

        AstraNautics.LOGGER.info("[Astra Nautics] Disassembled ship entity {} ({} blocks) at {}.", this.getId(), this.structure.size(), origin);
        this.discard();
    }

    @Override
    public boolean isPickable() {
        return !this.isRemoved();
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (this.level().isClientSide || this.isRemoved()) {
            return false;
        }

        Entity attacker = source.getEntity();
        if (attacker instanceof Player player && player.isSecondaryUseActive()) {
            this.disassemble();
            return true;
        }
        if (attacker != null) {
            Vec3 push = attacker.getLookAngle().normalize().scale(0.22D);
            if (push.lengthSqr() < 1.0E-6D) {
                push = this.position().subtract(attacker.position());
                if (push.lengthSqr() < 1.0E-6D) {
                    push = new Vec3(0.0D, 0.0D, 0.12D);
                } else {
                    push = push.normalize().scale(0.22D);
                }
            }
            double pushY = Math.max(0.08D, Math.min(0.30D, push.y + 0.12D));
            this.setDeltaMovement(this.getDeltaMovement().add(push.x, pushY, push.z));

            // Angular impulse: make the ship tip/roll when hit.
            Vec3 ang = this.getAngularVelocity();
            double spinPitch = -push.z * 10.0D;
            double spinRoll = push.x * 10.0D;
            double spinYaw = (push.x - push.z) * 2.0D;
            this.setAngularVelocity(ang.add(spinPitch, spinYaw, spinRoll));

            this.playShipHitSound();
            this.hasImpulse = true;
            return true;
        }

        if (source.isIndirect()) {
            return false;
        }

        // Generic hit/punch fallback.
        this.setDeltaMovement(this.getDeltaMovement().add(0.0D, 0.10D, 0.0D));
        this.setAngularVelocity(this.getAngularVelocity().add(4.0D, 0.0D, 2.0D));
        this.playShipHitSound();
        this.hasImpulse = true;
        return true;
    }

    private void collideWithNearbyEntities() {
        if (this.structure == null || this.structure.isEmpty()) {
            return;
        }

        AABB shipBox = this.getBoundingBox().inflate(0.8D);
        List<Entity> entities = this.level().getEntities(this, shipBox, e -> e.isAlive() && !e.isSpectator() && !(e instanceof ShipEntity));
        if (entities.isEmpty()) {
            return;
        }

        ShipCollisionShape shape = buildCollisionShape();
        for (Entity entity : entities) {
            collideEntityWithShipBlocks(entity, shape);
        }
    }

    private void collideEntityWithShipBlocks(Entity entity, ShipCollisionShape shape) {
        AABB entityBox = entity.getBoundingBox();
        List<BlockPos> hull = this.structure.getHullBlocks();

        // Multiple passes help with corners/edges.
        for (int pass = 0; pass < 3; pass++) {
            boolean moved = false;
            for (BlockPos rel : hull) {
                AABB blockBox = shape.worldAabb(rel);

                if (!blockBox.intersects(entityBox)) {
                    continue;
                }

                double overlapX1 = blockBox.maxX - entityBox.minX; // push +X
                double overlapX2 = entityBox.maxX - blockBox.minX; // push -X
                double overlapY1 = blockBox.maxY - entityBox.minY; // push +Y
                double overlapY2 = entityBox.maxY - blockBox.minY; // push -Y
                double overlapZ1 = blockBox.maxZ - entityBox.minZ; // push +Z
                double overlapZ2 = entityBox.maxZ - blockBox.minZ; // push -Z

                double minX = Math.min(overlapX1, overlapX2);
                double minY = Math.min(overlapY1, overlapY2);
                double minZ = Math.min(overlapZ1, overlapZ2);

                if (minY <= minX && minY <= minZ) {
                    if (overlapY1 < overlapY2) {
                        entity.setPos(entity.getX(), entity.getY() + overlapY1, entity.getZ());
                        entity.setOnGround(true);
                        entity.fallDistance = 0.0F;
                        Vec3 dv = entity.getDeltaMovement();
                        if (dv.y < 0.0D) {
                            entity.setDeltaMovement(dv.x, 0.0D, dv.z);
                        }
                    } else {
                        entity.setPos(entity.getX(), entity.getY() - overlapY2, entity.getZ());
                        Vec3 dv = entity.getDeltaMovement();
                        if (dv.y > 0.0D) {
                            entity.setDeltaMovement(dv.x, 0.0D, dv.z);
                        }
                    }
                } else if (minX <= minZ) {
                    if (overlapX1 < overlapX2) {
                        entity.setPos(entity.getX() + overlapX1, entity.getY(), entity.getZ());
                    } else {
                        entity.setPos(entity.getX() - overlapX2, entity.getY(), entity.getZ());
                    }
                    entity.setDeltaMovement(0.0D, entity.getDeltaMovement().y, entity.getDeltaMovement().z);
                    entity.hurtMarked = true;
                } else {
                    if (overlapZ1 < overlapZ2) {
                        entity.setPos(entity.getX(), entity.getY(), entity.getZ() + overlapZ1);
                    } else {
                        entity.setPos(entity.getX(), entity.getY(), entity.getZ() - overlapZ2);
                    }
                    entity.setDeltaMovement(entity.getDeltaMovement().x, entity.getDeltaMovement().y, 0.0D);
                    entity.hurtMarked = true;
                }

                entityBox = entity.getBoundingBox();
                moved = true;
            }
            if (!moved) {
                break;
            }
        }
    }

    private ShipCollisionShape buildCollisionShape() {
        Vec3 origin = this.position();
        Vec3 com = this.structure.getCenterOfMass();
        float pitch = this.getShipRotPitch();
        float yaw = this.getShipRotYaw();
        float roll = this.getShipRotRoll();
        Vec3 axisX = rotateLocalStatic(new Vec3(1.0D, 0.0D, 0.0D), pitch, yaw, roll);
        Vec3 axisY = rotateLocalStatic(new Vec3(0.0D, 1.0D, 0.0D), pitch, yaw, roll);
        Vec3 axisZ = rotateLocalStatic(new Vec3(0.0D, 0.0D, 1.0D), pitch, yaw, roll);
        double ex = 0.5D * (Math.abs(axisX.x) + Math.abs(axisY.x) + Math.abs(axisZ.x));
        double ey = 0.5D * (Math.abs(axisX.y) + Math.abs(axisY.y) + Math.abs(axisZ.y));
        double ez = 0.5D * (Math.abs(axisX.z) + Math.abs(axisY.z) + Math.abs(axisZ.z));
        return new ShipCollisionShape(origin, com, axisX, axisY, axisZ, ex, ey, ez);
    }

    private static Vec3 rotateLocalStatic(Vec3 v, float pitchDeg, float yawDeg, float rollDeg) {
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

    private record ShipCollisionShape(Vec3 origin, Vec3 com, Vec3 axisX, Vec3 axisY, Vec3 axisZ,
                                      double ex, double ey, double ez) {
        private AABB worldAabb(BlockPos rel) {
            double lx = rel.getX() + 0.5D - com.x;
            double ly = rel.getY() + 0.5D - com.y;
            double lz = rel.getZ() + 0.5D - com.z;
            Vec3 center = origin.add(com).add(axisX.scale(lx)).add(axisY.scale(ly)).add(axisZ.scale(lz));
            return new AABB(center.x - ex, center.y - ey, center.z - ez,
                    center.x + ex, center.y + ey, center.z + ez);
        }
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;
    }

    @Override
    public AABB getBoundingBoxForCulling() {
        AABB box = this.getBoundingBox();
        return box.getSize() > 0.0D ? box : super.getBoundingBoxForCulling();
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        if (tag.contains("structure")) {
            this.structure = ShipStructure.load(tag.getCompound("structure"));
        }
        this.onGroundShip = tag.getBoolean("onGroundShip");
        this.setShipRotPitch(tag.getFloat("rotPitch"));
        this.setShipRotYaw(tag.getFloat("rotYaw"));
        this.setShipRotRoll(tag.getFloat("rotRoll"));
        this.angularVelocity = new Vec3(tag.getDouble("angVelX"), tag.getDouble("angVelY"), tag.getDouble("angVelZ"));
        this.refreshBoundingBox();
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.put("structure", this.structure.save());
        tag.putBoolean("onGroundShip", this.onGroundShip);
        tag.putFloat("rotPitch", this.getShipRotPitch());
        tag.putFloat("rotYaw", this.getShipRotYaw());
        tag.putFloat("rotRoll", this.getShipRotRoll());
        tag.putDouble("angVelX", this.angularVelocity.x);
        tag.putDouble("angVelY", this.angularVelocity.y);
        tag.putDouble("angVelZ", this.angularVelocity.z);
    }

    @Override
    public void writeSpawnData(FriendlyByteBuf buffer) {
        CompoundTag tag = new CompoundTag();
        tag.put("structure", this.structure.save());
        tag.putFloat("rotPitch", this.getShipRotPitch());
        tag.putFloat("rotYaw", this.getShipRotYaw());
        tag.putFloat("rotRoll", this.getShipRotRoll());
        buffer.writeNbt(tag);
    }

    @Override
    public void readSpawnData(FriendlyByteBuf additionalData) {
        CompoundTag tag = additionalData.readNbt();
        if (tag != null && tag.contains("structure")) {
            this.structure = ShipStructure.load(tag.getCompound("structure"));
        } else {
            this.structure = new ShipStructure();
        }
        if (tag != null) {
            this.setShipRotPitch(tag.getFloat("rotPitch"));
            this.setShipRotYaw(tag.getFloat("rotYaw"));
            this.setShipRotRoll(tag.getFloat("rotRoll"));
        }
        this.refreshBoundingBox();
    }

    @Override
    public Packet<ClientGamePacketListener> getAddEntityPacket() {
        return NetworkHooks.getEntitySpawningPacket(this);
    }

    public ShipStructure getStructure() {
        return this.structure;
    }

    public void setStructure(ShipStructure structure) {
        this.structure = structure;
        this.refreshBoundingBox();
    }

    public boolean isOnGroundShip() {
        return this.onGroundShip;
    }

    public void setOnGroundShip(boolean onGroundShip) {
        this.onGroundShip = onGroundShip;
    }

    public float getShipRotPitch() {
        return this.entityData.get(DATA_ROT_PITCH);
    }

    public float getShipRotYaw() {
        return this.entityData.get(DATA_ROT_YAW);
    }

    public float getShipRotRoll() {
        return this.entityData.get(DATA_ROT_ROLL);
    }

    public void setShipRotPitch(float value) {
        this.entityData.set(DATA_ROT_PITCH, value);
    }

    public void setShipRotYaw(float value) {
        this.entityData.set(DATA_ROT_YAW, value);
    }

    public void setShipRotRoll(float value) {
        this.entityData.set(DATA_ROT_ROLL, value);
    }

    public Vec3 getAngularVelocity() {
        return this.angularVelocity;
    }

    public void setAngularVelocity(Vec3 angularVelocity) {
        this.angularVelocity = angularVelocity;
    }

    public BlockState getRepresentativeBlockState() {
        for (BlockState state : this.structure.getBlocks().values()) {
            if (!state.isAir()) {
                return state;
            }
        }
        return net.minecraft.world.level.block.Blocks.IRON_BLOCK.defaultBlockState();
    }

    private void playShipHitSound() {
        BlockState state = this.getRepresentativeBlockState();
        BlockPos pos = BlockPos.containing(this.position());
        SoundType soundType = state.getSoundType(this.level(), pos, this);
        this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                soundType.getHitSound(), SoundSource.BLOCKS,
                (soundType.getVolume() + 1.0F) / 2.0F,
                soundType.getPitch() * 0.8F);
    }
}
