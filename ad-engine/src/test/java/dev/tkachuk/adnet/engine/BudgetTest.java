package dev.tkachuk.adnet.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BudgetTest {

    private static final int DAY = 20_801;

    private final Budget budget = new Budget();

    @Test
    void paysFromTheLoanUntilItIsUsedUp() {
        budget.lend(DAY, 100);

        assertThat(budget.charge(DAY, 60)).isTrue();
        assertThat(budget.charge(DAY, 60)).isFalse();
        assertThat(budget.charge(DAY, 40)).isTrue();
        assertThat(budget.left(DAY)).isZero();
        assertThat(budget.charge(DAY, 1)).isFalse();
    }

    @Test
    void addsLoansOfOneDay() {
        budget.lend(DAY, 100);
        budget.lend(DAY, 50);

        assertThat(budget.left(DAY)).isEqualTo(150);
    }

    @Test
    void doesNotCarryMoneyIntoTheNextDay() {
        budget.lend(DAY, 100);

        assertThat(budget.charge(DAY + 1, 1)).isFalse();
        assertThat(budget.left(DAY + 1)).isZero();
        budget.lend(DAY + 1, 30);
        assertThat(budget.left(DAY + 1)).isEqualTo(30);
        assertThat(budget.left(DAY)).isZero();
    }

    @Test
    void dropsALoanForADayThatIsOver() {
        budget.lend(DAY, 100);
        budget.lend(DAY - 1, 70);

        assertThat(budget.left(DAY)).isEqualTo(100);
        assertThat(budget.left(DAY - 1)).isZero();
    }

    @Test
    void givesBackWhatIsLeftOnce() {
        budget.lend(DAY, 100);
        budget.charge(DAY, 30);

        assertThat(budget.takeBack(DAY - 1)).isZero();
        assertThat(budget.takeBack(DAY)).isEqualTo(70);
        assertThat(budget.takeBack(DAY)).isZero();
    }

    /** Or a server would borrow twice at every start: the loan takes a while, and requests do not wait for it. */
    @Test
    void wantsNothingMoreWhenTheLoanHasArrived() {
        budget.covers(DAY, 1);
        budget.takeWanted();
        budget.covers(DAY, 1);
        budget.lend(DAY, 100);
        assertThat(budget.takeWanted()).isFalse();
        budget.covers(DAY, 101);
        assertThat(budget.takeWanted()).isTrue();
    }

    @Test
    void saysOnceThatMoneyWasWanted() {
        budget.lend(DAY, 100);

        assertThat(budget.covers(DAY, 100)).isTrue();
        assertThat(budget.takeWanted()).isFalse();
        assertThat(budget.covers(DAY, 101)).isFalse();
        assertThat(budget.takeWanted()).isTrue();
        assertThat(budget.takeWanted()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1, Long.MIN_VALUE, Budget.MAX_MICROS + 1})
    void refusesAmountsThatAreNone(long micros) {
        assertThatIllegalArgumentException().isThrownBy(() -> budget.lend(DAY, micros));
        assertThatIllegalArgumentException().isThrownBy(() -> budget.charge(DAY, micros));
    }

    @Test
    void refusesANegativeLoanAlsoWhenThereIsMoneyToTakeItFrom() {
        budget.lend(DAY, 100);

        assertThatIllegalArgumentException().isThrownBy(() -> budget.lend(DAY, -10));
        assertThat(budget.left(DAY)).isEqualTo(100);
    }

    @Test
    void refusesALoanThatWouldRunOver() {
        budget.lend(DAY, Budget.MAX_MICROS);

        assertThatIllegalArgumentException().isThrownBy(() -> budget.lend(DAY, 1));
        assertThat(budget.left(DAY)).isEqualTo(Budget.MAX_MICROS);
    }

    @Test
    void neverPaysMoreThanWasLentHoweverManyThreadsAsk() throws InterruptedException {
        int threads = 4;
        int loans = 2_000;
        AtomicLong paid = new AtomicLong();
        CountDownLatch start = new CountDownLatch(1);
        Thread[] buyers = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            buyers[i] = Thread.ofPlatform().start(() -> {
                awaitQuietly(start);
                for (int n = 0; n < 20_000; n++) {
                    if (budget.charge(DAY, 7)) {
                        paid.addAndGet(7);
                    }
                }
            });
        }
        start.countDown();
        for (int i = 0; i < loans; i++) {
            budget.lend(DAY, 100);
        }
        for (Thread buyer : buyers) {
            buyer.join();
        }

        assertThat(paid.get() + budget.left(DAY)).isEqualTo(loans * 100L);
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
