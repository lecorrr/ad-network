package dev.tkachuk.adnet.engine;

import static dev.tkachuk.adnet.engine.Samples.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ImpressionIdsTest {

    @Test
    void saysWhenAndWhereTheAdWasServed() {
        long id = new ImpressionIds(1023, 15).next(NOW);

        assertThat(id).isPositive();
        assertThat(ImpressionIds.timeMillis(id)).isEqualTo(NOW);
        assertThat(ImpressionIds.server(id)).isEqualTo(1023);
    }

    @Test
    void neverGivesTheSameNumberTwice() {
        ImpressionIds ids = new ImpressionIds(3, 2);
        Set<Long> given = new HashSet<>();
        long last = 0;
        // More a millisecond than there are numbers for, and a clock that is set back in between.
        for (int i = 0; i < 3_000; i++) {
            long id = ids.next(i < 2_000 ? NOW + i / 1_000 : NOW - 5_000);
            assertThat(id).isGreaterThan(last);
            last = id;
            given.add(id);
        }

        assertThat(given).hasSize(3_000);
    }

    @Test
    void catchesUpWithTheClockAfterARush() {
        ImpressionIds ids = new ImpressionIds(3, 2);
        for (int i = 0; i < 1_000; i++) {
            ids.next(NOW);
        }

        assertThat(ImpressionIds.timeMillis(ids.next(NOW + 10))).isEqualTo(NOW + 10);
    }

    @Test
    void keepsServersAndLoopsApart() {
        Set<Long> ids = new HashSet<>();
        for (int server = 0; server < 4; server++) {
            for (int loop = 0; loop <= ImpressionIds.MAX_LOOP; loop++) {
                ids.add(new ImpressionIds(server, loop).next(NOW));
            }
        }

        assertThat(ids).hasSize(64);
    }

    @ParameterizedTest
    @CsvSource({"-1, 0", "1024, 0", "0, -1", "0, 16"})
    void refusesNumbersThatDoNotFit(int server, int loop) {
        assertThatIllegalArgumentException().isThrownBy(() -> new ImpressionIds(server, loop));
    }
}
