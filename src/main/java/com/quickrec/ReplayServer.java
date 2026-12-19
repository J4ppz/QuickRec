package com.quickrec;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

import java.io.*;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.LockSupport;
import java.util.zip.GZIPInputStream;

public class ReplayServer {
    public static final int PORT = 25599;
    private static final long HEAD_START_NANOS = 3_000_000_000L;

    private static ServerSocket serverSocket;
    private static volatile boolean running = false;
    private static volatile long startNanos = 0;

    private static double[] sMs = new double[0], sX = new double[0], sY = new double[0],
            sZ = new double[0], sYaw = new double[0], sPitch = new double[0];
    private static int count = 0;
    private static int idx = 0;

    public static synchronized String start(Path rec) {
        stop();
        try {
            Path world = rec.resolve("world.bin.gz");
            if (!Files.exists(world)) return "This recording has no world data.";
            loadSession(rec.resolve("session.jsonl"));
            serverSocket = new ServerSocket(PORT, 1, InetAddress.getLoopbackAddress());
            running = true;
            startNanos = 0;
            idx = 0;
            final ServerSocket ss = serverSocket;
            Thread t = new Thread(() -> serve(ss, world), "QuickRec-ReplayServer");
            t.setDaemon(true);
            t.start();
            return "Ready. Multiplayer > Direct Connection > localhost:" + PORT;
        } catch (Exception e) {
            return "Could not start: " + e.getMessage();
        }
    }

    public static synchronized void stop() {
        running = false;
        startNanos = 0;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
        serverSocket = null;
    }

    // ---------- camera ----------

    public static void tickCamera(Minecraft mc) {
        LocalPlayer p = mc.player;
        if (!running || startNanos == 0 || p == null || count == 0) return;
        double el = (System.nanoTime() - startNanos) / 1e6;
        if (el < 0) return;
        while (idx + 1 < count && sMs[idx + 1] <= el) idx++;
        int j = Math.min(idx + 1, count - 1);
        double f = (j == idx || sMs[j] <= sMs[idx]) ? 0 : Math.min(1, (el - sMs[idx]) / (sMs[j] - sMs[idx]));

        double x = sX[idx] + (sX[j] - sX[idx]) * f;
        double y = sY[idx] + (sY[j] - sY[idx]) * f;
        double z = sZ[idx] + (sZ[j] - sZ[idx]) * f;
        double dy = ((sYaw[j] - sYaw[idx] + 540.0) % 360.0) - 180.0;
        float yaw = (float) (sYaw[idx] + dy * f);
        float pitch = (float) (sPitch[idx] + (sPitch[j] - sPitch[idx]) * f);

        p.setOldPosAndRot();
        p.setPos(x, y, z);
        p.setYRot(yaw);
        p.setXRot(pitch);
        p.noPhysics = true;
        p.setDeltaMovement(0, 0, 0);
    }

    private static void loadSession(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        int n = lines.size();
        double[] ms = new double[n], x = new double[n], y = new double[n],
                z = new double[n], yaw = new double[n], pitch = new double[n];
        int c = 0;
        for (String line : lines) {
            if (line.isBlank()) continue;
            double m = num(line, "ms");
            if (Double.isNaN(m)) continue;
            ms[c] = m;
            x[c] = num(line, "x");
            y[c] = num(line, "y");
            z[c] = num(line, "z");
            yaw[c] = num(line, "yaw");
            pitch[c] = num(line, "pitch");
            c++;
        }
        sMs = ms; sX = x; sY = y; sZ = z; sYaw = yaw; sPitch = pitch;
        count = c;
    }

    private static double num(String line, String key) {
        int i = line.indexOf("\"" + key + "\":");
        if (i < 0) return Double.NaN;
        i += key.length() + 3;
        int e = i;
        while (e < line.length() && "-+.eE0123456789".indexOf(line.charAt(e)) >= 0) e++;
        try {
            return Double.parseDouble(line.substring(i, e));
        } catch (Exception ex) {
            return Double.NaN;
        }
    }

    // ---------- fake server ----------

