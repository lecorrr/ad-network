package dev.tkachuk.adnet.server;

import static dev.tkachuk.adnet.server.Samples.NOW;
import static dev.tkachuk.adnet.server.Samples.SERVER;
import static dev.tkachuk.adnet.server.Samples.TODAY;
import static dev.tkachuk.adnet.server.Samples.UNIT;
import static dev.tkachuk.adnet.server.Samples.ticket;
import static org.assertj.core.api.Assertions.assertThat;

import dev.tkachuk.adnet.contracts.ClickVerdict;
import dev.tkachuk.adnet.engine.AdRequest;
import dev.tkachuk.adnet.engine.AdTicket;
import dev.tkachuk.adnet.engine.Budget;
import dev.tkachuk.adnet.engine.ImpressionIds;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class JudgeTest {

    private static final long MINUTE = 60_000;

    private final ImpressionIds ids = new ImpressionIds(SERVER, 0);
    private final Budget budget = new Budget();
    private final Judge judge = new Judge(SERVER, NOW - 60 * MINUTE, 10_000);

    @BeforeEach
    void lend() {
        budget.lend(TODAY, 10 * UNIT);
    }

    @Test
    void chargesAGoodClickOnce() {
        AdTicket ticket = ticket(ids, NOW, UNIT);
        assertThat(judge.judgeClick(ticket, budget, NOW + 2_000)).isEqualTo(ClickVerdict.CHARGED);
        assertThat(judge.judgeClick(ticket, budget, NOW + 2_000)).isEqualTo(ClickVerdict.REPEATED);
        assertThat(judge.judgeClick(ticket, budget, NOW + 29 * MINUTE)).isEqualTo(ClickVerdict.REPEATED);
        assertThat(budget.left(TODAY)).isEqualTo(9 * UNIT);
    }

    @Test
    void doesNotChargeAClickThatIsFasterThanAPerson() {
        AdTicket ticket = ticket(ids, NOW, UNIT);
        assertThat(judge.judgeClick(ticket, budget, NOW + 999)).isEqualTo(ClickVerdict.TOO_FAST);
        // A program that clicks at once does not use up the click of the person who comes after it.
        assertThat(judge.judgeClick(ticket, budget, NOW + 1_000)).isEqualTo(ClickVerdict.CHARGED);
    }

    @Test
    void doesNotCountWhatComesTooLate() {
        AdTicket ticket = ticket(ids, NOW, UNIT);
        long limit = NOW + 30 * MINUTE;
        assertThat(judge.judgeClick(ticket, budget, limit + 1)).isEqualTo(ClickVerdict.EXPIRED);
        assertThat(judge.countsAsView(ticket, limit + 1)).isFalse();
        assertThat(judge.judgeClick(ticket, budget, limit)).isEqualTo(ClickVerdict.CHARGED);
        assertThat(judge.countsAsView(ticket, limit)).isTrue();
    }

    @Test
    void leavesToOtherServersWhatTheyHaveServed() {
        AdTicket ticket = ticket(new ImpressionIds(SERVER + 1, 0), NOW, UNIT);
        assertThat(judge.judgeClick(ticket, budget, NOW + 2_000)).isEqualTo(ClickVerdict.OTHER_SERVER);
        assertThat(judge.countsAsView(ticket, NOW + 2_000)).isFalse();
        assertThat(budget.left(TODAY)).isEqualTo(10 * UNIT);
    }

    /** The click may have been charged before the restart, and nobody remembers. */
    @Test
    void doesNotCountWhatWasServedBeforeARestart() {
        AdTicket ticket = ticket(ids, NOW, UNIT);
        assertThat(judge.judgeClick(ticket, budget, NOW + 2_000)).isEqualTo(ClickVerdict.CHARGED);

        Judge restarted = new Judge(SERVER, NOW + 3_000, 10_000);
        assertThat(restarted.judgeClick(ticket, budget, NOW + 4_000)).isEqualTo(ClickVerdict.NOT_REMEMBERED);
        assertThat(restarted.countsAsView(ticket, NOW + 4_000)).isFalse();
    }

    @Test
    void doesNotChargeWithoutMoney() {
        AdTicket ticket = ticket(ids, NOW, 11 * UNIT);
        assertThat(judge.judgeClick(ticket, budget, NOW + 2_000)).isEqualTo(ClickVerdict.NO_BUDGET);
        assertThat(budget.left(TODAY)).isEqualTo(10 * UNIT);
    }

    @Test
    void doesNotChargeWhatItCannotRemember() {
        Judge forgetful = new Judge(SERVER, NOW - MINUTE, 1); // one bucket: room for eight
        for (int i = 0; i < 8; i++) {
            assertThat(forgetful.judgeClick(ticket(ids, NOW, 1), budget, NOW + 2_000))
                    .isEqualTo(ClickVerdict.CHARGED);
        }
        assertThat(forgetful.judgeClick(ticket(ids, NOW, 1), budget, NOW + 2_000))
                .isEqualTo(ClickVerdict.NOT_REMEMBERED);
    }

    @Test
    void countsAViewOnce() {
        AdTicket ticket = ticket(ids, NOW, UNIT);
        assertThat(judge.countsAsView(ticket, NOW)).isTrue();
        assertThat(judge.countsAsView(ticket, NOW + 1)).isFalse();
        assertThat(judge.countsAsView(ticket(ids, NOW, UNIT), NOW)).isTrue();
        // A view is not a click.
        assertThat(judge.judgeClick(ticket, budget, NOW + 2_000)).isEqualTo(ClickVerdict.CHARGED);
    }

    /**
     * The table counts in periods. Wherever in a period an ad was served, and however many clicks on later ads want its
     * place, a click is remembered until it is too old to count.
     */
    @Test
    void remembersAClickUntilItIsTooOld() {
        Judge small = new Judge(SERVER, NOW - MINUTE, 1); // one bucket, so all clicks fight for the same eight places
        for (int served = 0; served < 80; served++) {
            long servedMillis = NOW + (1_000 + served * 101L) * MINUTE;
            budget.lend(AdRequest.dayOf(servedMillis), UNIT);
            AdTicket ticket = ticket(ids, servedMillis, 1);
            ClickVerdict first = small.judgeClick(ticket, budget, servedMillis + 2_000);
            assertThat(first).isIn(ClickVerdict.CHARGED, ClickVerdict.NO_BUDGET);
            for (int later = 1; later <= 30; later++) {
                long now = servedMillis + later * MINUTE;
                small.judgeClick(ticket(ids, now - 2_000, 1), budget, now);
                assertThat(small.judgeClick(ticket, budget, now))
                        .as("served in minute %d, %d minutes ago", served, later)
                        .isEqualTo(ClickVerdict.REPEATED);
            }
        }
    }

    @Test
    void chargesOnlyOneOfManyClicksAtTheSameMoment() throws Exception {
        int threads = 4;
        int ads = 20_000;
        List<AdTicket> tickets = new ArrayList<>();
        for (int i = 0; i < ads; i++) {
            tickets.add(ticket(ids, NOW, 1));
        }
        Judge large = new Judge(SERVER, NOW - MINUTE, 1_000_000);
        CyclicBarrier start = new CyclicBarrier(threads);
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<Integer>> charged = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                charged.add(pool.submit(() -> {
                    start.await();
                    int mine = 0;
                    for (AdTicket ticket : tickets) {
                        mine += large.judgeClick(ticket, budget, NOW + 2_000) == ClickVerdict.CHARGED ? 1 : 0;
                    }
                    return mine;
                }));
            }
            int total = 0;
            for (Future<Integer> mine : charged) {
                total += mine.get();
            }
            assertThat(total).isEqualTo(ads);
        }
        assertThat(budget.left(TODAY)).isEqualTo(10 * UNIT - ads);
    }
}
