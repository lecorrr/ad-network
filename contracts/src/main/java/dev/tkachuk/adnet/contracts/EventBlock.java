package dev.tkachuk.adnet.contracts;

import static java.nio.charset.StandardCharsets.US_ASCII;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The value of one Kafka record: a header of 16 bytes, then events of {@link EventLayout#BYTES} bytes each. A record per
 * event would cost more than the event itself.
 *
 * <pre>
 *  0  "ADEV"
 *  4  version of the layout, 1
 *  5  not used, 0
 *  6  number of the server that wrote the block
 *  8  number of events
 * 12  not used, 0
 * </pre>
 */
public final class EventBlock {

    public static final int HEADER_BYTES = 16;

    private static final int MAGIC = 0x56454441; // "ADEV" in little-endian order
    private static final byte VERSION = 1;

    private static final Device[] DEVICES = byCode(Device.values());
    private static final ClickVerdict[] VERDICTS = byCode(ClickVerdict.values());

    private EventBlock() {}

    /** Writes the header at the front of {@code block}. The events follow at {@link #HEADER_BYTES}. */
    public static void writeHeader(ByteBuffer block, int server, int events) {
        ByteBuffer header = block.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(0, MAGIC);
        header.put(4, VERSION);
        header.put(5, (byte) 0);
        header.putShort(6, (short) server);
        header.putInt(8, events);
        header.putInt(12, 0);
    }

    /** A newer program wrote the block. It is good, only not for this one, and whoever skips it loses events. */
    public static final class UnknownVersionException extends IllegalArgumentException {
        private static final long serialVersionUID = 1;

        private UnknownVersionException(byte version) {
            super("a block of version " + version + ", and only " + VERSION + " is known here");
        }
    }

    /**
     * Checks a block and says how many events it holds.
     *
     * @throws UnknownVersionException if the block is of another version
     * @throws IllegalArgumentException if this is no whole block
     */
    public static int countEvents(ByteBuffer block) {
        ByteBuffer view = block.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int start = view.position();
        if (view.remaining() < HEADER_BYTES || view.getInt(start) != MAGIC) {
            throw new IllegalArgumentException("not a block of events: " + view.remaining() + " bytes");
        }
        if (view.get(start + 4) != VERSION) {
            throw new UnknownVersionException(view.get(start + 4));
        }
        int events = view.getInt(start + 8);
        if (events < 0 || view.remaining() != HEADER_BYTES + (long) events * EventLayout.BYTES) {
            throw new IllegalArgumentException(
                    "a block of " + events + " events cannot have " + view.remaining() + " bytes");
        }
        return events;
    }

    /** Reads one event of a block that {@link #countEvents} has accepted. */
    public static Event read(ByteBuffer block, int index) {
        ByteBuffer view = block.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int at = view.position() + HEADER_BYTES + index * EventLayout.BYTES;
        byte[] country = {view.get(at + EventLayout.COUNTRY), view.get(at + EventLayout.COUNTRY + 1)};
        return new Event(
                kind(view.get(at + EventLayout.KIND)),
                pick(VERDICTS, view.get(at + EventLayout.VERDICT), "verdict"),
                view.getLong(at + EventLayout.TIME),
                view.getLong(at + EventLayout.IMPRESSION),
                view.getInt(at + EventLayout.CAMPAIGN),
                view.getLong(at + EventLayout.USER),
                view.getLong(at + EventLayout.KEYWORD),
                view.getLong(at + EventLayout.PRICE),
                view.getInt(at + EventLayout.SLOT),
                view.getFloat(at + EventLayout.CLICK_CHANCE),
                new String(country, US_ASCII),
                pick(DEVICES, view.get(at + EventLayout.DEVICE), "device"));
    }

    private static Event.Kind kind(byte code) {
        for (Event.Kind kind : Event.Kind.values()) {
            if (kind.code() == code) {
                return kind;
            }
        }
        throw new IllegalArgumentException("no kind of event has the code " + code);
    }

    private static <T> T pick(T[] values, byte code, String what) {
        if (code < 0 || code >= values.length) {
            throw new IllegalArgumentException("no " + what + " has the code " + code);
        }
        return values[code];
    }

    private static Device[] byCode(Device[] devices) {
        Device[] sorted = devices.clone();
        for (Device device : devices) {
            sorted[device.code()] = device;
        }
        return sorted;
    }

    private static ClickVerdict[] byCode(ClickVerdict[] verdicts) {
        ClickVerdict[] sorted = verdicts.clone();
        for (ClickVerdict verdict : verdicts) {
            sorted[verdict.code()] = verdict;
        }
        return sorted;
    }
}
