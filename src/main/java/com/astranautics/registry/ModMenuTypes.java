package com.astranautics.registry;

import com.astranautics.AstraNautics;
import com.astranautics.content.assembler.PhysicsAssemblerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraftforge.common.extensions.IForgeMenuType;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public class ModMenuTypes {
    public static final DeferredRegister<MenuType<?>> MENUS =
            DeferredRegister.create(ForgeRegistries.MENU_TYPES, AstraNautics.MOD_ID);

    public static final RegistryObject<MenuType<PhysicsAssemblerMenu>> PHYSICS_ASSEMBLER =
            MENUS.register("physics_assembler", () -> IForgeMenuType.create(PhysicsAssemblerMenu::new));

    public static void register(IEventBus eventBus) {
        MENUS.register(eventBus);
    }
}
