package com.quickrec;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.Connection;

import java.io.BufferedOutputStream;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

public class WorldTap extends ChannelDuplexHandler {
    private static final String NAME = "quickrec_tap";

    private static volatile boolean active = false;
    private static BlockingQueue<byte[]> queue;
    private static Thread writer;
    private static Path folder;
    private static Channel channel;
    private static long startMillis;
    private static final AtomicLong captured = new AtomicLong();
    private static final AtomicLong dropped = new AtomicLong();
    private static final AtomicLong rawBytes = new AtomicLong();

    // Start capturing the incoming network data. Call right after the input recorder has started.
    public static synchronized void start(Minecraft mc) {
        if (active || mc.player == null) return;
        try {
            Object listener = findFieldOfType(mc.player, ClientPacketListener.class);
            if (listener == null) { log("no ClientPacketListener found"); return; }
            Object conn = findFieldOfType(listener, Connection.class);
            if (conn == null) { log("no Connection found"); return; }
            channel = (Channel) findFieldOfType(conn, Channel.class);
            if (channel == null) { log("no Channel found"); return; }

            ChannelPipeline pipeline = channel.pipeline();
            if (pipeline.get(NAME) != null) pipeline.remove(NAME);

            String target = null;
            for (String n : pipeline.names()) {
                if (n.equals("decoder") || n.equals("inbound_config")) { target = n; break; }
            }
            log("pipeline: " + pipeline.names());
            if (target == null) { log("no decoder in pipeline, world capture off"); return; }

            folder = latestRecordingFolder();
            if (folder == null) { log("no recording folder found"); return; }

            queue = new LinkedBlockingQueue<>(20000);
            captured.set(0);
            dropped.set(0);
            rawBytes.set(0);
            startMillis = System.currentTimeMillis();
            active = true;

            final Path file = folder.resolve("world.bin.gz");
            final BlockingQueue<byte[]> q = queue;
            writer = new Thread(() -> writeLoop(file, q), "QuickRec-WorldWriter");
            writer.setPriority(Thread.MIN_PRIORITY);
            writer.setDaemon(true);
            writer.start();

            pipeline.addBefore(target, NAME, new WorldTap());
            log("world capture started before '" + target + "'");
        } catch (Throwable t) {
            active = false;
            t.printStackTrace();
        }
    }

    public static synchronized void end() {
        if (!active) return;
        active = false;
        try {
            if (channel != null && channel.pipeline().get(NAME) != null) {
                channel.pipeline().remove(NAME);
            }
            if (writer != null) writer.join(8000);
            if (folder != null) {
                String note = "packets=" + captured.get()
                        + "\ndropped=" + dropped.get()
                        + "\nraw_bytes=" + rawBytes.get()
                        + "\nseconds=" + (System.currentTimeMillis() - startMillis) / 1000 + "\n";
                Files.writeString(folder.resolve("world-notes.txt"), note, StandardCharsets.UTF_8);
            }
        } catch (Throwable t) {
            t.printStackTrace();
        }
        channel = null;
    }

    private static Path latestRecordingFolder() throws Exception {
        Path dir = FabricLoader.getInstance().getGameDir().resolve("quickrec").resolve("recordings");
        if (!Files.isDirectory(dir)) return null;
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isDirectory)
                    .max(Comparator.comparing(p -> p.getFileName().toString()))
                    .orElse(null);
        }
    }

    private static void writeLoop(Path file, BlockingQueue<byte[]> q) {
        try (GZIPOutputStream out = new GZIPOutputStream(
                new BufferedOutputStream(Files.newOutputStream(file), 1 << 16), 1 << 16) {
            { def.setLevel(Deflater.BEST_SPEED); }
        }) {
            while (active || !q.isEmpty()) {
                byte[] rec = q.poll(200, TimeUnit.MILLISECONDS);
                if (rec != null) out.write(rec);
            }
            out.finish();
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    private static void log(String s) {
        System.err.println("[QuickRec] " + s);
    }

    private static Object findFieldOfType(Object obj, Class<?> type) throws Exception {
        for (Class<?> c = obj.getClass(); c != null; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (type.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    return f.get(obj);
                }
            }
        }
        return null;
    }

    // Each record: 8 bytes time (ms since start), 4 bytes length, then the raw packet bytes.
    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (active && msg instanceof ByteBuf buf) {
            try {
                int len = buf.readableBytes();
                ByteBuffer bb = ByteBuffer.allocate(12 + len);
                bb.putLong(System.currentTimeMillis() - startMillis);
                bb.putInt(len);
                buf.getBytes(buf.readerIndex(), bb.array(), 12, len);
                if (queue.offer(bb.array())) {
                    captured.incrementAndGet();
                    rawBytes.addAndGet(len);
                } else {
                    dropped.incrementAndGet();
                }
            } catch (Throwable ignored) {
            }
        }
        ctx.fireChannelRead(msg);
    }
}
