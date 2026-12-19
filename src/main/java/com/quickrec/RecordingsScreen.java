package com.quickrec;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public class RecordingsScreen extends Screen {
    private static final int PER_PAGE = 6;
    private static final Pattern TICKS = Pattern.compile("\"ticks\":(\\d+)");

    private final Screen parent;
    private int page = 0;
    private String confirmDelete = null;
    private String status = "";

    public RecordingsScreen(Screen parent) {
        super(Component.literal("Recordings"));
        this.parent = parent;
    }

    private static Path dir() {
        return FabricLoader.getInstance().getGameDir().resolve("quickrec").resolve("recordings");
    }

    private List<Path> listRecordings() {
        List<Path> out = new ArrayList<>();
        try {
            if (Files.isDirectory(dir())) {
                try (Stream<Path> s = Files.list(dir())) {
                    s.filter(Files::isDirectory).forEach(out::add);
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
        out.sort(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed());
        return out;
    }

    private String duration(Path folder) {
        try {
            Path meta = folder.resolve("meta.json");
            if (!Files.exists(meta)) return "unfinished";
            Matcher m = TICKS.matcher(Files.readString(meta, StandardCharsets.UTF_8));
            if (m.find()) {
                long secs = Long.parseLong(m.group(1)) / 20;
                return (secs / 60) + "m " + (secs % 60) + "s";
            }
        } catch (Exception ignored) {
        }
        return "?";
    }

    private void deleteFolder(Path folder) {
        try (Stream<Path> s = Files.walk(folder)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.delete(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    @Override
    protected void init() {
        int cx = this.width / 2;

        Button title = Button.builder(Component.literal("Your recordings"), b -> { })
                .bounds(cx - 100, 15, 200, 20).build();
        title.active = false;
        this.addRenderableWidget(title);

        List<Path> all = listRecordings();
        int pages = Math.max(1, (all.size() + PER_PAGE - 1) / PER_PAGE);
        if (page >= pages) page = pages - 1;

        if (all.isEmpty()) {
            Button none = Button.builder(Component.literal("No recordings yet. Press F9 in a world."), b -> { })
                    .bounds(cx - 150, 60, 300, 20).build();
            none.active = false;
            this.addRenderableWidget(none);
        }

        int start = page * PER_PAGE;
        int end = Math.min(all.size(), start + PER_PAGE);
        int y = 50;
        for (int i = start; i < end; i++) {
            Path rec = all.get(i);
            String name = rec.getFileName().toString();

            Button label = Button.builder(Component.literal(name + "  (" + duration(rec) + ")"), b -> { })
                    .bounds(cx - 170, y, 230, 20).build();
            label.active = false;
            this.addRenderableWidget(label);

            this.addRenderableWidget(Button.builder(Component.literal("Play"), b -> {
                        status = ReplayServer.start(rec);
                        this.rebuildWidgets();
                    })
                    .bounds(cx + 65, y, 50, 20).build());

            boolean confirming = name.equals(confirmDelete);
            this.addRenderableWidget(Button.builder(
                            Component.literal(confirming ? "Sure?" : "Delete"),
                            b -> {
                                if (name.equals(confirmDelete)) {
                                    deleteFolder(rec);
                                    confirmDelete = null;
                                } else {
                                    confirmDelete = name;
                                }
                                this.rebuildWidgets();
                            })
                    .bounds(cx + 120, y, 55, 20).build());
            y += 26;
        }

        if (!status.isEmpty()) {
            Button st = Button.builder(Component.literal(status), b -> { })
                    .bounds(cx - 170, this.height - 60, 345, 20).build();
            st.active = false;
            this.addRenderableWidget(st);
        }

        this.addRenderableWidget(Button.builder(Component.literal("< Prev"), b -> {
            if (page > 0) page--;
            confirmDelete = null;
            this.rebuildWidgets();
        }).bounds(cx - 160, this.height - 30, 70, 20).build());

        Button pageLabel = Button.builder(Component.literal((page + 1) + " / " + pages), b -> { })
                .bounds(cx - 85, this.height - 30, 60, 20).build();
        pageLabel.active = false;
        this.addRenderableWidget(pageLabel);

        final int lastPage = pages - 1;
        this.addRenderableWidget(Button.builder(Component.literal("Next >"), b -> {
            if (page < lastPage) page++;
            confirmDelete = null;
            this.rebuildWidgets();
        }).bounds(cx - 20, this.height - 30, 70, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("Back"), b -> this.onClose())
                .bounds(cx + 60, this.height - 30, 100, 20).build());
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().gui.setScreen(parent);
    }
}
