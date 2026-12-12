package com.sparkgap.pgtelegraph.parts;

import com.sparkgap.pgtelegraph.PgTelegraph;
import net.minecraft.core.NonNullList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;

import java.util.ArrayList;
import java.util.List;

/**
 * The parts inside a radio and what they add up to. A freshly built radio is an empty case; the
 * factory kit is only given to blocks saved before radios had a parts bay.
 */
public final class Chassis {
    private Chassis() {}

    /**
     * Effective numbers of a radio. Only the oscillator, output filter and receive filter come from
     * parts; power, band, front-end noise and supply efficiency are the set's own.
     *
     * @param osc the fitted oscillator, null when there is none (no carrier, no local oscillator)
     */
    public record Stats(PartDef battery, double rxNoiseDbm, int filterHz, double paMaxW, double paEfficiency,
                        double regEfficiency, PartDef band, long lpfCutoffHz, double lpfAttenDb,
                        double emiRejectDb, double oscPpm, PartDef osc) {
        /**
         * Level of harmonic n (dBc) leaving the transmitter at carrier f. Without a low-pass
         * filter: 2nd -25 dBc, 3rd -35 dBc (a plain class-C stage).
         */
        public double harmonicDbc(int n, long hz) {
            double raw = n == 2 ? -25 : -35;
            if (lpfCutoffHz > 0 && (long) n * hz > lpfCutoffHz) raw -= lpfAttenDb;
            return raw;
        }

        /** a filter cut below the carrier eats the carrier too (dB) */
        public double carrierLossDb(long hz) {
            return lpfCutoffHz > 0 && hz > lpfCutoffHz ? lpfAttenDb : 0;
        }

        /**
         * Carrier offset from the dial (Hz) at the given temperature: the oscillator drifts by up to
         * oscPpm, reached 30 degrees away from 25 C.
         */
        public long driftHz(long hz, double tempC) {
            double x = Math.max(-1, Math.min(1, (tempC - 25) / 30));
            return Math.round(hz * oscPpm * 1e-6 * x);
        }

        public boolean covers(long hz) {
            return band != null && band.covers(hz);
        }

        public boolean hasOsc() {
            return osc != null;
        }
    }

    /** creative radios: an ideal set (quiet front end, wide filter, 1 kW clean, every band, no drift) */
    public static final Stats CREATIVE = new Stats(null, -150, 2700, 1000, 1.0, 1.0, PartDef.CREATIVE_BAND, 0, 0, 99, 0,
            PartDef.ALL.get("osc_creative"));

    /** what an old radio (saved before the parts were cut down) gets back in place of its old kit */
    public static String[] factoryKit(PartSlot.Layout layout) {
        return switch (layout) {
            case HANDHELD -> new String[]{"battery_li_ion", "filter_crystal_500"};
            case TRANSMITTER -> new String[]{"osc_crystal", ""};
            case RECEIVER -> new String[]{"osc_crystal", "filter_crystal_500"};
        };
    }

    public static NonNullList<ItemStack> factory(PartSlot.Layout layout) {
        String[] ids = factoryKit(layout);
        NonNullList<ItemStack> out = NonNullList.withSize(layout.slots.length, ItemStack.EMPTY);
        for (int i = 0; i < ids.length && i < out.size(); i++) {
            var item = PgTelegraph.PART_ITEMS.get(ids[i]);
            if (item != null) out.set(i, new ItemStack(item.get()));
        }
        return out;
    }

    /**
     * Sorts a parts list into the layout by what each part is (lists saved under an older, longer
     * layout had the parts at other indices). Parts the layout has no place for are dropped; those
     * were kinds that no longer exist anyway.
     */
    public static NonNullList<ItemStack> fit(List<ItemStack> raw, PartSlot.Layout layout) {
        NonNullList<ItemStack> out = NonNullList.withSize(layout.slots.length, ItemStack.EMPTY);
        for (ItemStack st : raw) {
            PartDef d = PartItem.def(st);
            if (d == null || !d.fits(layout)) continue;
            int i = layout.indexOf(d.slot());
            if (i >= 0 && out.get(i).isEmpty()) out.set(i, st);
        }
        return out;
    }

    /** an old radio gets a plain crystal oscillator if it had none (oscillators used to be optional) */
    public static NonNullList<ItemStack> upgradeOld(NonNullList<ItemStack> parts, PartSlot.Layout layout) {
        int oi = layout.indexOf(PartSlot.OSC);
        if (oi >= 0 && parts.get(oi).isEmpty()) {
            var item = PgTelegraph.PART_ITEMS.get("osc_crystal");
            if (item != null) parts.set(oi, new ItemStack(item.get()));
        }
        return parts;
    }

    /** Parts of a handheld stack (a freshly crafted radio is empty). */
    public static NonNullList<ItemStack> of(ItemStack radio, PartSlot.Layout layout) {
        ItemContainerContents c = radio.get(net.minecraft.core.component.DataComponents.CONTAINER);
        if (c == null) return NonNullList.withSize(layout.slots.length, ItemStack.EMPTY);
        NonNullList<ItemStack> all = NonNullList.withSize(Math.max(16, c.getSlots()), ItemStack.EMPTY);
        c.copyInto(all);
        return fit(all, layout);
    }

    public static void store(ItemStack radio, List<ItemStack> parts) {
        radio.set(net.minecraft.core.component.DataComponents.CONTAINER, ItemContainerContents.fromItems(new ArrayList<>(parts)));
    }

    public static Stats stats(List<ItemStack> parts, PartSlot.Layout layout) {
        boolean handheld = layout == PartSlot.Layout.HANDHELD;
        PartDef battery = null, osc = null;
        double lpfAtt = 0, ppm = 0;
        long lpfCut = 0;
        int filter = 6000; // no receive filter: only the IF strip's own width
        for (int i = 0; i < parts.size() && i < layout.slots.length; i++) {
            PartDef d = PartItem.def(parts.get(i));
            if (d == null || d.slot() != layout.slots[i]) continue;
            switch (d.slot()) {
                case BATTERY -> battery = d;
                case IF_FILTER -> filter = d.filterHz();
                case LPF -> {
                    lpfCut = d.bandMaxHz();
                    lpfAtt = d.regNoiseDb();
                }
                case OSC -> {
                    osc = d;
                    ppm = d.rxNoiseDbm();
                }
                default -> {}
            }
        }
        // the set's own numbers: a handheld is 8 W at 50 % from a switching regulator, 2 m / 70 cm;
        // a fixed set covers everything, its power is its own (see the transmitter), 20 dB of EMI filtering built in
        return handheld
                ? new Stats(battery, -140, filter, 8, 0.5, 0.92, PartDef.HANDHELD_BAND, lpfCut, lpfAtt, 0, ppm, osc)
                : new Stats(battery, -140, filter, 100, 0.6, 1, PartDef.GENERAL_BAND, lpfCut, lpfAtt, 20, ppm, osc);
    }
}
