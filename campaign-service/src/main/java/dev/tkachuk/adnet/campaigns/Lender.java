package dev.tkachuk.adnet.campaigns;

import dev.tkachuk.adnet.campaigns.LoanLedger.Budget;
import dev.tkachuk.adnet.campaigns.RefusedException.Reason;
import dev.tkachuk.adnet.contracts.Loans;
import dev.tkachuk.adnet.contracts.Loans.Loan;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Lends the ad servers the budget of the day, a bit at a time. */
@Service
class Lender {

    private static final long SECONDS_PER_DAY = 86_400;

    /** Longer than any server repeats a request. */
    private static final Duration MEMORY = Duration.ofDays(7);

    private static final int FORGET_AT_ONCE = 10_000;

    private final LoanLedger ledger;
    private final Clock clock;

    Lender(LoanLedger ledger, Clock clock) {
        this.ledger = ledger;
        this.clock = clock;
    }

    /** A request that comes a second time gets what it got the first time. */
    @Transactional
    Loans.Reply lend(Loans.Request request) {
        requireSize(request.campaigns().size());
        List<Loan> before = ledger.loansOf(request.requestId());
        if (!before.isEmpty()) {
            return new Loans.Reply(before);
        }
        long now = clock.instant().getEpochSecond();
        int day = Math.toIntExact(now / SECONDS_PER_DAY);
        long second = now % SECONDS_PER_DAY;
        int[] campaigns = request.campaigns().stream()
                .mapToInt(Integer::intValue)
                .distinct()
                .toArray();
        // A server asks again and again for campaigns that have spent all that is free. That must cost next to nothing.
        // So it ends here, without a lock and without a write.
        List<Loan> possible = loans(ledger.read(campaigns, day), day, second);
        if (possible.isEmpty()) {
            return new Loans.Reply(List.of());
        }
        if (!ledger.begin(request.requestId(), request.server())) {
            return new Loans.Reply(ledger.loansOf(request.requestId()));
        }
        int[] promising = possible.stream().mapToInt(Loan::campaignId).toArray();
        List<Loan> loans = loans(ledger.lock(promising, day), day, second);
        ledger.lend(request.requestId(), request.server(), loans);
        return new Loans.Reply(loans);
    }

    private static List<Loan> loans(List<Budget> budgets, int day, long second) {
        List<Loan> loans = new ArrayList<>();
        for (Budget budget : budgets) {
            long micros = Pacing.nextLoan(budget.bidMicros(), budget.budgetMicros(), budget.lentMicros(), second);
            if (micros > 0) {
                loans.add(new Loan(budget.campaignId(), day, micros));
            }
        }
        return loans;
    }

    /** Takes back what a server has not spent. A request that comes a second time changes nothing. */
    @Transactional
    void takeBack(Loans.Return unspent) {
        List<Loan> givenBack = unspent.unspent();
        requireSize(givenBack.size());
        if (givenBack.stream().map(Loan::campaignId).distinct().count() < givenBack.size()) {
            throw new RefusedException(Reason.INVALID, "a campaign is in the list twice");
        }
        if (givenBack.isEmpty() || !ledger.begin(unspent.requestId(), unspent.server())) {
            return;
        }
        int campaign = ledger.firstWithTooMuch(unspent.server(), givenBack);
        if (campaign != 0) {
            throw new RefusedException(
                    Reason.CONFLICT,
                    "server " + unspent.server() + " gives back more for campaign " + campaign + " than it has");
        }
        ledger.takeBack(unspent.requestId(), unspent.server(), givenBack);
    }

    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
    void forgetOldRequests() {
        int forgotten;
        do {
            forgotten = ledger.forget(MEMORY, FORGET_AT_ONCE);
        } while (forgotten == FORGET_AT_ONCE);
    }

    private static void requireSize(int campaigns) {
        if (campaigns > Loans.MAX_CAMPAIGNS) {
            throw new RefusedException(
                    Reason.INVALID,
                    "a request is about at most " + Loans.MAX_CAMPAIGNS + " campaigns, not " + campaigns);
        }
    }
}
