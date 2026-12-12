package com.sparkgap.pgtelegraph.client;

import com.sparkgap.pgtelegraph.block.RadioBlockEntity;
import com.sparkgap.pgtelegraph.block.ReceiverBlockEntity;
import com.sparkgap.pgtelegraph.block.TransmitterBlockEntity;
import com.sparkgap.pgtelegraph.network.Batch2Payloads;
import com.sparkgap.pgtelegraph.network.TunePayload;
import com.sparkgap.pgtelegraph.radio.Bands;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * The front panel of a radio, laid out like a compact HF transceiver: a backlit LCD with the
 * frequency in seven-segment digits, a bar meter (S on a receiver, PO on a transmitter) and a status
 * strip; a tuning knob on the right and rubber keys underneath. Click a digit to tune in that step,
 * then turn the knob (drag it) or the mouse wheel. Or type the frequency into the entry box.
 */
public class TuneScreen extends Screen {
    private final java.util.function.LongConsumer sender;
    private long hz;
    /** the entry box's unit: MHz from 30 MHz up, kHz below; the key next to it switches */
    private boolean mhz;
    private EditBox box;
    /** tuning step (Hz): the digit clicked on the LCD */
    private long step = 100;
    private BlockPos pos;

    /** CW / FSK / AM / FM / SSB switch, shown for plain radios only (null = no switch) */
    Integer mode;
    /** the set's label (name tag), or null */
    String label;
    /** QSO robot operating mode (null = not a robot) */
    Integer robotMode;
    /** CTCSS tone index (null = this set has none) */
    Integer ctcss;
    /** SSTV transmitter mode (null = not an SSTV transmitter) */
    com.sparkgap.pgtelegraph.media.SstvMode sstv;
    /** receiver knobs {att, agc, nb, filter} (null = not a receiver) */
    int[] knobs;

    private static final String[][] KNOB_LABELS = {
            {"ATT 0", "ATT 10", "ATT 20"}, {"AGC F", "AGC S", "AGC OFF"}, {"NB OFF", "NB ON"}, {"FIL 1", "FIL 2", "FIL 3"}};
    private static final String[] KNOB_TIPS = {"att", "agc", "nb", "fil"};
    private static final String[] MODES = {"CW", "FSK", "AM", "FM", "USB", "WFM"};

    // ---- panel geometry (set in init) ----
    private int px, py;
    private static final int PW = 340, PH = 214;
    private int lx, ly;
    private static final int LW = 228, LH = 98;
    private int kx, ky;
    private static final int KR = 30;

    // ---- LCD colours ----
    private static final int LCD_TOP = 0xFFC6D5DC, LCD_BOT = 0xFFA4B7C1, INK = 0xFF15212B, GHOST = 0x16000000;

    /** clickable digits on the LCD: x, y, w, h and the place value */
    private final List<long[]> digits = new ArrayList<>();
    /** knob: angle so far (degrees, for drawing) and the drag in progress */
    private double knobAngle;
    private boolean dragging;
    private double dragLast, dragAcc;

    public TuneScreen(BlockPos pos, long hz) {
        this(hz, v -> PacketDistributor.sendToServer(new TunePayload(pos, v)));
        this.pos = pos;
    }

    /** dial for anything: {@code sender} gets the new frequency */
    public TuneScreen(long hz, java.util.function.LongConsumer sender) {
        super(Component.translatable("pgtelegraph.radio.tune"));
        this.sender = sender;
        this.hz = hz;
        this.mhz = hz >= 30_000_000L;
        this.step = hz >= 30_000_000L ? 1000 : 100;
    }

    // ======================= keys =======================

    /** a rubber key of the panel: dark, rounded, its label from a supplier so it follows the state */
    private static final class Key extends AbstractButton {
        private final Runnable action;
        private final Supplier<String> text;
        boolean lit;

        Key(int x, int y, int w, int h, Supplier<String> text, Runnable action) {
            super(x, y, w, h, Component.literal(text.get()));
            this.text = text;
            this.action = action;
        }