    private static void serve(ServerSocket ss, Path world) {
        while (running) {
            Socket s;
            try {
                s = ss.accept();
            } catch (IOException e) {
                return;
            }
            try {
                handle(s, world);
            } catch (Throwable t) {
                System.err.println("[QuickRec] replay connection ended: " + t);
            } finally {
                startNanos = 0;
                try { s.close(); } catch (IOException ignored) { }
            }
        }
    }

    private static void handle(Socket s, Path world) throws Exception {
        s.setTcpNoDelay(true);
        InputStream in = new BufferedInputStream(s.getInputStream());
        OutputStream out = new BufferedOutputStream(s.getOutputStream());

        // 1. handshake
        ByteArrayInputStream hs = new ByteArrayInputStream(readFrame(in));
        readVarInt(hs);                 // packet id
        readVarInt(hs);                 // protocol version
        readString(hs);                 // address
        hs.skip(2);                     // port
        int intent = readVarInt(hs);
        if (intent != 2 && intent != 3) return;   // only logins, no server list pings

        // 2. login hello: name + uuid
        ByteArrayInputStream hello = new ByteArrayInputStream(readFrame(in));
        readVarInt(hello);              // packet id
        String name = readString(hello);
        DataInputStream hd = new DataInputStream(hello);
        long msb = hd.readLong();
        long lsb = hd.readLong();

        // 3. login finished (offline login: no encryption, no compression)
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        writeVarInt(bo, 2);
        DataOutputStream d = new DataOutputStream(bo);
        d.writeLong(msb);
        d.writeLong(lsb);
        byte[] nb = name.getBytes(StandardCharsets.UTF_8);
        writeVarInt(bo, nb.length);
        bo.write(nb);
        writeVarInt(bo, 0);             // no profile properties
        sendFrame(out, bo.toByteArray());

        // 4. client acknowledges, then we replay the recording
        readFrame(in);

        final InputStream fin = in;
        Thread drain = new Thread(() -> {
            try {
                byte[] buf = new byte[8192];
                while (fin.read(buf) >= 0) { }
            } catch (IOException ignored) {
            }
        }, "QuickRec-ReplayDrain");
        drain.setDaemon(true);
        drain.start();

        try (DataInputStream win = new DataInputStream(new BufferedInputStream(
                new GZIPInputStream(Files.newInputStream(world), 1 << 16), 1 << 16))) {
            boolean live = false;
            while (running) {
                long t;
                byte[] data;
                try {
                    t = win.readLong();
                    int len = win.readInt();
                    data = new byte[len];
                    win.readFully(data);
                } catch (EOFException e) {
                    break;
                }
                if (t >= 0) {
                    if (!live) {
                        live = true;
                        startNanos = System.nanoTime() + HEAD_START_NANOS;
                    }
                    long target = startNanos + t * 1_000_000L;
                    long wait;
                    while ((wait = target - System.nanoTime()) > 0) {
                        if (!running) return;
                        LockSupport.parkNanos(Math.min(wait, 20_000_000L));
                    }
                }
                sendFrame(out, data);
            }
        }

        // recording finished: stay connected until the player leaves
        drain.join();
    }

    // ---------- wire helpers ----------

    private static int readVarInt(InputStream in) throws IOException {
        int val = 0, pos = 0;
        while (true) {
            int b = in.read();
            if (b < 0) throw new EOFException();
            val |= (b & 0x7F) << pos;
            if ((b & 0x80) == 0) return val;
            pos += 7;
            if (pos >= 35) throw new IOException("bad varint");
        }
    }

    private static void writeVarInt(OutputStream out, int value) throws IOException {
        while ((value & ~0x7F) != 0) {
            out.write((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.write(value);
    }

    private static String readString(InputStream in) throws IOException {
        int len = readVarInt(in);
        if (len < 0 || len > 4096) throw new IOException("bad string");
        byte[] b = new byte[len];
        new DataInputStream(in).readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    private static byte[] readFrame(InputStream in) throws IOException {
        int len = readVarInt(in);
        if (len < 0 || len > 8 * 1024 * 1024) throw new IOException("bad frame");
        byte[] b = new byte[len];
        new DataInputStream(in).readFully(b);
        return b;
    }

    private static void sendFrame(OutputStream out, byte[] payload) throws IOException {
        writeVarInt(out, payload.length);
        out.write(payload);
        out.flush();
    }
}
