package com.quickrec;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Method;

public class QuickRecClient implements ClientModInitializer {
    public static final Recorder RECORDER = new Recorder();
    private boolean f9WasDown = false;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
        ClientLifecycleEvents.CLIENT_STOPPING.register(c -> stopAll());

        // Keep the world-join packets in memory (cleared on leaving the world)
        ClientConfigurationConnectionEvents.INIT.register((handler, client) -> JoinBuffer.attach(handler));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> JoinBuffer.finish());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> JoinBuffer.clear());

        // "Recordings" button on the title screen
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (screen instanceof TitleScreen) {
                Button b = Button.builder(Component.literal("Recordings"),
                                btn -> client.gui.setScreen(new RecordingsScreen(screen)))
                        .bounds(scaledWidth - 110, 10, 100, 20)
                        .build();
                addWidgetToScreen(screen, b);
            }
        });
    }

    private static void addWidgetToScreen(Screen screen, Object widget) {
        try {
            for (Method m : Screen.class.getDeclaredMethods()) {
                if (m.getName().equals("addRenderableWidget") && m.getParameterCount() == 1) {
                    m.setAccessible(true);
                    m.invoke(screen, widget);
                    return;
                }
            }
            System.err.println("[QuickRec] addRenderableWidget not found");
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static void stopAll() {
        WorldTap.end();
        RECORDER.stop();
    }

    private void onTick(Minecraft mc) {
        long window = GLFW.glfwGetCurrentContext();
        boolean down = window != 0L
                && GLFW.glfwGetKey(window, GLFW.GLFW_KEY_F9) == GLFW.GLFW_PRESS;
        if (down && !f9WasDown) {
            toggle(mc);
        }
        f9WasDown = down;

        WorldTap.tick(mc);
         ReplayServer.tickCamera(mc);

        if (RECORDER.isRecording()) {
            if (mc.player == null) {
                stopAll();
            } else {
                RECORDER.tick(mc);
            }
        }
    }

    private void toggle(Minecraft mc) {
        if (mc.player == null) return;
        if (RECORDER.isRecording()) {
            stopAll();
            notifyPlayer(mc, "Recording saved");
        } else {
            RECORDER.start();
            WorldTap.start(mc);
            notifyPlayer(mc, "Recording started");
        }
    }

    private void notifyPlayer(Minecraft mc, String text) {
        mc.gui.hud.setOverlayMessage(Component.literal(text), false);
    }
}