        @Override
        public void onPress() {
            action.run();
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mx, int my, float pt) {
            int x = getX(), y = getY(), w = width, h = height;
            boolean hot = isHoveredOrFocused() && active;
            g.fill(x + 1, y, x + w - 1, y + h, 0xFF050606);
            g.fill(x, y + 1, x + w, y + h - 1, 0xFF050606);
            g.fillGradient(x + 1, y + 1, x + w - 1, y + h - 1, hot ? 0xFF55595E : 0xFF3B3E42, hot ? 0xFF35383C : 0xFF222427);
            g.fill(x + 2, y + 1, x + w - 2, y + 2, hot ? 0xFF7A7F85 : 0xFF575B60); // top highlight
            if (lit) g.fill(x + 3, y + h - 3, x + w - 3, y + h - 2, 0xFFFFA030);
            String s = text.get();
            var font = Minecraft.getInstance().font;
            int tw = font.width(s);
            if (tw > w - 4) { // squeeze long labels
                float k = (w - 4) / (float) tw;
                g.pose().pushPose();
                g.pose().translate(x + w / 2f, y + (h - 8 * k) / 2f + 0.5f, 0);
                g.pose().scale(k, k, 1);
                g.drawString(font, s, -tw / 2, 0, active ? 0xFFE6E6E6 : 0xFF808080, false);
                g.pose().popPose();
            } else g.drawString(font, s, x + (w - tw) / 2, y + (h - 8) / 2, active ? 0xFFE6E6E6 : 0xFF808080, false);
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput out) {
            defaultButtonNarrationText(out);
        }
    }

    private Key key(int x, int y, int w, Supplier<String> text, String tip, Runnable action) {
        Key k = new Key(x, y, w, 16, text, action);
        if (tip != null) k.setTooltip(Tooltip.create(Component.translatable("pgtelegraph.tune.tip." + tip)));
        return addRenderableWidget(k);
    }

