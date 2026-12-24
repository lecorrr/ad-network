package dev.tkachuk.adnet.loop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class BufferPoolTest {

    private final BufferPool pool = new BufferPool(2);

    @ParameterizedTest
    @CsvSource({"0,1024", "1,1024", "1024,1024", "1025,2048", "16384,16384", "16385,32768", "1048576,1048576"})
    void lendsTheSmallestSizeThatFits(int atLeast, int capacity) {
        assertThat(pool.take(atLeast).capacity()).isEqualTo(capacity);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, (1 << 20) + 1})
    void refusesSizesItDoesNotKeep(int atLeast) {
        assertThatThrownBy(() -> pool.take(atLeast)).isInstanceOf(IllegalArgumentException.class);
        assertThat(pool.lent()).isZero();
    }

    @Test
    void lendsAReturnedBufferAgainAndCleared() {
        ByteBuffer first = pool.take(100);
        first.put((byte) 1).flip();
        pool.giveBack(first);
        ByteBuffer second = pool.take(100);
        assertThat(second).isSameAs(first);
        assertThat(second.remaining()).isEqualTo(1024);
        assertThat(pool.lent()).isEqualTo(1);
    }

    @Test
    void keepsNoMoreBuffersThanItWasToldTo() {
        ByteBuffer first = pool.take(1);
        ByteBuffer second = pool.take(1);
        ByteBuffer third = pool.take(1);
        pool.giveBack(first);
        pool.giveBack(second);
        pool.giveBack(third);
        assertThat(pool.take(1)).isSameAs(second);
        assertThat(pool.take(1)).isSameAs(first);
        assertThat(pool.take(1)).isNotSameAs(third);
    }

    @Test
    void noticesABufferThatIsNotItsOwn() {
        assertThatThrownBy(() -> pool.giveBack(ByteBuffer.allocate(1024))).hasMessageContaining("not a buffer");
        assertThatThrownBy(() -> pool.giveBack(ByteBuffer.allocateDirect(1000))).hasMessageContaining("not a buffer");
        assertThatThrownBy(() -> pool.giveBack(ByteBuffer.allocateDirect(1024))).hasMessageContaining("came back");
    }

    @Test
    void noticesABufferThatComesBackTwice() {
        ByteBuffer buffer = pool.take(1);
        pool.take(1);
        pool.giveBack(buffer);
        assertThatThrownBy(() -> pool.giveBack(buffer)).isInstanceOf(AssertionError.class);
    }
}
