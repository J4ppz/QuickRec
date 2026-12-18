package com.quickrec;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public class Recorder {
    private static final int KEYFRAME_EVERY = 100;

    private volatile boolean recording = false;
    private Path folder;
    private BlockingQueue<String> queue;
    private Thread writerThread;
    private long tickCount;
    private long startMillis;
    private String lastInv = "";

    public boolean isRecording() {
        return recording;
    }

    public synchronized void start() {
        if (recording) return;
        try {
            String name = LocalDateTime.now()
                    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
            folder = FabricLoader.getInstance().getGameDir()
                    .resolve("quickrec").resolve("recordings").resolve(name);
            Files.createDirectories(folder);

            queue = new LinkedBlockingQueue<>(20000);
            tickCount = 0;
            lastInv = "";
            startMillis = System.currentTimeMillis();
            recording = true;

            final Path file = folder.resolve("session.jsonl");
            final BlockingQueue<String> q = queue;
            writerThread = new Thread(() -> writeLoop(file, q), "QuickRec-Writer");
            writerThread.setPriority(Thread.MIN_PRIORITY);
            writerThread.setDaemon(true);
            writerThread.start();
        } catch (Exception e) {
            recording = false;
            e.printStackTrace();
        }
    }

    public synchronized void stop() {
        if (!recording) return;
        recording = false;
        try {
            if (writerThread != null) writerThread.join(5000);
            String meta = "{\"startMillis\":" + startMillis
                    + ",\"endMillis\":" + System.currentTimeMillis()
                    + ",\"ticks\":" + tickCount
                    + ",\"format\":1}";
            Files.writeString(folder.resolve("meta.json"), meta, StandardCharsets.UTF_8);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void writeLoop(Path file, BlockingQueue<String> q) {
        try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            int count = 0;
            while (recording || !q.isEmpty()) {
                String line = q.poll(200, TimeUnit.MILLISECONDS);
                if (line == null) {
                    w.flush();
                    continue;
                }
                w.write(line);
                w.write('\n');
                if (++count % 200 == 0) w.flush();
            }
            w.flush();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // Called once per game tick. Never blocks: if the queue is full, the line is dropped.
    public void tick(Minecraft mc) {
        LocalPlayer p = mc.player;
        if (p == null) return;

        long t = tickCount++;
        Inventory inv = p.getInventory();

        StringBuilder invSb = new StringBuilder(128);
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) continue;
            invSb.append(i).append(':')
                 .append(BuiltInRegistries.ITEM.getKey(s.getItem()))
                 .append('*').append(s.getCount()).append(';');
        }
        String invStr = invSb.toString();

        int keys = 0;
        if (mc.options.keyUp.isDown()) keys |= 1;
        if (mc.options.keyLeft.isDown()) keys |= 2;
        if (mc.options.keyDown.isDown()) keys |= 4;
        if (mc.options.keyRight.isDown()) keys |= 8;
        if (mc.options.keyJump.isDown()) keys |= 16;
        if (mc.options.keyShift.isDown()) keys |= 32;
        if (mc.options.keySprint.isDown()) keys |= 64;
        if (mc.options.keyAttack.isDown()) keys |= 128;
        if (mc.options.keyUse.isDown()) keys |= 256;

        // Minecraft 26.2 moved the current screen into gui
        var currentScreen = mc.gui.screen();
        String screen = currentScreen == null ? "" : currentScreen.getClass().getSimpleName();

        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"t\":").append(t)
          .append(",\"ms\":").append(System.currentTimeMillis() - startMillis)
          .append(",\"x\":").append(p.getX())
          .append(",\"y\":").append(p.getY())
          .append(",\"z\":").append(p.getZ())
          .append(",\"yaw\":").append(p.getYRot())
          .append(",\"pitch\":").append(p.getXRot())
          .append(",\"slot\":").append(inv.getSelectedSlot())
          .append(",\"mx\":").append(mc.mouseHandler.xpos())
          .append(",\"my\":").append(mc.mouseHandler.ypos())
          .append(",\"keys\":").append(keys)
          .append(",\"screen\":\"").append(screen).append('"');

        if (!invStr.equals(lastInv) || t % KEYFRAME_EVERY == 0) {
            sb.append(",\"inv\":\"").append(invStr).append('"');
            lastInv = invStr;
        }
        sb.append('}');

        queue.offer(sb.toString());
    }
}