    @Override
    protected void init() {
        px = (width - PW) / 2;
        py = Math.max(2, (height - PH) / 2);
        lx = px + 10;
        ly = py + 16;
        kx = px + PW - 52;
        ky = ly + 40;

        // row A: mode, band down/up, CTCSS, step
        int rx = lx, ra = ly + LH + 8;
        if (mode != null && pos != null) {
            key(rx, ra, 40, () -> MODES[mode], "mode", () -> {
                mode = (mode + (hasShiftDown() ? (knobs != null ? MODES.length : MODES.length - 1) - 1 : 1))
                        % (knobs != null ? MODES.length : MODES.length - 1); // WFM: receivers only
                PacketDistributor.sendToServer(new Batch2Payloads.RadioMode(pos, mode));
            });
            rx += 43;
        }
        key(rx, ra, 40, () -> "◀BAND", "band_down", () -> band(-1));
        key(rx + 43, ra, 40, () -> "BAND▶", "band_up", () -> band(1));
        rx += 86;
        if (ctcss != null && pos != null) {
            key(rx, ra, 52, () -> "T " + com.sparkgap.pgtelegraph.radio.Ctcss.label(ctcss), "ctcss", () -> {
                ctcss = com.sparkgap.pgtelegraph.radio.Ctcss.clamp(ctcss + (hasShiftDown() ? -1 : 1));
                PacketDistributor.sendToServer(new Batch2Payloads.RadioMode(pos, 500 + ctcss));
            });
            rx += 55;
        }
        key(rx, ra, Math.max(34, lx + LW - rx), () -> "STEP " + stepText(step), "step", () -> {
            long[] steps = {1, 10, 100, 1000, 10_000, 100_000, 1_000_000};
            int i = 0;
            while (i < steps.length && steps[i] != step) i++;
            step = steps[((hasShiftDown() ? i - 1 : i + 1) % steps.length + steps.length) % steps.length];
        });

        // row B: receiver knobs, robot mode or SSTV mode
        int rb = ra + 20;
        if (knobs != null && pos != null) {
            int w = (LW - 9) / 4;
            for (int k = 0; k < 4; k++) {
                final int knob = k;
                key(lx + k * (w + 3), rb, w, () -> KNOB_LABELS[knob][knobs[knob]], KNOB_TIPS[k], () -> {
                    knobs[knob] = (knobs[knob] + 1) % KNOB_LABELS[knob].length;
                    PacketDistributor.sendToServer(new Batch2Payloads.RadioMode(pos, 100 + knob * 10 + knobs[knob]));
                });
            }
        } else if (robotMode != null && pos != null) {
            key(lx, rb, LW, () -> Component.translatable("pgtelegraph.robot.mode." + robotMode).getString(), null, () -> {
                robotMode = (robotMode + 1) % com.sparkgap.pgtelegraph.block.QsoRobotBlockEntity.MODES;
                PacketDistributor.sendToServer(new Batch2Payloads.RadioMode(pos, 600 + robotMode));
            });
        } else if (sstv != null && pos != null) sstvKeys(rb);

        // row C: direct entry (moves up when there is no row B)
        boolean rowB = pos != null && (knobs != null || robotMode != null || sstv != null);
        int rc = rowB ? rb + 22 : rb + 2;
        box = new EditBox(font, lx + 1, rc + 1, 96, 14, Component.empty());
        box.setValue(fmt(hz));
        box.setResponder(s -> {
            try {
                long v = Math.round(Double.parseDouble(s.trim().replace(',', '.')) * (mhz ? 1_000_000 : 1000));
                hz = clamp(v);
            } catch (NumberFormatException ignored) {
            }
        });
        box.setTooltip(Tooltip.create(Component.translatable("pgtelegraph.tune.tip.entry")));
        addRenderableWidget(box);
        key(lx + 101, rc, 32, () -> mhz ? "MHz" : "kHz", "unit", () -> {
            mhz = !mhz;
            box.setValue(fmt(hz));
        });
        key(lx + 136, rc, 32, () -> "ENT", "ent", () -> set(hz));
        key(lx + 171, rc, LW - 171, () -> Component.translatable("gui.done").getString(), null, this::onClose);

        // under the knob: step down / up
        key(kx - KR, ky + KR + 8, KR - 2, () -> "DN", "dn", () -> set(hz - step));
        key(kx + 2, ky + KR + 8, KR - 2, () -> "UP", "up", () -> set(hz + step));
    }

    private void sstvKeys(int y) {
        var fams = com.sparkgap.pgtelegraph.media.SstvMode.Family.values();
        key(lx, y, 50, () -> sstv.family.name(), null, () -> {
            var f = fams[(sstv.family.ordinal() + 1) % fams.length];
            setSstv(com.sparkgap.pgtelegraph.media.SstvMode.family(f).get(0));
        });
        if (sstv.family == com.sparkgap.pgtelegraph.media.SstvMode.Family.PD) {
            key(lx + 53, y, 70, () -> sstv.w + "x" + sstv.h, null, () -> {
                int[] ws = com.sparkgap.pgtelegraph.media.SstvMode.PD_WIDTHS;
                int i = 0;
                while (ws[i] != sstv.w) i++;
                setSstv(com.sparkgap.pgtelegraph.media.SstvMode.pdAt(ws[(i + 1) % ws.length]).get(0));
            });
            key(lx + 126, y, LW - 126, () -> String.format(Locale.ROOT, "%s %.0fs", sstv.label, sstv.seconds), null, () -> {
                var list = com.sparkgap.pgtelegraph.media.SstvMode.pdAt(sstv.w);
                setSstv(list.get((list.indexOf(sstv) + 1) % list.size()));
            });
        } else {
            key(lx + 53, y, LW - 53, () -> String.format(Locale.ROOT, "%s %dx%d %.0fs", sstv.label, sstv.w, sstv.h, sstv.seconds), null, () -> {
                var list = com.sparkgap.pgtelegraph.media.SstvMode.family(sstv.family);
                setSstv(list.get((list.indexOf(sstv) + 1) % list.size()));
            });
        }
    }

