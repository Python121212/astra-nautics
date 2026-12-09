package com.astranautics;

import com.astranautics.registry.ModBlocks;
import com.astranautics.registry.ModCreativeTabs;
import com.astranautics.registry.ModEntityTypes;
import com.astranautics.registry.ModMenuTypes;
import com.mojang.logging.LogUtils;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;

@Mod(AstraNautics.MOD_ID)
public class AstraNautics {
    public static final String MOD_ID = "astranautics";
    public static final Logger LOGGER = LogUtils.getLogger();

    public AstraNautics() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();

        ModBlocks.register(modEventBus);
        ModEntityTypes.register(modEventBus);
        ModMenuTypes.register(modEventBus);
        ModCreativeTabs.register(modEventBus);

        modEventBus.addListener(this::commonSetup);
        MinecraftForge.EVENT_BUS.register(this);

        LOGGER.info("[Astra Nautics] Mod initialized.");
    }

    private void commonSetup(final FMLCommonSetupEvent event) {
        LOGGER.info("[Astra Nautics] Common setup complete.");
    }
}
