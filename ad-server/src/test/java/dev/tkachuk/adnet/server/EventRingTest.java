package dev.tkachuk.adnet.server;

import static dev.tkachuk.adnet.server.Samples.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.tkachuk.adnet.contracts.ClickVerdict;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Event;
import dev.tkachuk.adnet.contracts.EventBlock;
import dev.tkachuk.adnet.contracts.EventLayout;
import dev.tkachuk.adnet.engine.AdTicket;
import dev.tkachuk.adnet.engine.ImpressionIds;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class EventRingTest {

    private final ImpressionIds ids = new ImpressionIds(Samples.SERVER, 0);

    @Test
    void bringsAnEventToTheOtherSide() {
        EventRing ring = new EventRing(4);
        AdTicket ticket = Samples.ticket(ids, NOW, 5_000);
        ring.add(Event.Kind.CLICK, ClickVerdict.CHARGED, NOW + 1_500, 5_000, ticket);

        assertThat(drain(ring, 10))
                .containsExactly(new Event(
                        Event.Kind.CLICK,
                        ClickVerdict.CHARGED,
                        NOW + 1_500,
                        ticket.impressionId(),
                        17,
                        0xABCDEFL,
                        99,
                        5_000,
                        3,
                        0.25f,
                        "UA",
                        Device.MOBILE));
        assertThat(drain(ring, 10)).isEmpty();
    }

    @Test
    void saysWhenItIsFullAndGoesOnWhenThereIsRoomAgain() {
        EventRing ring = new EventRing(4);
        for (int i = 0; i < 4; i++) {
            assertThat(ring.hasRoom()).isTrue();
            add(ring, i);
        }
        assertThat(ring.hasRoom()).isFalse();
        assertThatThrownBy(() -> add(ring, 4)).isInstanceOf(IllegalStateException.class);
        assertThat(ring.size()).isEqualTo(4);

        assertThat(prices(drain(ring, 3))).containsExactly(0L, 1L, 2L);
        assertThat(ring.hasRoom()).isTrue();
        add(ring, 4);
        add(ring, 5);
        assertThat(ring.size()).isEqualTo(3);
        // These lie around the end of the memory.
        assertThat(prices(drain(ring, 10))).containsExactly(3L, 4L, 5L);
        assertThat(ring.size()).isZero();
    }

    @Test
    void refusesACapacityThatIsNoPowerOfTwo() {
        assertThatThrownBy(() -> new EventRing(100)).hasMessageContaining("100");
    }

    @Test
    void keepsAllEventsInOrderBetweenTwoThreads() throws Exception {
        int count = 3_000_000;
        EventRing ring = new EventRing(1 << 10);
        CompletableFuture<Void> loop = CompletableFuture.runAsync(() -> {
            AdTicket ticket = Samples.ticket(ids, NOW, 1);
            for (int i = 0; i < count; i++) {
                while (!ring.hasRoom()) {
                    Thread.onSpinWait();
                }
                // The time and the price come from the same number, so half an event would show.
                ring.add(Event.Kind.VIEW, ClickVerdict.NONE, NOW + i, i, ticket);
            }
        });

        ByteBuffer block = ByteBuffer.allocate(300 * EventLayout.BYTES).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        long next = 0;
        while (next < count) {
            block.clear();
            int drained = ring.drainTo(block);
            for (int i = 0; i < drained; i++) {
                long price = block.getLong(i * EventLayout.BYTES + EventLayout.PRICE);
                long time = block.getLong(i * EventLayout.BYTES + EventLayout.TIME);
                if (price != next || time != NOW + next) {
                    assertThat(price).isEqualTo(next);
                    assertThat(time).isEqualTo(NOW + next);
                }
                next++;
            }
        }
        loop.get();
        assertThat(ring.size()).isZero();
    }

    private void add(EventRing ring, long price) {
        ring.add(Event.Kind.VIEW, ClickVerdict.NONE, NOW, price, Samples.ticket(ids, NOW, 1));
    }

    private static List<Long> prices(List<Event> events) {
        return events.stream().map(Event::priceMicros).toList();
    }

    private static List<Event> drain(EventRing ring, int atMost) {
        ByteBuffer block = ByteBuffer.allocate(EventBlock.HEADER_BYTES + atMost * EventLayout.BYTES)
                .position(EventBlock.HEADER_BYTES);
        int count = ring.drainTo(block);
        block.flip();
        EventBlock.writeHeader(block, 1, count);
        assertThat(EventBlock.countEvents(block)).isEqualTo(count);
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            events.add(EventBlock.read(block, i));
        }
        return events;
    }
}