    private void setSstv(com.sparkgap.pgtelegraph.media.SstvMode m) {
        sstv = m;
        PacketDistributor.sendToServer(new Batch2Payloads.RadioMode(pos, 300 + m.ordinal()));
        rebuildWidgets();
    }

    /** jump to the CW spot of the next / previous amateur band */
    private void band(int dir) {
        int n = Bands.NAMES.length, at = -1;
        for (int i = 0; i < n; i++) if (Bands.NAMES[i].equals(Bands.name(hz))) at = i;
        if (at < 0) { // between bands: the nearest one in that direction
            at = dir > 0 ? n - 1 : 0;
            for (int i = 0; i < n; i++) {
                long lo = Bands.KHZ[i][0] * 1000L;
                if (dir > 0 && lo > hz) { at = i - 1; break; }
                if (dir < 0 && lo > hz) { at = i; break; }
            }
        }
        int to = Math.floorMod(at + dir, n);
        set(Bands.CW_KHZ[to] == 17 ? 17_200L : Bands.CW_KHZ[to] * 1000L); // VLF: the Grimeton spot
    }

    // ======================= tuning =======================

    private static long clamp(long v) {
        return Math.max(RadioBlockEntity.MIN_HZ, Math.min(RadioBlockEntity.MAX_HZ, v));
    }

