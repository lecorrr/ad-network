package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.contracts.Loans;
import dev.tkachuk.adnet.contracts.Loans.Loan;
import dev.tkachuk.adnet.service.Worker;
import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * Asks campaign-service for money for the campaigns that could have been shown but had none, and gives back what is left
 * when the server stops. Runs on one thread of its own.
 */
final class Borrower implements Worker.Job {

    private static final Logger LOG = System.getLogger(Borrower.class.getName());

    private static final Duration PAUSE = Duration.ofMillis(200);
    private static final Duration LONGEST_PAUSE = Duration.ofSeconds(5);
    private static final int RETURN_ATTEMPTS = 3;

    private final Bank bank;
    private final Supplier<Catalog> catalogs;
    private final int server;
    private final Metrics metrics;

    /** A request without an answer. It may have been granted all the same, so it is repeated as it is. */
    private Loans.@Nullable Request unanswered;

    private Duration pause = PAUSE;

    Borrower(Bank bank, Supplier<Catalog> catalogs, int server, Metrics metrics) {
        this.bank = bank;
        this.catalogs = catalogs;
        this.server = server;
        this.metrics = metrics;
    }

    @Override
    public void round() throws InterruptedException {
        Thread.sleep(pause);
        Catalog catalog = catalogs.get();
        Loans.Request request = unanswered;
        if (request == null) {
            List<Integer> wanting = wanting(catalog);
            if (wanting.isEmpty()) {
                return;
            }
            request = new Loans.Request(UUID.randomUUID(), server, wanting);
        }
        unanswered = request;
        try {
            for (Loan loan : bank.borrow(request).loans()) {
                take(loan, catalog);
            }
            unanswered = null;
            pause = PAUSE;
        } catch (IOException e) {
            metrics.failedLoanRequests.increment();
            LOG.log(Level.WARNING, "no answer about loans, asking again: " + e);
            Duration longer = pause.multipliedBy(2);
            pause = longer.compareTo(LONGEST_PAUSE) < 0 ? longer : LONGEST_PAUSE;
        }
    }

    /** Those above the limit of a request keep their wish until the next round. */
    private static List<Integer> wanting(Catalog catalog) {
        List<Integer> wanting = new ArrayList<>();
        for (Ad ad : catalog.all()) {
            if (wanting.size() == Loans.MAX_CAMPAIGNS) {
                break;
            }
            if (ad.campaign().budget().takeWanted()) {
                wanting.add(ad.campaign().id());
            }
        }
        return wanting;
    }

    private void take(Loan loan, Catalog catalog) {
        Ad ad = catalog.ad(loan.campaignId());
        if (ad == null) {
            LOG.log(Level.ERROR, "a loan for campaign " + loan.campaignId() + ", which nobody has asked for");
            return;
        }
        ad.campaign().budget().lend(loan.day(), loan.micros());
        metrics.loans.increment();
    }

    /** Gives back all money of this day. Called when no loop can spend it any more. */
    void giveBack(int day) {
        List<Loan> unspent = new ArrayList<>();
        for (Ad ad : catalogs.get().all()) {
            long left = ad.campaign().budget().takeBack(day);
            if (left > 0) {
                unspent.add(new Loan(ad.campaign().id(), day, left));
            }
        }
        for (int from = 0; from < unspent.size(); from += Loans.MAX_CAMPAIGNS) {
            List<Loan> part = unspent.subList(from, Math.min(unspent.size(), from + Loans.MAX_CAMPAIGNS));
            giveBack(new Loans.Return(UUID.randomUUID(), server, part));
        }
    }

    private void giveBack(Loans.Return unspent) {
        for (int attempt = 1; attempt <= RETURN_ATTEMPTS; attempt++) {
            try {
                bank.giveBack(unspent);
                return;
            } catch (IOException e) {
                LOG.log(Level.WARNING, "attempt " + attempt + " to give loans back failed: " + e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        LOG.log(
                Level.ERROR,
                "the loans of " + unspent.unspent().size() + " campaigns were not given back and stay unspent today");
    }
}
