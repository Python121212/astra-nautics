package com.astranautics.registry;

import com.astranautics.AstraNautics;
import com.astranautics.content.ship.ShipEntity;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public class ModEntityTypes {
    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, AstraNautics.MOD_ID);

    public static final RegistryObject<EntityType<ShipEntity>> SHIP =
            ENTITY_TYPES.register("ship",
                    () -> EntityType.Builder.<ShipEntity>of(ShipEntity::new, MobCategory.MISC)
                            .sized(0.5F, 0.5F)
                            .clientTrackingRange(10)
                            .updateInterval(1)
                            .fireImmune()
                            .build(new ResourceLocation(AstraNautics.MOD_ID, "ship").toString()));

    public static void register(IEventBus eventBus) {
        ENTITY_TYPES.register(eventBus);
    }
}
