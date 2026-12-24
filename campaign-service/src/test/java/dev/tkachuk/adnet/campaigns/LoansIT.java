package dev.tkachuk.adnet.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tkachuk.adnet.contracts.Loans;
import dev.tkachuk.adnet.contracts.Loans.Loan;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The money: never more than the budget, whatever comes twice, at the same time or not at all. */
class LoansIT extends FullService {

    private static final long UNIT = Terms.UNIT;
    private static final int DAY = Math.toIntExact(TestClock.LATE.getEpochSecond() / 86_400);

    @Autowired
    JdbcClient jdbc;

    @Autowired
    Lender lender;

    private String advertiser;

    @BeforeEach
    void anAdvertiser() throws Exception {
        advertiser = newAdvertiser();
    }

    private int campaign(long bid, long budget) throws Exception {
        return create(advertiser, Terms.of(bid, budget)).id();
    }

    private List<Loan> borrow(int server, Integer... campaigns) throws Exception {
        return borrow(new Loans.Request(UUID.randomUUID(), server, List.of(campaigns)));
    }

    private List<Loan> borrow(Loans.Request request) throws Exception {
        Answer answer = call("POST", Loans.REQUEST_PATH, AD_SERVER, request);
        assertThat(answer.status()).as(answer.body()).isEqualTo(200);
        return answer.as(Loans.Reply.class).loans();
    }

    private Answer giveBack(int server, Loan... loans) throws Exception {
        return call("POST", Loans.RETURN_PATH, AD_SERVER, new Loans.Return(UUID.randomUUID(), server, List.of(loans)));
    }

    /** What the row of the day says, which must be what the ledger adds up to. */
    private long lent(int campaign) {
        long lent = jdbc.sql("SELECT coalesce(sum(lent_micros), 0) FROM budget_days WHERE campaign_id = ?")
                .param(campaign)
                .query(Long.class)
                .single();
        assertThat(jdbc.sql("SELECT coalesce(sum(micros), 0) FROM loans WHERE campaign_id = ?")
                        .param(campaign)
                        .query(Long.class)
                        .single())
                .isEqualTo(lent);
        return lent;
    }

    @Test
    void lendsAHundredthOfTheBudgetAtATime() throws Exception {
        int first = campaign(UNIT, 1_000 * UNIT);
        int second = campaign(2 * UNIT, 100 * UNIT);
        assertThat(borrow(1, second, first, second, 999_999_999))
                .containsExactlyInAnyOrder(new Loan(first, DAY, 10 * UNIT), new Loan(second, DAY, 2 * UNIT));
        assertThat(lent(first)).isEqualTo(10 * UNIT);
    }

    @Test
    void lendsOnlyWhatTheTimeOfDayHasMadeFree() throws Exception {
        int campaign = campaign(UNIT, 240 * UNIT);
        clock.set(Instant.parse("2026-12-14T00:00:00Z"));
        long lent = 0;
        List<Loan> loans;
        do {
            loans = borrow(1, campaign);
            lent += loans.stream().mapToLong(Loan::micros).sum();
        } while (!loans.isEmpty());
        assertThat(lent).as("an hour of 24, at midnight").isBetween(9 * UNIT, 10 * UNIT);
        clock.set(Instant.parse("2026-12-14T01:00:00Z"));
        assertThat(borrow(1, campaign)).hasSize(1);
    }

    @Test
    void everyDayHasItsOwnMoney() throws Exception {
        int campaign = campaign(UNIT, UNIT);
        assertThat(borrow(1, campaign)).containsExactly(new Loan(campaign, DAY, UNIT));
        assertThat(borrow(1, campaign)).isEmpty();
        clock.set(TestClock.LATE.plusSeconds(3_600));
        assertThat(borrow(1, campaign)).containsExactly(new Loan(campaign, DAY + 1, UNIT));
    }

