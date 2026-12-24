package dev.tkachuk.adnet.engine;

import static org.openjdk.jcstress.annotations.Expect.ACCEPTABLE;

import dev.tkachuk.adnet.engine.CountTable.WhenFull;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Arbiter;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.IIII_Result;
import org.openjdk.jcstress.infra.results.II_Result;

/** The table that remembers which ads were clicked. If two threads could both get 1, a click would be charged twice. */
public final class CountTableStress {

    private static final int PERIOD = 5;

    private CountTableStress() {}

    /** All keys fall into the only bucket, with a tag of their own. */
    private static long key(int number) {
        return (long) number << 24;
    }

    @JCStressTest
    @Outcome(id = "1, 2", expect = ACCEPTABLE, desc = "The first thread was first.")
    @Outcome(id = "2, 1", expect = ACCEPTABLE, desc = "The second thread was first.")
    @State
    public static class OneIsTheFirst {
        private final CountTable table = new CountTable(8, 2, WhenFull.REFUSE);

        @Actor
        public void first(II_Result result) {
            result.r1 = table.add(key(1), PERIOD);
        }

        @Actor
        public void second(II_Result result) {
            result.r2 = table.add(key(1), PERIOD);
        }
    }

    /** Both see the same free entry, and one of them has to look for another. */
    @JCStressTest
    @Outcome(id = "1, 1, 1, 1", expect = ACCEPTABLE, desc = "Both keys are there.")
    @State
    public static class TwoKeysOneFreeEntry {
        private final CountTable table = new CountTable(8, 2, WhenFull.REFUSE);

        @Actor
        public void first(IIII_Result result) {
            result.r1 = table.add(key(1), PERIOD);
        }

        @Actor
        public void second(IIII_Result result) {
            result.r2 = table.add(key(2), PERIOD);
        }

        @Arbiter
        public void count(IIII_Result result) {
            result.r3 = table.count(key(1), PERIOD);
            result.r4 = table.count(key(2), PERIOD);
        }
    }

    /** Seven entries are in use, and the last one is from a time that nobody asks about any more. */
    @JCStressTest
    @Outcome(id = "1, -1", expect = ACCEPTABLE, desc = "The first key got the old entry, the second was refused.")
    @Outcome(id = "-1, 1", expect = ACCEPTABLE, desc = "The second key got the old entry, the first was refused.")
    @State
    public static class TwoKeysOneOldEntry {
        private final CountTable table = new CountTable(8, 2, WhenFull.REFUSE);

        public TwoKeysOneOldEntry() {
            table.add(key(10), PERIOD - 2);
            for (int i = 11; i <= 17; i++) {
                table.add(key(i), PERIOD - 1);
            }
        }

        @Actor
        public void first(II_Result result) {
            result.r1 = table.add(key(1), PERIOD);
        }

        @Actor
        public void second(II_Result result) {
            result.r2 = table.add(key(2), PERIOD);
        }
    }
}
