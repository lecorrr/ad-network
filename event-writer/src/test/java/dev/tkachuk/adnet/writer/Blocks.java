package dev.tkachuk.adnet.writer;

import static java.nio.charset.StandardCharsets.US_ASCII;

import dev.tkachuk.adnet.contracts.ClickVerdict;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Event;
import dev.tkachuk.adnet.contracts.EventBlock;
import dev.tkachuk.adnet.contracts.EventLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.stream.IntStream;

/** Blocks of events as an ad server writes them. */
final class Blocks {

    /** 2026-12-14, a Monday, 10:00 UTC. */
    static final long NOW = 1_797_242_400_000L;

    private Blocks() {}

    /** So many events with impressions from {@code first} on: nine views and a charged click, and again. */
    static byte[] of(int first, int count) {
        return of(IntStream.range(first, first + count).mapToObj(Blocks::event).toList());
    }

    static Event event(int impression) {
        boolean click = impression % 10 == 9;
        return new Event(
                click ? Event.Kind.CLICK : Event.Kind.VIEW,
                click ? ClickVerdict.CHARGED : ClickVerdict.NONE,
                NOW + impression,
                impression,
                1 + impression % 3,
                impression % 100,
                77,
                click ? 250_000 : 0,
                5,
                0.125f,
                "UA",
                Device.MOBILE);
    }

    static byte[] of(List<Event> events) {
        ByteBuffer block = ByteBuffer.allocate(EventBlock.HEADER_BYTES + events.size() * EventLayout.BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        EventBlock.writeHeader(block, 7, events.size());
        for (int i = 0; i < events.size(); i++) {
            Event event = events.get(i);
            int at = EventBlock.HEADER_BYTES + i * EventLayout.BYTES;
            block.put(at + EventLayout.KIND, (byte) event.kind().code());
            block.put(at + EventLayout.VERDICT, (byte) event.verdict().code());
            block.put(at + EventLayout.COUNTRY, event.country().getBytes(US_ASCII));
            block.putInt(at + EventLayout.CAMPAIGN, event.campaignId());
            block.putLong(at + EventLayout.TIME, event.timeMillis());
            block.putLong(at + EventLayout.IMPRESSION, event.impressionId());
            block.putLong(at + EventLayout.USER, event.userHash());
            block.putLong(at + EventLayout.KEYWORD, event.keywordHash());
            block.putLong(at + EventLayout.PRICE, event.priceMicros());
            block.putInt(at + EventLayout.SLOT, event.slot());
            block.putFloat(at + EventLayout.CLICK_CHANCE, event.clickChance());
            block.put(at + EventLayout.DEVICE, (byte) event.device().code());
        }
        return block.array();
    }
}
