package dev.tkachuk.adnet.server;

import static org.openjdk.jcstress.annotations.Expect.ACCEPTABLE;

import dev.tkachuk.adnet.contracts.ClickVerdict;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Event;
import dev.tkachuk.adnet.contracts.EventLayout;
import dev.tkachuk.adnet.engine.AdTicket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.II_Result;

/** The way of the events from a loop to the publisher. */
public final class EventRingStress {

    private EventRingStress() {}

    private static void add(EventRing ring, int number) {
        AdTicket ticket =
                new AdTicket(number, number, number, number, number, number, number, (short) number, Device.TABLET);
        ring.add(Event.Kind.CLICK, ClickVerdict.CHARGED, number, number, ticket);
    }

    /** How many events of the block are whole: the number is the same at its first, middle and last field. */
    private static int whole(ByteBuffer block, int firstNumber) {
        int whole = 0;
        for (int at = 0; at < block.position(); at += EventLayout.BYTES) {
            int number = firstNumber + whole;
            if (block.get(at + EventLayout.KIND) == Event.Kind.CLICK.code()
                    && block.getInt(at + EventLayout.CAMPAIGN) == number
                    && block.getLong(at + EventLayout.TIME) == number
                    && block.getLong(at + EventLayout.IMPRESSION) == number
                    && block.getLong(at + EventLayout.USER) == number
                    && block.getLong(at + EventLayout.PRICE) == number
                    && block.getInt(at + EventLayout.SLOT) == number
                    && block.get(at + EventLayout.DEVICE) == Device.TABLET.code()) {
                whole++;
            }
        }
        return whole;
    }

    private static ByteBuffer block() {
        return ByteBuffer.allocate(2 * EventLayout.BYTES).order(ByteOrder.LITTLE_ENDIAN);
    }

    /** First: how many events the publisher got. Second: how many of them are whole. */
    @JCStressTest
    @Outcome(id = "0, 0", expect = ACCEPTABLE, desc = "The publisher came too early.")
    @Outcome(id = "1, 1", expect = ACCEPTABLE, desc = "One event, whole.")
    @Outcome(id = "2, 2", expect = ACCEPTABLE, desc = "Two events, whole and in their order.")
    @State
    public static class ThePublisherSeesWholeEvents {
        private final EventRing ring = new EventRing(2);
        private final ByteBuffer block = block();

        @Actor
        public void loop() {
            add(ring, 1);
            add(ring, 2);
        }

        @Actor
        public void publisher(II_Result result) {
            result.r1 = ring.drainTo(block);
            result.r2 = whole(block, 1);
        }
    }

    /** First: did the loop get the place again? Second: is the event whole that was there before? */
    @JCStressTest
    @Outcome(id = "0, 1", expect = ACCEPTABLE, desc = "It was still full.")
    @Outcome(
            id = "1, 1",
            expect = ACCEPTABLE,
            desc = "The loop used the place after the publisher had copied the event.")
    @State
    public static class NothingUnreadIsOverwritten {
        private final EventRing ring = new EventRing(1);
        private final ByteBuffer block = block();

        public NothingUnreadIsOverwritten() {
            add(ring, 1);
        }

        @Actor
        public void loop(II_Result result) {
            if (ring.hasRoom()) {
                add(ring, 2);
                result.r1 = 1;
            }
        }

        @Actor
        public void publisher(II_Result result) {
            block.limit(EventLayout.BYTES);
            ring.drainTo(block);
            result.r2 = whole(block, 1);
        }
    }
}
