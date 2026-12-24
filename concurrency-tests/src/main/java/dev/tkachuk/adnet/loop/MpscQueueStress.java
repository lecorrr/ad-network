package dev.tkachuk.adnet.loop;

import static org.openjdk.jcstress.annotations.Expect.ACCEPTABLE;

import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Arbiter;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.III_Result;
import org.openjdk.jcstress.infra.results.II_Result;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/** The queue through which other threads hand work to a loop. */
public final class MpscQueueStress {

    private MpscQueueStress() {}

    private static int poll(MpscQueue<Integer> queue) {
        Integer item = queue.poll();
        return item == null ? 0 : item;
    }

    @JCStressTest
    @Outcome(id = "2, 3", expect = ACCEPTABLE, desc = "Both items have arrived, each of them once.")
    @State
    public static class NothingIsLost {
        private final MpscQueue<Integer> queue = new MpscQueue<>(2);
        private int count;
        private int sum;

        @Actor
        public void writeOne() {
            queue.offer(1);
        }

        @Actor
        public void writeTwo() {
            queue.offer(2);
        }

        @Actor
        public void read() {
            take();
            take();
        }

        @Arbiter
        public void readTheRest(II_Result result) {
            take();
            take();
            result.r1 = count;
            result.r2 = sum;
        }

        private void take() {
            int item = poll(queue);
            if (item != 0) {
                count++;
                sum += item;
            }
        }
    }

    @JCStressTest
    @Outcome(id = "0, 0", expect = ACCEPTABLE, desc = "The reader came too early.")
    @Outcome(id = "0, 1", expect = ACCEPTABLE, desc = "The reader came too early for its first look.")
    @Outcome(id = "1, 0", expect = ACCEPTABLE, desc = "The second item was not there yet.")
    @Outcome(id = "1, 2", expect = ACCEPTABLE, desc = "Both in their order.")
    @State
    public static class OneWriterKeepsItsOrder {
        private final MpscQueue<Integer> queue = new MpscQueue<>(2);

        @Actor
        public void write() {
            queue.offer(1);
            queue.offer(2);
        }

        @Actor
        public void read(II_Result result) {
            result.r1 = poll(queue);
            result.r2 = poll(queue);
        }
    }

    @JCStressTest
    @Outcome(id = "true, false", expect = ACCEPTABLE, desc = "The first writer got the place.")
    @Outcome(id = "false, true", expect = ACCEPTABLE, desc = "The second writer got the place.")
    @State
    public static class OneWriterGetsTheLastPlace {
        private final MpscQueue<Integer> queue = new MpscQueue<>(1);

        @Actor
        public void first(ZZ_Result result) {
            result.r1 = queue.offer(1);
        }

        @Actor
        public void second(ZZ_Result result) {
            result.r2 = queue.offer(2);
        }
    }

    /** The place that the reader leaves is the one that the writer takes. */
    @JCStressTest
    @Outcome(id = "1, 1, 2", expect = ACCEPTABLE, desc = "There was room again, and the new item is there.")
    @Outcome(id = "1, 0, 0", expect = ACCEPTABLE, desc = "It was still full, and the writer was told so.")
    @State
    public static class APlaceIsUsedAgain {
        private final MpscQueue<Integer> queue = new MpscQueue<>(1);

        public APlaceIsUsedAgain() {
            queue.offer(1);
        }

        @Actor
        public void read(III_Result result) {
            result.r1 = poll(queue);
        }

        @Actor
        public void write(III_Result result) {
            result.r2 = queue.offer(2) ? 1 : 0;
        }

        @Arbiter
        public void readTheRest(III_Result result) {
            result.r3 = poll(queue);
        }
    }
}