    @Test
    void aPausedCampaignGetsNothing() throws Exception {
        CampaignTerms terms = Terms.of(UNIT, 10 * UNIT);
        int campaign = create(advertiser, terms).id();
        call("PUT", "/v1/campaigns/" + campaign + "?version=1", advertiser, Terms.with(terms, false, UNIT, 10 * UNIT));
        assertThat(borrow(1, campaign)).isEmpty();
    }

    /** The answer was lost, so the server asks again with the same id. */
    @Test
    void theSameRequestGetsTheSameLoans() throws Exception {
        int campaign = campaign(UNIT, 100 * UNIT);
        Loans.Request request = new Loans.Request(UUID.randomUUID(), 1, List.of(campaign));
        List<Loan> first = borrow(request);
        clock.set(TestClock.LATE.plusSeconds(3_600));
        assertThat(borrow(request)).isEqualTo(first).hasSize(1);
        assertThat(lent(campaign)).isEqualTo(UNIT);
    }

    @Test
    void theSameRequestAtTheSameTimeIsOneRequest() throws Exception {
        for (int round = 0; round < 20; round++) {
            int campaign = campaign(UNIT, 100 * UNIT);
            Loans.Request request = new Loans.Request(UUID.randomUUID(), 1, List.of(campaign));
            for (List<Loan> loans : atOnce(8, () -> borrow(request))) {
                assertThat(loans).containsExactly(new Loan(campaign, DAY, UNIT));
            }
            assertThat(lent(campaign)).isEqualTo(UNIT);
        }
    }

