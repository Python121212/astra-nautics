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
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.entity.IEntityAdditionalSpawnData;
import net.minecraftforge.network.NetworkHooks;

import java.util.Map;

public class ShipEntity extends Entity implements IEntityAdditionalSpawnData {
    private ShipStructure structure = new ShipStructure();
    private boolean onGroundShip = false;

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
        // Structure is synced via spawn data; no per-tick synced fields needed yet.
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
        }

        this.refreshBoundingBox();
    }

    public void refreshBoundingBox() {
        if (this.structure == null || this.structure.isEmpty()) {
            return;
        }

        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;

        for (BlockPos pos : this.structure.getBlocks().keySet()) {
            if (pos.getX() < minX) minX = pos.getX();
            if (pos.getY() < minY) minY = pos.getY();
            if (pos.getZ() < minZ) minZ = pos.getZ();
            if (pos.getX() + 1 > maxX) maxX = pos.getX() + 1;
            if (pos.getY() + 1 > maxY) maxY = pos.getY() + 1;
            if (pos.getZ() + 1 > maxZ) maxZ = pos.getZ() + 1;
        }

        Vec3 p = this.position();
        this.setBoundingBox(new AABB(
                p.x + minX, p.y + minY, p.z + minZ,
                p.x + maxX, p.y + maxY, p.z + maxZ
        ));
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (this.level().isClientSide) {
            return InteractionResult.SUCCESS;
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
        this.refreshBoundingBox();
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.put("structure", this.structure.save());
        tag.putBoolean("onGroundShip", this.onGroundShip);
    }

    @Override
    public void writeSpawnData(FriendlyByteBuf buffer) {
        CompoundTag tag = new CompoundTag();
        tag.put("structure", this.structure.save());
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
}
