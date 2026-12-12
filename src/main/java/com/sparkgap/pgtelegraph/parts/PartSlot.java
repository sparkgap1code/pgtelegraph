package com.sparkgap.pgtelegraph.parts;

/** Positions inside a radio. Layouts list which slots a given radio has, in order. */
public enum PartSlot {
    BATTERY, FUSE, REGULATOR, LNA, IF_FILTER, PA, BAND, LPF, EMI_FILTER, OSC;

    public String langKey() {
        return "pgtelegraph.slot." + name().toLowerCase(java.util.Locale.ROOT);
    }

    /**
         * Slot layouts (index = menu slot). Only the oscillator, the output (low-pass) filter and the
         * receive filter are parts; power, band and front end belong to the set itself. Lists saved
         * under an older layout are sorted back into place by {@link Chassis#fit}.
         */
    public enum Layout {
        HANDHELD(BATTERY, IF_FILTER),
        TRANSMITTER(OSC, LPF),
        RECEIVER(OSC, IF_FILTER);

        public final PartSlot[] slots;

        Layout(PartSlot... slots) {
            this.slots = slots;
        }

        public int indexOf(PartSlot s) {
            for (int i = 0; i < slots.length; i++) if (slots[i] == s) return i;
            return -1;
        }
    }
}
