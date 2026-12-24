package dev.tkachuk.adnet.writer;

import static java.nio.charset.StandardCharsets.US_ASCII;

import dev.tkachuk.adnet.contracts.Event;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Rows of the table {@code events} in ClickHouse's RowBinary format: column after column, in little-endian order. */
final class EventRows {

    /** The columns in the order in which {@link #add} writes them. */
    static final String COLUMNS = "time, kind, verdict, impression_id, campaign_id, user_hash, keyword_hash,"
            + " price_micros, slot, click_chance, country, device";

    private static final int ROW_BYTES = 8 + 1 + 1 + 8 + 4 + 8 + 8 + 8 + 4 + 4 + 2 + 1;

    private final ByteBuffer rows;
    private long newestMillis;

    EventRows(int capacity) {
        this.rows = ByteBuffer.allocate(capacity * ROW_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    }

    void add(Event event) {
        newestMillis = Math.max(newestMillis, event.timeMillis());
        rows.putLong(event.timeMillis());
        rows.put((byte) event.kind().code());
        rows.put((byte) event.verdict().code());
        rows.putLong(event.impressionId());
        rows.putInt(event.campaignId());
        rows.putLong(event.userHash());
        rows.putLong(event.keywordHash());
        rows.putLong(event.priceMicros());
        rows.putInt(event.slot());
        rows.putFloat(event.clickChance());
        rows.put(event.country().getBytes(US_ASCII));
        rows.put((byte) event.device().code());
    }

    int count() {
        return rows.position() / ROW_BYTES;
    }

    /** The time of the newest event. */
    long newestMillis() {
        return newestMillis;
    }

    byte[] array() {
        return rows.array();
    }

    int length() {
        return rows.position();
    }
}
