package dev.tkachuk.adnet.loop;

import static org.openjdk.jcstress.annotations.Expect.ACCEPTABLE;
import static org.openjdk.jcstress.annotations.Expect.FORBIDDEN;

import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.ZZ_Result;

/** Whether a loop that falls asleep can miss a task that comes in at that moment. */
public final class SleepFlagStress {

    private SleepFlagStress() {}

    /** First: did the loop find nothing and go to sleep? Second: did the writer wake it? */
    @JCStressTest
    @Outcome(id = "true, true", expect = ACCEPTABLE, desc = "The loop slept and was woken.")
    @Outcome(id = "false, true", expect = ACCEPTABLE, desc = "The loop saw the task, and was woken for nothing.")
    @Outcome(id = "false, false", expect = ACCEPTABLE, desc = "The loop was not asleep yet, and saw the task.")
    @Outcome(id = "true, false", expect = FORBIDDEN, desc = "The loop sleeps, and nobody has woken it.")
    @State
    public static class FallingAsleep {
        private final MpscQueue<Integer> queue = new MpscQueue<>(2);
        private final SleepFlag flag = new SleepFlag();

        @Actor
        public void loop(ZZ_Result result) {
            flag.prepare();
            result.r1 = queue.isEmpty();
        }

        @Actor
        public void writer(ZZ_Result result) {
            queue.offer(1);
            result.r2 = flag.wake();
        }
    }

    @JCStressTest
    @Outcome(id = "true, false", expect = ACCEPTABLE, desc = "The first writer wakes the loop.")
    @Outcome(id = "false, true", expect = ACCEPTABLE, desc = "The second writer wakes the loop.")
    @State
    public static class OneSystemCallIsEnough {
        private final SleepFlag flag = new SleepFlag();

        public OneSystemCallIsEnough() {
            flag.prepare();
        }

        @Actor
        public void first(ZZ_Result result) {
            result.r1 = flag.wake();
        }

        @Actor
        public void second(ZZ_Result result) {
            result.r2 = flag.wake();
        }
    }
}
