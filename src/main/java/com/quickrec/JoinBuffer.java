package com.quickrec;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import net.minecraft.network.Connection;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

// Keeps the packets sent while you join a world in memory (a few hundred KB),
// so a recording started later can still be played back.
public class JoinBuffer extends ChannelDuplexHandler {
    private static final String NAME = "quickrec_join";
    private static final int MAX_BYTES = 16 * 1024 * 1024;

    private static final List<byte[]> packets = new ArrayList<>();
    private static int totalBytes = 0;
    private static Channel channel;
    private static volatile boolean buffering = false;

    public static synchronized void attach(Object configListener) {
        try {
            clear();
            Object conn = findFieldOfType(configListener, Connection.class);
            if (conn == null) return;
            Channel ch = (Channel) findFieldOfType(conn, Channel.class);
            if (ch == null) return;

            ChannelPipeline pl = ch.pipeline();
            if (pl.get(NAME) != null) pl.remove(NAME);
            String target = null;
            for (String n : pl.names()) {
                if (n.equals("decoder") || n.equals("inbound_config")) { target = n; break; }
            }
            if (target == null) return;

            channel = ch;
            buffering = true;
            pl.addBefore(target, NAME, new JoinBuffer());
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    // Called when the join is complete: stop buffering and remove the handler.
    public static synchronized void finish() {
        buffering = false;
        try {
            if (channel != null && channel.pipeline().get(NAME) != null) {
                channel.pipeline().remove(NAME);
            }
        } catch (Throwable ignored) {
        }
        channel = null;
    }

    public static synchronized void clear() {
        buffering = false;
        packets.clear();
        totalBytes = 0;
    }

    public static synchronized List<byte[]> snapshot() {
        return new ArrayList<>(packets);
    }

    private static synchronized void add(byte[] data) {
        if (totalBytes + data.length > MAX_BYTES) return;
        packets.add(data);
        totalBytes += data.length;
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

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (buffering && msg instanceof ByteBuf buf) {
            try {
                byte[] tmp = new byte[buf.readableBytes()];
                buf.getBytes(buf.readerIndex(), tmp);
                add(tmp);
            } catch (Throwable ignored) {
            }
        }
        ctx.fireChannelRead(msg);
    }
}
