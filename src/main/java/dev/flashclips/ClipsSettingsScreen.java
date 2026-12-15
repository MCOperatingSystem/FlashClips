package dev.flashclips;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.Locale;
import java.util.TreeSet;

/**
 * Plain settings screen (Mod Menu → Clips → settings) used when Cloth Config isn't installed,
 * so the button always works. Same settings as {@link ClipsConfigScreen}.
 */
final class ClipsSettingsScreen extends Screen {
    private static final int W = 310;
    private static final int H = 20;
    private static final int ROW = 24;

    private final Screen parent;

    ClipsSettingsScreen(Screen parent) {
        super(Component.literal("Clips"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        ClipConfig cfg = FlashClips.CONFIG;
        int left = width / 2 - W / 2;
        int y = Math.max(6, (height - (ROW * 7 + 14)) / 2);

        int titleWidth = font.width(getTitle());
        addRenderableWidget(new StringWidget((width - titleWidth) / 2, y, titleWidth, 12, getTitle(), font));
        y += 18;

        toggle(left, y, "Recording buffer", cfg.screenBufferEnabled,
                "Keep recording the screen in the background so pops, kills and the clip key can save a video.",
                v -> cfg.screenBufferEnabled = v);
        y += ROW;
        seconds(left, y, "Before pop/kill", cfg.screenSecondsBefore,
                new double[] {0, 0.5, 1, 1.5, 2, 3, 4, 5, 7.5, 10},
                "How much video before the pop or kill is kept.", v -> cfg.screenSecondsBefore = v);
        y += ROW;
        seconds(left, y, "After pop/kill", cfg.screenSecondsAfter,
                new double[] {0, 0.5, 1, 1.5, 2, 3, 4, 5, 7.5, 10},
                "How long it keeps recording after the pop or kill before saving.", v -> cfg.screenSecondsAfter = v);
        y += ROW;
        seconds(left, y, "Clip key length", cfg.screenKeySeconds,
                new double[] {5, 10, 15, 20, 30, 45, 60},
                "How many seconds are saved when you press the clip key (F7 by default; change it in Options > Controls > Key Binds > Clips).",
                v -> cfg.screenKeySeconds = v);
        y += ROW;
        toggle(left, y, "Record game audio", cfg.screenAudio, null, v -> cfg.screenAudio = v);
        y += ROW;
        toggle(left, y, "Send kill clips to servers", cfg.sendKillClipsToServers,
                "On a server that runs Clips and keeps everyone's kill clips, send yours to it after they're saved. They are still saved on your computer either way.",
                v -> cfg.sendKillClipsToServers = v);
        y += ROW + 4;

        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose()).bounds(left, y, W, H).build());
    }

    private void toggle(int x, int y, String label, boolean value, String tip, java.util.function.Consumer<Boolean> set) {
        CycleButton<Boolean> button = CycleButton.onOffBuilder(value)
                .create(x, y, W, H, Component.literal(label), (b, v) -> set.accept(v));
        if (tip != null) button.setTooltip(Tooltip.create(Component.literal(tip)));
        addRenderableWidget(button);
    }

    private void seconds(int x, int y, String label, double value, double[] choices, String tip,
                         java.util.function.DoubleConsumer set) {
        // keep a value set by hand in the config file selectable
        TreeSet<Double> values = new TreeSet<>();
        for (double c : choices) values.add(c);
        values.add(value);
        CycleButton<Double> button = CycleButton.<Double>builder(v -> Component.literal(format(v)), value)
                .withValues(values.toArray(new Double[0]))
                .create(x, y, W, H, Component.literal(label), (b, v) -> set.accept(v));
        button.setTooltip(Tooltip.create(Component.literal(tip)));
        addRenderableWidget(button);
    }

    private static String format(double seconds) {
        return seconds == Math.rint(seconds)
                ? String.format(Locale.ROOT, "%d s", (long) seconds)
                : String.format(Locale.ROOT, "%.1f s", seconds);
    }

    @Override
    public void removed() {
        ClipConfig cfg = FlashClips.CONFIG;
        cfg.screenMaxClipSeconds = Math.max(cfg.screenMaxClipSeconds, cfg.screenSecondsBefore + cfg.screenSecondsAfter);
        cfg.save();
        if (cfg.screenBufferEnabled && cfg.screenAudio) AudioCapture.start();
        super.removed();
    }

    @Override
    public void onClose() {
        Minecraft mc = Minecraft.getInstance();
        //? if >=26.2 {
        mc.gui.setScreen(parent);
        //?} else {
        /*mc.setScreen(parent);
        *///?}
    }
}
