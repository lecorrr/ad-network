package dev.tkachuk.adnet.server;

import static dev.tkachuk.adnet.server.Samples.TODAY;
import static dev.tkachuk.adnet.server.Samples.UNIT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Loans;
import dev.tkachuk.adnet.contracts.Loans.Loan;
import dev.tkachuk.adnet.engine.AdRequest;
import dev.tkachuk.adnet.engine.Auction;
import dev.tkachuk.adnet.engine.CountTable;
import dev.tkachuk.adnet.engine.CountTable.WhenFull;
import dev.tkachuk.adnet.service.Worker;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class BorrowerTest {

    private final Metrics metrics = new Metrics();
    private final FakeBank bank = new FakeBank();

    /** Lends one unit for every campaign, and can lose its answers. */
    private static final class FakeBank implements Bank {
        final List<Loans.Request> requests = new CopyOnWriteArrayList<>();
        final List<Loans.Return> returns = new CopyOnWriteArrayList<>();
        final AtomicInteger answersToLose = new AtomicInteger();
        final List<Loan> notAskedFor = new ArrayList<>();

        @Override
        public Loans.Reply borrow(Loans.Request request) throws IOException {
            requests.add(request);
            loseAnswer();
            return new Loans.Reply(Stream.concat(
                            notAskedFor.stream(), request.campaigns().stream().map(id -> new Loan(id, TODAY, UNIT)))
                    .toList());
        }

        @Override
        public void giveBack(Loans.Return unspent) throws IOException {
            returns.add(unspent);
            loseAnswer();
        }

        private void loseAnswer() throws IOException {
            if (answersToLose.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                throw new IOException("the answer got lost");
            }
        }
    }

    @Test
    void borrowsOnlyForCampaignsThatCouldHaveBeenShown() {
        Catalog catalog = Samples.catalog(
                Samples.ad(Samples.message(1, UNIT / 2), 0),
                Samples.ad(Samples.message(2, 1, UNIT, Set.of("shoes")), 0));
        Worker worker = Worker.start("loans", new Borrower(bank, () -> catalog, 7, metrics));
        assertThat(winnerOf(catalog)).isNull();
        await().until(() -> winnerOf(catalog) != null);
        worker.stop(Duration.ofSeconds(5));
        assertThat(bank.requests).hasSize(1);
        assertThat(bank.requests.getFirst().campaigns()).containsExactly(1);
        assertThat(bank.requests.getFirst().server()).isEqualTo(7);
        assertThat(catalog.ad(1).campaign().budget().left(TODAY)).isEqualTo(UNIT);
        assertThat(metrics.loans.sum()).isEqualTo(1);
    }

    /** The bank may have lent the money before its answer got lost. The same number lets it tell. */
    @Test
    void asksWithTheSameNumberUntilThereIsAnAnswer() {
        Catalog catalog = Samples.catalog(Samples.ad(Samples.message(1, UNIT / 2), 0));
        bank.answersToLose.set(2);
        assertThat(winnerOf(catalog)).isNull();
        Worker worker = Worker.start("loans", new Borrower(bank, () -> catalog, 7, metrics));
        await().until(() -> metrics.loans.sum() == 1);
        worker.stop(Duration.ofSeconds(5));
        assertThat(bank.requests).hasSize(3);
        assertThat(bank.requests.stream().distinct()).hasSize(1);
        assertThat(metrics.failedLoanRequests.sum()).isEqualTo(2);
        assertThat(catalog.ad(1).campaign().budget().left(TODAY)).isEqualTo(UNIT);
    }

    @Test
    void asksForManyCampaignsInParts() {
        Catalog catalog = Samples.catalog(IntStream.rangeClosed(1, 2_500)
                .mapToObj(id -> Samples.ad(Samples.message(id, UNIT / 2), 0))
                .toArray(Ad[]::new));
        assertThat(winnerOf(catalog)).isNull();
        Worker worker = Worker.start("loans", new Borrower(bank, () -> catalog, 7, metrics));
        await().until(() -> metrics.loans.sum() == 2_500);
        worker.stop(Duration.ofSeconds(5));
        assertThat(bank.requests)
                .hasSize(3)
                .allMatch(request -> request.campaigns().size() <= Loans.MAX_CAMPAIGNS);
    }

    @Test
    void asksLessOftenWhileThereIsNoAnswer() throws InterruptedException {
        Catalog catalog = Samples.catalog(Samples.ad(Samples.message(1, UNIT / 2), 0));
        bank.answersToLose.set(Integer.MAX_VALUE);
        assertThat(winnerOf(catalog)).isNull();
        Borrower borrower = new Borrower(bank, () -> catalog, 7, metrics);
        long start = System.nanoTime();
        borrower.round();
        borrower.round();
        assertThat(Duration.ofNanos(System.nanoTime() - start))
                .as("200 ms before the first question, 400 before the second")
                .isGreaterThanOrEqualTo(Duration.ofMillis(600));
    }

    @Test
    void doesNotStumbleOverALoanThatNobodyAskedFor() throws InterruptedException {
        Catalog catalog = Samples.catalog(Samples.ad(Samples.message(1, UNIT / 2), 0));
        bank.notAskedFor.add(new Loan(99, TODAY, UNIT));
        assertThat(winnerOf(catalog)).isNull();
        new Borrower(bank, () -> catalog, 7, metrics).round();
        assertThat(catalog.ad(1).campaign().budget().left(TODAY)).isEqualTo(UNIT);
        assertThat(metrics.loans.sum()).isEqualTo(1);
    }

    @Test
    void triesThreeTimesToGiveBack() {
        Catalog catalog = Samples.catalog(Samples.ad(Samples.message(1, UNIT), 3 * UNIT));
        bank.answersToLose.set(Integer.MAX_VALUE);
        new Borrower(bank, () -> catalog, 7, metrics).giveBack(TODAY);
        assertThat(bank.returns).hasSize(3);
    }

    @Test
    void sendsNothingWhenNothingIsLeft() {
        Catalog catalog = Samples.catalog(Samples.ad(Samples.message(1, UNIT), 0));
        new Borrower(bank, () -> catalog, 7, metrics).giveBack(TODAY);
        assertThat(bank.returns).isEmpty();
    }

    @Test
    void givesBackWhatIsLeft() {
        Catalog catalog = Samples.catalog(
                Samples.ad(Samples.message(1, UNIT), 3 * UNIT),
                Samples.ad(Samples.message(2, UNIT), 0),
                Samples.ad(Samples.paused(Samples.message(3, UNIT)), 5 * UNIT));
        bank.answersToLose.set(1);
        new Borrower(bank, () -> catalog, 7, metrics).giveBack(TODAY);
        assertThat(bank.returns).hasSize(2);
        assertThat(bank.returns.get(0)).isEqualTo(bank.returns.get(1));
        assertThat(bank.returns.get(0).unspent())
                .containsExactlyInAnyOrder(new Loan(1, TODAY, 3 * UNIT), new Loan(3, TODAY, 5 * UNIT));
        assertThat(catalog.ad(1).campaign().budget().left(TODAY)).isZero();
    }

    private static Auction.Outcome winnerOf(Catalog catalog) {
        AdRequest request = new AdRequest().reset(1, Device.DESKTOP, 1, Samples.NOW);
        return new Auction(new CountTable(8, 1, WhenFull.FORGET_ANOTHER), 1).run(catalog.index(), request);
    }
}