    private String fmt(long hz) {
        return mhz ? String.format(Locale.ROOT, "%.6f", hz / 1e6).replaceAll("0+$", "").replaceAll("\\.$", "")
                : String.format(Locale.ROOT, "%.3f", hz / 1000.0).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    private static String stepText(long s) {
        return s >= 1_000_000 ? s / 1_000_000 + "M" : s >= 1000 ? s / 1000 + "k" : String.valueOf(s);
    }

    private void set(long v) {
        long before = hz;
        hz = clamp(v);
        if (box != null && !box.isFocused()) box.setValue(fmt(hz));
        else if (box != null && v != before) box.setValue(fmt(hz));
        sender.accept(hz);
    }

    private void turn(int clicks) {
        knobAngle += clicks * 12;
        set(hz + clicks * step);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        turn((int) Math.signum(sy) * (hasShiftDown() ? 10 : 1));
        return true;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        for (long[] d : digits) {
            if (mx >= d[0] && mx < d[0] + d[2] && my >= d[1] && my < d[1] + d[3]) {
                step = d[4];
                return true;
            }
        }
        double dx = mx - kx, dy = my - ky;
        if (dx * dx + dy * dy <= KR * KR) {
            dragging = true;
            dragLast = Math.toDegrees(Math.atan2(dy, dx));
            dragAcc = 0;
            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double ddx, double ddy) {
        if (!dragging) return super.mouseDragged(mx, my, button, ddx, ddy);
        double a = Math.toDegrees(Math.atan2(my - ky, mx - kx));
        double d = a - dragLast;
        if (d > 180) d -= 360;
        if (d < -180) d += 360;
        dragLast = a;
        dragAcc += d; // clockwise (screen y down) = up
        while (dragAcc >= 12) {
            turn(1);
            dragAcc -= 12;
        }
        while (dragAcc <= -12) {
            turn(-1);
            dragAcc += 12;
        }
        return true;
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        dragging = false;
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            set(hz);
            return true;
        }
        if (!box.isFocused()) {
            if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_RIGHT) {
                turn(1);
                return true;
            }
            if (key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_LEFT) {
                turn(-1);
                return true;
            }
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public void onClose() {
        sender.accept(hz);
        super.onClose();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ======================= drawing =======================

    private RadioBlockEntity radio() {
        if (pos == null || minecraft == null || minecraft.level == null) return null;
        return minecraft.level.getBlockEntity(pos) instanceof RadioBlockEntity r ? r : null;
    }

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float pt) {
        super.renderBackground(g, mx, my, pt);
        // case
        g.fill(px - 1, py - 1, px + PW + 1, py + PH + 1, 0xFF000000);
        g.fillGradient(px, py, px + PW, py + PH, 0xFF2B2E31, 0xFF17191B);
        g.fill(px, py, px + PW, py + 1, 0xFF4A4E52);
        // name plate
        String name = label == null || label.isEmpty() ? title.getString() : title.getString() + "  「" + label + "」";
        g.drawString(font, name, px + 10, py + 5, 0xFFB8BEC4, false);
        // LCD bezel and glass
        g.fill(lx - 3, ly - 3, lx + LW + 3, ly + LH + 3, 0xFF060708);
        g.fillGradient(lx, ly, lx + LW, ly + LH, LCD_TOP, LCD_BOT);
        drawLcd(g);
        drawKnob(g);
        // hint under everything
        g.drawCenteredString(font, Component.translatable("pgtelegraph.tune.hint"), px + PW / 2, py + PH - 11, 0xFF8A9096);
    }

    private void drawLcd(GuiGraphics g) {
        RadioBlockEntity r = radio();
        TransmitterBlockEntity tx = r instanceof TransmitterBlockEntity t ? t : null;
        ReceiverBlockEntity rx = r instanceof ReceiverBlockEntity v ? v : null;

        // top row: VFO A, mode, TX/RX lamp, band
        g.fill(lx + 4, ly + 4, lx + 13, ly + 13, INK);
        g.drawString(font, "A", lx + 6, ly + 5, LCD_TOP, false);
        if (mode != null) g.drawString(font, MODES[mode], lx + 17, ly + 5, INK, false);
        boolean onAir = tx != null && tx.rfOutW() > 0;
        boolean busy = rx != null && rx.isPowered() && rx.signalDbm() > -121;
        if (onAir || busy) {
            int bx = lx + 48;
            g.fill(bx, ly + 4, bx + 17, ly + 13, onAir ? 0xFFB02020 : INK);
            g.drawString(font, onAir ? "TX" : "RX", bx + 3, ly + 5, LCD_TOP, false);
        }
        String band = Bands.name(hz);
        String bandText = band == null ? "---" : band;
        g.drawString(font, bandText, lx + LW - 6 - font.width(bandText), ly + 5, INK, false);

        // the frequency
        drawFrequency(g, ly + 17);

        // meter
        int my = ly + 50;
        double frac;
        String mLabel;
        String[] scale;
        if (tx != null) {
            mLabel = "PO";
            double max = Math.max(1, tx.maxPowerW());
            frac = Math.min(1, tx.rfOutW() / max);
            scale = new String[]{"0", fmtW(max * 0.25), fmtW(max * 0.5), fmtW(max * 0.75), fmtW(max)};
        } else if (rx != null) {
            mLabel = "S";
            double dbm = rx.isPowered() ? rx.signalDbm() : -200;
            // S0..S9 over the first 60 %, then +60 dB over the rest
            frac = dbm <= -127 ? 0 : dbm <= -73 ? 0.6 * (dbm + 127) / 54 : Math.min(1, 0.6 + 0.4 * (dbm + 73) / 60);
            scale = new String[]{"1", "3", "5", "7", "9", "+20", "+40", "+60"};
        } else {
            mLabel = "--";
            frac = 0;
            scale = new String[0];
        }
        g.drawString(font, mLabel, lx + 5, my, INK, false);
        int segs = 34, sx = lx + 20, sw = 5;
        for (int i = 0; i < segs; i++) {
            int x = sx + i * (sw + 1);
            int h = 4 + i / 6;
            boolean on = i < Math.round(frac * segs);
            g.fill(x, my + 8 - h, x + sw, my + 8, on ? (rx != null && i >= segs * 0.6 ? 0xFF7A1A1A : INK) : GHOST);
        }
        // tiny scale
        g.pose().pushPose();
        g.pose().translate(0, my + 10, 0);
        g.pose().scale(0.5f, 0.5f, 1);
        for (int i = 0; i < scale.length; i++) {
            float at = rx != null ? (i < 5 ? 0.6f * (i * 2 + 1) / 9f : 0.6f + 0.4f * (i - 4) / 3f) : i / (float) (scale.length - 1);
            int x = (int) ((sx + at * segs * (sw + 1)) * 2);
            int tw = font.width(scale[i]);
            int left = i == scale.length - 1 ? Math.min(x - tw / 2, (lx + LW - 3) * 2 - tw) : x - tw / 2; // keep the last one on the glass
            g.drawString(font, scale[i], left, 0, INK, false);
        }
        g.pose().popPose();

        // info row
        List<String> info = new ArrayList<>();
        if (tx != null) info.add("PWR " + tx.powerSettingW() + "W");
        if (r != null && r.hasAntenna()) info.add(String.format(Locale.ROOT, "SWR %s", r.swr() > 99 ? ">99" : String.format(Locale.ROOT, "%.1f", r.swr())));
        if (ctcss != null) info.add("T " + com.sparkgap.pgtelegraph.radio.Ctcss.label(ctcss));
        if (rx != null && rx.isPowered()) info.add(com.sparkgap.pgtelegraph.radio.RadioMath.sMeter(rx.signalDbm()));
        g.drawString(font, String.join("  ", info), lx + 5, ly + 69, INK, false);

        // status strip (inverted), like the soft-key labels on a real set
        int sy = ly + LH - 14;
        g.fill(lx + 2, sy, lx + LW - 2, ly + LH - 2, INK);
        List<String> cells = new ArrayList<>();
        int warnMask = 0;
        if (r != null) {
            String osc = r.oscId();
            if (r.creative()) cells.add("OSC IDEAL");
            else if (!r.needsParts()) cells.add("FREE-RUN");
            else if (osc.isEmpty()) {
                warnMask |= 1 << cells.size();
                cells.add(Component.translatable("pgtelegraph.tune.no_osc").getString());
            } else cells.add("OSC " + Component.translatable("pgtelegraph.tune.osc." + osc.substring(4)).getString());
            long drift = r.driftHz();
            cells.add(drift == 0 ? "Δ 0" : String.format(Locale.ROOT, "Δ %+,d Hz", drift));
            if (!r.hasAntenna()) {
                warnMask |= 1 << cells.size();
                cells.add(Component.translatable("pgtelegraph.tune.no_ant").getString());
            } else cells.add("ANT OK");
        } else cells.add(stepText(step) + " Hz STEP");
        int cw = (LW - 4) / Math.max(1, cells.size());
        boolean blink = (System.currentTimeMillis() / 500) % 2 == 0;
        for (int i = 0; i < cells.size(); i++) {
            int cx = lx + 2 + i * cw;
            if (i > 0) g.fill(cx, sy + 2, cx + 1, ly + LH - 4, LCD_BOT);
            boolean warn = (warnMask >> i & 1) != 0;
            String s = cells.get(i);
            int tw = font.width(s);
            int col = warn ? (blink ? 0xFFFF7060 : 0xFF803030) : LCD_TOP;
            if (tw > cw - 4) {
                float k = (cw - 4) / (float) tw;
                g.pose().pushPose();
                g.pose().translate(cx + cw / 2f, sy + 3 + (8 - 8 * k) / 2, 0);
                g.pose().scale(k, k, 1);
                g.drawString(font, s, -tw / 2, 0, col, false);
                g.pose().popPose();
            } else g.drawString(font, s, cx + (cw - tw) / 2, sy + 3, col, false);
        }
    }

    private static String fmtW(double w) {
        return w >= 1000 ? String.format(Locale.ROOT, "%.0fk", w / 1000) : String.format(Locale.ROOT, "%.0f", w);
    }

    /** MHz . kHz in big digits, the Hz in small ones; leading MHz zeros are dark (only the ghost shows) */
    private void drawFrequency(GuiGraphics g, int y) {
        digits.clear();
        long mhzPart = hz / 1_000_000, khz = hz / 1000 % 1000, h = hz % 1000;
        String m = String.format(Locale.ROOT, "%5d", mhzPart);
        String k = String.format(Locale.ROOT, "%03d", khz), s = String.format(Locale.ROOT, "%03d", h);
        int bw = 12, bh = 24, bgap = 15, sw = 7, sh = 14, sgap = 9;
        int total = 8 * bgap + 2 * 5 + 3 * sgap;
        int x = lx + LW - 8 - total;
        for (int i = 0; i < 5; i++, x += bgap) {
            long place = (long) Math.pow(10, 10 - i);
            seg(g, x, y, bw, bh, 2, m.charAt(i), place);
        }
        dot(g, x, y + bh - 2);
        x += 5;
        for (int i = 0; i < 3; i++, x += bgap) seg(g, x, y, bw, bh, 2, k.charAt(i), (long) Math.pow(10, 5 - i));
        dot(g, x, y + bh - 2);
        x += 5;
        for (int i = 0; i < 3; i++, x += sgap) seg(g, x, y + bh - sh, sw, sh, 1, s.charAt(i), (long) Math.pow(10, 2 - i));
    }

    private void dot(GuiGraphics g, int x, int y) {
        g.fill(x + 1, y, x + 3, y + 2, INK);
    }

    private static final int[] SEGS = { // bits: a b c d e f g
            0b1111110, 0b0110000, 0b1101101, 0b1111001, 0b0110011, 0b1011011, 0b1011111, 0b1110000, 0b1111111, 0b1111011};

    /** one seven-segment digit; the step it stands for is clickable and underlined when chosen */
    private void seg(GuiGraphics g, int x, int y, int w, int h, int t, char c, long place) {
        int bits = c >= '0' && c <= '9' ? SEGS[c - '0'] : 0;
        int mid = y + h / 2;
        int[][] r = {
                {x + t, y, x + w - t, y + t},                // a
                {x + w - t, y + t, x + w, mid},               // b
                {x + w - t, mid, x + w, y + h - t},           // c
                {x + t, y + h - t, x + w - t, y + h},         // d
                {x, mid, x + t, y + h - t},                   // e
                {x, y + t, x + t, mid},                       // f
                {x + t, mid - t / 2, x + w - t, mid - t / 2 + t} // g
        };
        for (int i = 0; i < 7; i++) {
            boolean on = (bits >> (6 - i) & 1) != 0;
            g.fill(r[i][0], r[i][1], r[i][2], r[i][3], on ? INK : GHOST);
        }
        digits.add(new long[]{x - 1, y - 1, w + 3, h + 4, place});
        if (place == step) g.fill(x, y + h + 2, x + w, y + h + 3, INK);
    }

    private void drawKnob(GuiGraphics g) {
        // knob skirt, then the knob, then the finger dimple
        disc(g, kx, ky, KR + 3, 0xFF050606);
        disc(g, kx, ky, KR, 0xFF1C1E21);
        disc(g, kx, ky - 1, KR - 4, 0xFF2E3135);
        disc(g, kx, ky, KR - 6, 0xFF26292C);
        double a = Math.toRadians(knobAngle - 90);
        int dx = (int) Math.round(Math.cos(a) * (KR - 13)), dy = (int) Math.round(Math.sin(a) * (KR - 13));
        disc(g, kx + dx, ky + dy, 5, 0xFF141618);
        disc(g, kx + dx, ky + dy + 1, 4, 0xFF34383C);
        g.drawCenteredString(font, "DIAL", kx, ky - KR - 13, 0xFF8A9096);
    }

    private static void disc(GuiGraphics g, int cx, int cy, int r, int color) {
        for (int dy = -r; dy <= r; dy++) {
            int dx = (int) Math.round(Math.sqrt((double) r * r - dy * dy));
            g.fill(cx - dx, cy + dy, cx + dx + 1, cy + dy + 1, color);
        }
    }
}
