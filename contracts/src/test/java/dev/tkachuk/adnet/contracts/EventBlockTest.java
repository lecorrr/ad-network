package dev.tkachuk.adnet.contracts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

class EventBlockTest {

    private final ByteBuffer block =
            ByteBuffer.allocate(EventBlock.HEADER_BYTES + 2 * EventLayout.BYTES).order(ByteOrder.LITTLE_ENDIAN);

    @Test
    void readsBackWhatLiesAtTheAgreedPlaces() {
        EventBlock.writeHeader(block, 7, 2);
        int at = EventBlock.HEADER_BYTES + EventLayout.BYTES;
        block.put(EventBlock.HEADER_BYTES, (byte) 1);
        block.put(at + EventLayout.KIND, (byte) 2)
                .put(at + EventLayout.VERDICT, (byte) 3)
                .put(at + EventLayout.COUNTRY, (byte) 'U')
                .put(at + EventLayout.COUNTRY + 1, (byte) 'A')
                .putInt(at + EventLayout.CAMPAIGN, 42)
                .putLong(at + EventLayout.TIME, 1_766_500_000_123L)
                .putLong(at + EventLayout.IMPRESSION, 11)
                .putLong(at + EventLayout.USER, -12)
                .putLong(at + EventLayout.KEYWORD, 13)
                .putLong(at + EventLayout.PRICE, 250_000)
                .putInt(at + EventLayout.SLOT, 15)
                .putFloat(at + EventLayout.CLICK_CHANCE, 0.25f)
                .put(at + EventLayout.DEVICE, (byte) 2);

        assertThat(EventBlock.countEvents(block)).isEqualTo(2);
        assertThat(EventBlock.read(block, 0).kind()).isEqualTo(Event.Kind.VIEW);
        assertThat(EventBlock.read(block, 1))
                .isEqualTo(new Event(
                        Event.Kind.CLICK,
                        ClickVerdict.TOO_FAST,
                        1_766_500_000_123L,
                        11,
                        42,
                        -12,
                        13,
                        250_000,
                        15,
                        0.25f,
                        "UA",
                        Device.TABLET));
    }

    @Test
    void refusesWhatIsNotAWholeBlockOfAKnownVersion() {
        assertThatThrownBy(() -> EventBlock.countEvents(ByteBuffer.allocate(3))).hasMessageContaining("not a block");
        assertThatThrownBy(() -> EventBlock.countEvents(block)).hasMessageContaining("not a block");
        EventBlock.writeHeader(block, 7, 3);
        assertThatThrownBy(() -> EventBlock.countEvents(block)).hasMessageContaining("3 events cannot have 144 bytes");
        EventBlock.writeHeader(block, 7, -1);
        assertThatThrownBy(() -> EventBlock.countEvents(block)).hasMessageContaining("cannot have");
        block.put(4, (byte) 9);
        assertThatThrownBy(() -> EventBlock.countEvents(block))
                .as("a type of its own, since this one must not be skipped")
                .isInstanceOf(EventBlock.UnknownVersionException.class)
                .hasMessageContaining("version 9");
    }

    @Test
    void takesABlockWithoutEvents() {
        ByteBuffer empty = ByteBuffer.allocate(EventBlock.HEADER_BYTES);
        EventBlock.writeHeader(empty, 7, 0);

        assertThat(EventBlock.countEvents(empty)).isZero();
    }

    @Test
    void refusesCodesItDoesNotKnow() {
        EventBlock.writeHeader(block, 7, 2);
        assertThatThrownBy(() -> EventBlock.read(block, 0)).hasMessageContaining("kind");
        for (int code : new int[] {-1, 8}) {
            block.put(EventBlock.HEADER_BYTES, (byte) 1)
                    .put(EventBlock.HEADER_BYTES + EventLayout.VERDICT, (byte) code);
            assertThatThrownBy(() -> EventBlock.read(block, 0)).hasMessageContaining("no verdict has the code " + code);
        }
    }

    /** The codes are written in Kafka and ClickHouse for years. */
    @Test
    void codesNeverChangeTheirMeaning() {
        assertThat(Device.values()).extracting(Device::code).containsExactly(0, 1, 2);
        assertThat(ClickVerdict.values()).extracting(ClickVerdict::code).containsExactly(0, 1, 2, 3, 4, 5, 6, 7);
        assertThat(Event.Kind.values()).extracting(Event.Kind::code).containsExactly(1, 2);
    }
}