    /** Eight servers ask for three campaigns four times as often as there is money. */
    @Test
    void manyServersTogetherGetTheWholeBudgetAndNotMore() throws Exception {
        Integer[] campaigns = {campaign(UNIT, 100 * UNIT), campaign(UNIT, 100 * UNIT), campaign(UNIT, 100 * UNIT)};
        List<List<Loan>> perServer = atOnce(8, () -> {
            List<Loan> loans = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                loans.addAll(borrow(1, campaigns[i % 3], campaigns[(i + 1) % 3], campaigns[(i + 2) % 3]));
            }
            return loans;
        });
        for (int campaign : campaigns) {
            assertThat(perServer.stream()
                            .flatMap(List::stream)
                            .filter(loan -> loan.campaignId() == campaign)
                            .mapToLong(Loan::micros)
                            .sum())
                    .isEqualTo(100 * UNIT);
            assertThat(lent(campaign)).isEqualTo(100 * UNIT);
        }
    }

    @Test
    void whatIsGivenBackCanBeLentAgain() throws Exception {
        int campaign = campaign(UNIT, UNIT);
        assertThat(borrow(1, campaign)).hasSize(1);
        assertThat(borrow(2, campaign)).isEmpty();
        assertThat(giveBack(1, new Loan(campaign, DAY, UNIT)).status()).isEqualTo(204);
        assertThat(lent(campaign)).isZero();
        assertThat(borrow(2, campaign)).hasSize(1);
    }

    @Test
    void aReturnThatComesTwiceCountsOnce() throws Exception {
        int campaign = campaign(UNIT, 10 * UNIT);
        borrow(1, campaign);
        borrow(1, campaign);
        Loans.Return unspent = new Loans.Return(UUID.randomUUID(), 1, List.of(new Loan(campaign, DAY, UNIT)));
        for (int i = 0; i < 3; i++) {
            assertThat(call("POST", Loans.RETURN_PATH, AD_SERVER, unspent).status())
                    .isEqualTo(204);
        }
        assertThat(lent(campaign)).isEqualTo(UNIT);
    }

    @Test
    void nobodyGivesBackMoreThanTheyHave() throws Exception {
        int campaign = campaign(UNIT, 10 * UNIT);
        borrow(1, campaign);
        borrow(2, campaign);
        Answer answer = giveBack(1, new Loan(campaign, DAY, UNIT + 1));
        assertThat(answer.status()).isEqualTo(409);
        assertThat(answer.detail()).isEqualTo("server 1 gives back more for campaign " + campaign + " than it has");
        assertThat(giveBack(3, new Loan(campaign, DAY, 1)).status()).isEqualTo(409);
        assertThat(giveBack(1, new Loan(campaign, DAY - 1, 1)).status()).isEqualTo(409);
        assertThat(giveBack(1, new Loan(campaign, DAY, 1), new Loan(campaign, DAY, 1))
                        .status())
                .as("the same campaign twice")
                .isEqualTo(400);
        assertThat(lent(campaign)).isEqualTo(2 * UNIT);
    }

    @Test
    void aBudgetCanBeChangedDuringTheDay() throws Exception {
        CampaignTerms terms = Terms.of(UNIT, 10 * UNIT);
        int campaign = create(advertiser, terms).id();
        String path = "/v1/campaigns/" + campaign + "?version=";
        for (int i = 0; i < 5; i++) {
            borrow(1, campaign);
        }
        call("PUT", path + 1, advertiser, Terms.with(terms, true, UNIT, 3 * UNIT));
        assertThat(borrow(1, campaign))
                .as("more is lent than the new budget has")
                .isEmpty();
        call("PUT", path + 2, advertiser, Terms.with(terms, true, UNIT, 6 * UNIT));
        assertThat(borrow(1, campaign)).hasSize(1);
        assertThat(borrow(1, campaign)).isEmpty();
        assertThat(lent(campaign)).isEqualTo(6 * UNIT);
    }

    /** Servers ask several times a second for campaigns that have nothing left. */
    @Test
    void aRequestThatGetsNothingLeavesNothingBehind() throws Exception {
        int campaign = campaign(UNIT, UNIT);
        borrow(1, campaign);
        long before = countRequests();
        for (int i = 0; i < 10; i++) {
            assertThat(borrow(1, campaign)).isEmpty();
        }
        assertThat(countRequests()).isEqualTo(before);
    }

    @Test
    void refusesARequestThatIsTooLong() throws Exception {
        List<Integer> campaigns =
                IntStream.rangeClosed(1, Loans.MAX_CAMPAIGNS + 1).boxed().toList();
        assertThat(call("POST", Loans.REQUEST_PATH, AD_SERVER, new Loans.Request(UUID.randomUUID(), 1, campaigns))
                        .status())
                .isEqualTo(400);
        assertThat(call("POST", Loans.REQUEST_PATH, AD_SERVER, "{\"server\": 1, \"campaigns\": []}")
                        .status())
                .as("without an id")
                .isEqualTo(400);
    }

    @Test
    void oldRequestsAreForgottenAndTheMoneyIsNot() throws Exception {
        int campaign = campaign(UNIT, 10 * UNIT);
        borrow(1, campaign);
        borrow(1, campaign);
        try (var owner = connect(true);
                var statement = owner.createStatement()) {
            statement.execute("UPDATE loan_requests SET created_at = now() - interval '8 days' WHERE id ="
                    + " (SELECT min(request_id::text)::uuid FROM loans WHERE campaign_id = " + campaign + ')');
        }
        lender.forgetOldRequests();
        assertThat(jdbc.sql("SELECT count(*) FROM loans WHERE campaign_id = ?")
                        .param(campaign)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT lent_micros FROM budget_days WHERE campaign_id = ?")
                        .param(campaign)
                        .query(Long.class)
                        .single())
                .isEqualTo(2 * UNIT);
    }

    private long countRequests() {
        return jdbc.sql("SELECT count(*) FROM loan_requests").query(Long.class).single();
    }

    private static <T> List<T> atOnce(int threads, Callable<T> work) throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            List<T> results = new ArrayList<>();
            for (Future<T> result : executor.invokeAll(
                    IntStream.range(0, threads).mapToObj(i -> work).toList())) {
                results.add(result.get());
            }
            return results;
        }
    }
}
