package me.cortex.voxy.client;

import me.cortex.voxy.client.core.gl.Capabilities;
import me.cortex.voxy.client.core.gpu.RenderBackend;
import me.cortex.voxy.client.core.gpu.RenderBackendFactory;
import me.cortex.voxy.client.core.rendering.util.SharedIndexBuffer;
import me.cortex.voxy.common.Logger;
import me.cortex.voxy.commonImpl.VoxyCommon;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileLock;
import java.nio.channels.NonWritableChannelException;
import java.util.HashSet;
import java.util.function.Consumer;
import java.util.function.Function;

public class VoxyClient implements ClientModInitializer {
    private static final HashSet<String> FREX = new HashSet<>();
    private static FileLock EXCLUSIVE_LOCK;
    public static void initVoxyClient() {
        Capabilities.init();//Ensure clinit is called

        if (Capabilities.INSTANCE.hasBrokenDepthSampler) {
            Logger.error("AMD broken depth sampler detected, voxy does not work correctly and has been disabled, this will hopefully be fixed in the future");
        }

        RenderBackend backend = RenderBackendFactory.get();
        Logger.info("Render backend: " + backend.getType()
                + " (compute=" + backend.hasCompute()
                + ", indirectParameters=" + backend.hasIndirectParameters() + ")");

        boolean systemSupported = backend.hasCompute() && backend.hasIndirectParameters() && !Capabilities.INSTANCE.hasBrokenDepthSampler;
        if (!systemSupported) {
             Logger.error("Voxy is unsupported on your system.");
        }

        if (systemSupported && System.getProperty("voxy.exclusiveLock", "false").equalsIgnoreCase("true")) {
            //Try acquire the lock file
            var vf = Minecraft.getInstance().gameDirectory.toPath().resolve(".voxy");
            if (!vf.toFile().isDirectory()) {
                vf.toFile().mkdir();
            }
            try {
                FileOutputStream fis = new FileOutputStream(vf.resolve("voxy.lock").toFile());
                EXCLUSIVE_LOCK = fis.getChannel().lock(0, Long.MAX_VALUE, false);
            } catch (NonWritableChannelException | IOException e) {
                //If some error write to log and unsupport
                Logger.error("Failed to acquire exclusive voxy lock file, mod will be disabled");
                systemSupported = false;
            }
        }

        if (systemSupported && backend.getType() != me.cortex.voxy.client.core.gpu.BackendType.OPENGL) {
            Logger.info("Enabling Voxy on " + backend.getType()
                    + "; LOD output will be composited through IOSurface");
        }

        if (systemSupported) {

            SharedIndexBuffer.INSTANCE.id();

            VoxyCommon.setInstanceFactory(VoxyClientInstance::new);

            if (!Capabilities.INSTANCE.subgroup) {
                Logger.warn("GPU does not support subgroup operations, expect some performance degradation");
            }

        }
    }

    @Override
    public void onInitializeClient() {
        DebugEntries.init();

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            if (VoxyCommon.isAvailable()) {
                dispatcher.register(VoxyCommands.register());
            }
        });

        // Test-only capture aid.  When VOXY_AUTO_SCREENSHOT=<seconds> is set,
        // ask Minecraft to save its own framebuffer periodically.  This avoids
        // accidentally capturing a different Java window when more than one
        // development instance exists; normal launches never register it.
        String autoShot = System.getenv("VOXY_AUTO_SCREENSHOT");
        if (autoShot != null && !autoShot.isBlank()) {
            int parsedInterval;
            try {
                parsedInterval = Math.max(2, Integer.parseInt(autoShot.trim()));
            } catch (NumberFormatException error) {
                parsedInterval = 10;
            }
            final long intervalNanos = parsedInterval * 1_000_000_000L;
            final long[] lastCaptureNanos = {System.nanoTime()};
            net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(client -> {
                if (client.level == null || client.getMainRenderTarget() == null) return;
                long now = System.nanoTime();
                if (now - lastCaptureNanos[0] < intervalNanos) return;
                lastCaptureNanos[0] = now;
                net.minecraft.client.Screenshot.grab(client.gameDirectory,
                        client.getMainRenderTarget(), component -> {});
            });
            Logger.info("VOXY_AUTO_SCREENSHOT active: every " + parsedInterval + "s");
        }

        // Deterministic visual-test lighting. This is deliberately gated by
        // an environment variable and never runs in a packaged/user launch.
        // It lets automated framebuffer captures compare the LOD handoff and
        // antialiasing without relying on keyboard focus or the day cycle.
        if ("1".equals(System.getenv("VOXY_AUTO_DAY"))) {
            final boolean[] applied = {false};
            net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(client -> {
                if (applied[0] || client.level == null || client.getConnection() == null) return;
                client.getConnection().sendCommand("time set day");
                client.getConnection().sendCommand("weather clear");
                applied[0] = true;
            });
            Logger.info("VOXY_AUTO_DAY active: day/clear commands will be applied once");
        }

        // Development-only lifecycle stress test. It deliberately uses server
        // commands instead of synthesized keyboard input, so the test cannot
        // target the wrong window when validating Metal resource recreation.
        if ("1".equals(System.getenv("VOXY_AUTO_DIMENSION_CYCLE"))) {
            final int[] phase = {0};
            final long[] phaseStartNanos = {0};
            net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(client -> {
                if (client.level == null || client.getConnection() == null) return;
                long now = System.nanoTime();
                if (phase[0] == 0) {
                    phase[0] = 1;
                    phaseStartNanos[0] = now;
                    return;
                }
                if (phase[0] > 3 || now - phaseStartNanos[0] < 12_000_000_000L) return;
                String command = switch (phase[0]) {
                    case 1 -> "execute in minecraft:the_nether run tp @s 0 96 0";
                    case 2 -> "execute in minecraft:the_end run tp @s 100 96 0";
                    case 3 -> "execute in minecraft:overworld run tp @s 118 103 -170";
                    default -> throw new IllegalStateException("Unexpected dimension-test phase");
                };
                client.getConnection().sendCommand(command);
                Logger.info("VOXY_AUTO_DIMENSION_CYCLE phase " + phase[0] + ": /" + command);
                phase[0]++;
                phaseStartNanos[0] = now;
            });
            Logger.info("VOXY_AUTO_DIMENSION_CYCLE active: overworld -> nether -> end -> overworld");
        }

        FabricLoader.getInstance()
                .getEntrypoints("frex_flawless_frames", Consumer.class)
                .forEach(api -> ((Consumer<Function<String,Consumer<Boolean>>>)api).accept(name->active->{if (active) {
                    FREX.add(name);
                } else {
                    FREX.remove(name);
                }}));
    }

    public static boolean isFrexActive() {
        return !FREX.isEmpty();
    }

    public static int getOcclusionDebugState() {
        return 0;
    }

    public static boolean disableSodiumChunkRender() {
        return false;// getOcclusionDebugState() != 0;
    }
}
