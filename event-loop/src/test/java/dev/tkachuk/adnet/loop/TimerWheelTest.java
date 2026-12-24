package dev.tkachuk.adnet.loop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TimerWheelTest {

    /** A start just before the clock's numbers overflow: nanoTime may be anywhere. */
    private static final long START = Long.MAX_VALUE - 5_000;

    private static final long TICK = 10;

    private final TimerWheel wheel = new TimerWheel(START, TICK, 64);
    private final List<String> gone = new ArrayList<>();

    @Test
    void goesOffAtTheFirstTickThatIsNotTooEarly() {
        wheel.schedule(START + 25, () -> gone.add("25"));
        advanceTo(29);
        assertThat(gone).isEmpty();
        advanceTo(30);
        assertThat(gone).containsExactly("25");
        advanceTo(1000);
        assertThat(gone).containsExactly("25");
    }

    @Test
    void waitsForItsRoundWhenTheTimerIsFurtherAwayThanTheWheelIsLong() {
        wheel.schedule(START + 64 * TICK * 3 + 50, () -> gone.add("far"));
        wheel.schedule(START + 50, () -> gone.add("near"));
        advanceTo(50);
        assertThat(gone).containsExactly("near");
        advanceTo(64 * TICK * 3 + 49);
        assertThat(gone).containsExactly("near");
        advanceTo(64 * TICK * 3 + 50);
        assertThat(gone).containsExactly("near", "far");
    }

    @Test
    void aCancelledTimerDoesNotGoOffEvenIfItWasDueInTheSameRound() {
        Timer[] second = new Timer[1];
        wheel.schedule(START + 10, () -> gone.add("cancelled: " + second[0].cancel()));
        second[0] = wheel.schedule(START + 20, () -> gone.add("second"));
        advanceTo(100);
        assertThat(gone).containsExactly("cancelled: true");
        assertThat(second[0].cancel()).isFalse();
        assertThat(wheel.nanosToNext(START + 100)).isEqualTo(TimerWheel.NEVER);
    }

    @Test
    void aTimerSetByAnotherOneWaitsForTheNextTick() {
        wheel.schedule(START + 10, () -> wheel.schedule(START, () -> gone.add("inner")));
        advanceTo(10);
        assertThat(gone).isEmpty();
        advanceTo(20);
        assertThat(gone).containsExactly("inner");
    }

    @Test
    void sleepsUntilTheNextTimerAndNeverLonger() {
        assertThat(wheel.nanosToNext(START)).isEqualTo(TimerWheel.NEVER);
        wheel.schedule(START + 630, () -> {});
        assertThat(wheel.nanosToNext(START)).isEqualTo(630);
        Timer earlier = wheel.schedule(START + 95, () -> {});
        assertThat(wheel.nanosToNext(START + 3)).isEqualTo(97);
        assertThat(wheel.nanosToNext(START + 500)).isZero();
        earlier.cancel();
        advanceTo(100);
        assertThat(wheel.nanosToNext(START + 100)).isEqualTo(530);
    }

    /** The wheel against a plain map from timer to deadline, over random steps, pauses and cancellations. */
    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4, 5, 6, 7, 8})
    void agreesWithASimpleModel(long seed) {
        Random random = new Random(seed);
        Map<Integer, Long> expected = new HashMap<>();
        Map<Integer, Timer> timers = new HashMap<>();
        long now = 0;
        for (int step = 0; step < 5_000; step++) {
            int id = step;
            if (random.nextInt(3) > 0) {
                long deadline = now + random.nextInt(random.nextInt(20) == 0 ? 5_000 : 300);
                timers.put(id, wheel.schedule(START + deadline, () -> gone.add(Integer.toString(id))));
                expected.put(id, Math.max(Math.ceilDiv(deadline, TICK), Math.floorDiv(now, TICK) + 1));
            }
            if (random.nextInt(4) == 0) {
                int victim = random.nextInt(step + 1);
                Timer timer = timers.get(victim);
                if (timer != null) {
                    assertThat(timer.cancel()).isEqualTo(expected.remove(victim) != null);
                }
            }
            long untilNext = wheel.nanosToNext(START + now);
            now += random.nextInt(random.nextInt(50) == 0 ? 2_000 : 25);
            long tick = Math.floorDiv(now, TICK);
            List<String> due = expected.entrySet().stream()
                    .filter(entry -> entry.getValue() <= tick)
                    .map(entry -> Integer.toString(entry.getKey()))
                    .toList();
            if (!due.isEmpty()) {
                assertThat(untilNext).isNotEqualTo(TimerWheel.NEVER);
            }
            advanceTo(now);
            assertThat(gone).as("seed %d, step %d", seed, step).containsExactlyInAnyOrderElementsOf(due);
            gone.clear();
            expected.values().removeIf(deadlineTick -> deadlineTick <= tick);
        }
    }

    @Test
    void refusesAWheelThatCannotTurn() {
        assertThatThrownBy(() -> new TimerWheel(0, 0, 64)).hasMessageContaining("tick");
        assertThatThrownBy(() -> new TimerWheel(0, 10, 100)).hasMessageContaining("power of two");
        assertThatThrownBy(() -> new TimerWheel(0, 10, 32)).hasMessageContaining("power of two");
    }

    private void advanceTo(long nanosAfterStart) {
        wheel.advance(START + nanosAfterStart, Runnable::run);
    }
}
