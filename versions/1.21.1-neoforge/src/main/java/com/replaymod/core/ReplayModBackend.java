package com.replaymod.core;

import com.replaymod.core.utils.Restrictions;
import com.replaymod.render.utils.FlawlessFrames;
import net.minecraft.SharedConstants;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.util.function.Consumer;
import java.util.function.Function;

import static com.replaymod.core.ReplayMod.MOD_ID;

@Mod(value = MOD_ID, dist = Dist.CLIENT)
public class ReplayModBackend {
    private static final Logger LOGGER = LogManager.getLogger();

    private ReplayMod mod;

    public ReplayModBackend(IEventBus modBus) {
        modBus.addListener(RegisterPayloadHandlersEvent.class, this::registerPayloads);
        modBus.addListener(RegisterKeyMappingsEvent.class, this::init);
    }

    // NeoForge constructs mods on a worker thread, but the ReplayMod scheduler must be created on the main thread.
    // NeoForge posts this event on the main thread, once, before it reads the key bindings from the options file.
    private void init(RegisterKeyMappingsEvent event) {
        mod = new ReplayMod(this);
        mod.initModules();
        for (KeyBindingRegistry.Binding binding : mod.getKeyBindingRegistry().getBindings().values()) {
            event.register(binding.keyBinding);
        }
        registerSodiumFlawlessFrames();

        String smokeTestOutput = System.getProperty(SmokeTest.PROPERTY);
        if (smokeTestOutput != null) {
            new SmokeTest(mod, new File(smokeTestOutput)).register();
        }
    }

    // On Fabric, Sodium passes its Flawless Frames hook to the mod through an entrypoint. NeoForge has no
    // entrypoints, so the mod reads the hook from Sodium by reflection.
    @SuppressWarnings("unchecked")
    private void registerSodiumFlawlessFrames() {
        if (!isModLoaded("sodium")) {
            return;
        }
        try {
            Class<?> sodium = Class.forName("net.caffeinemc.mods.sodium.client.util.FlawlessFrames");
            FlawlessFrames.registerConsumer(
                    (Function<String, Consumer<Boolean>>) sodium.getMethod("getProvider").invoke(null));
        } catch (ReflectiveOperationException | LinkageError e) {
            LOGGER.warn("Sodium has no Flawless Frames hook. Rendering stays off while Sodium is installed.", e);
        }
    }

    // The mod reads the restrictions from the recorded packets, see PacketListener and FullReplaySender. The
    // registration only tells the server that this client knows the channel.
    private void registerPayloads(RegisterPayloadHandlersEvent event) {
        event.registrar(MOD_ID)
                .optional()
                .commonToClient(Restrictions.ID, Restrictions.CODEC, (payload, context) -> {});
    }

    // Mixin classes call this method, because Mixin cannot load the SecureJar class which a direct call would name.
    public static java.nio.file.Path getModRootPath() {
        return net.neoforged.fml.loading.LoadingModList.get().getModFileById(MOD_ID).getFile().getSecureJar().getRootPath();
    }

    public String getVersion() {
        return ModList.get().getModContainerById(MOD_ID)
                .orElseThrow(IllegalStateException::new)
                .getModInfo().getVersion().toString();
    }

    public String getMinecraftVersion() {
        return SharedConstants.getCurrentVersion().getName();
    }

    public boolean isModLoaded(String id) {
        return ModList.get().isLoaded(id.toLowerCase());
    }
}
