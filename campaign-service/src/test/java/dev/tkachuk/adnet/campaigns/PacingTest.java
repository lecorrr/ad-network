package dev.tkachuk.adnet.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PacingTest {

    private static final long UNIT = 1_000_000;
    private static final long LAST_SECOND = 86_399;

    @ParameterizedTest
    @CsvSource({
        "0,     1000", // an hour's worth at midnight
        "3600,  2000",
        "43200, 13000",
        "82799, 23999",
        "82800, 24000",
        "86399, 24000",
    })
    void freesTheBudgetEvenlyAndAnHourAhead(long second, long units) {
        assertThat(Pacing.free(UNIT, 24_000 * UNIT, second) / UNIT).isEqualTo(units);
    }

    @Test
    void oneClickCanBePaidAtAnyTime() {
        assertThat(Pacing.free(5 * UNIT, 10 * UNIT, 0)).isEqualTo(5 * UNIT);
        assertThat(Pacing.nextLoan(5 * UNIT, 10 * UNIT, 0, 0)).isEqualTo(5 * UNIT);
        assertThat(Pacing.nextLoan(5 * UNIT, 10 * UNIT, 5 * UNIT, 0)).isZero();
    }

    @Test
    void theLargestBudgetDoesNotOverflow() {
        long most = CampaignTerms.MAX_DAILY_BUDGET_MICROS;
        assertThat(Pacing.free(1, most, LAST_SECOND)).isEqualTo(most);
        assertThat(Pacing.free(1, most, 39_600)).isEqualTo(most / 2);
    }

    @Test
    void aLoanIsAHundredthOfTheBudgetAndPaysAClick() {
        assertThat(Pacing.nextLoan(UNIT, 1_000 * UNIT, 0, LAST_SECOND)).isEqualTo(10 * UNIT);
        assertThat(Pacing.nextLoan(UNIT, 50 * UNIT, 0, LAST_SECOND)).isEqualTo(UNIT);
        assertThat(Pacing.nextLoan(UNIT, 1_000 * UNIT, 995 * UNIT, LAST_SECOND)).isEqualTo(5 * UNIT);
        assertThat(Pacing.nextLoan(UNIT, 1_000 * UNIT, 999 * UNIT, LAST_SECOND)).isEqualTo(UNIT);
        assertThat(Pacing.nextLoan(UNIT, 1_000 * UNIT, 999 * UNIT + 1, LAST_SECOND))
                .isZero();
    }

    /** A server that asks all the time gets no crumbs, or the ledger would have a row for every click. */
    @Test
    void aCampaignHasAtMostAThousandLoansADay() {
        long bid = 1;
        long budget = 100_000 * UNIT;
        long lent = 0;
        int loans = 0;
        for (long second = 0; second <= LAST_SECOND; second++) {
            long loan = Pacing.nextLoan(bid, budget, lent, second);
            lent += loan;
            loans += loan > 0 ? 1 : 0;
        }
        assertThat(loans).isBetween(900, 1_000);
        assertThat(lent).isBetween(budget - budget / 1_000, budget);
    }

    /** The budget of a day that was lowered below what is lent already. */
    @Test
    void nothingIsLeftOfABudgetThatIsOver() {
        assertThat(LongStream.of(0, 40_000, LAST_SECOND)
                        .map(second -> Pacing.nextLoan(UNIT, 10 * UNIT, 10 * UNIT, second)))
                .containsOnly(0L);
    }
}
