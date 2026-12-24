package dev.tkachuk.adnet.engine;

import static dev.tkachuk.adnet.engine.Samples.NOW;
import static dev.tkachuk.adnet.engine.Samples.TODAY;
import static dev.tkachuk.adnet.engine.Samples.UNIT;
import static dev.tkachuk.adnet.engine.Samples.funded;
import static dev.tkachuk.adnet.engine.Samples.message;
import static dev.tkachuk.adnet.engine.Samples.request;
import static dev.tkachuk.adnet.engine.Samples.withTargeting;
import static dev.tkachuk.adnet.engine.Samples.withViewLimit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.within;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Keywords;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AuctionTest {

    private static final long LOWEST_PRICE = 1_000;
    private static final ClickModel UNTRAINED = new JavaClickModel(ModelWeights.untrained(0.02));

    private final CountTable views = new CountTable(4096, 1, CountTable.WhenFull.FORGET_ANOTHER);
    private final Auction auction = new Auction(views, LOWEST_PRICE);
    private final AdRequest request = request();

    @Test
    void letsTheHighestBidWinAndPayWhatTheSecondOffered() {
        Auction.Outcome outcome = run(message(1, 3 * UNIT), message(2, 5 * UNIT), message(3, 4 * UNIT));

        assertThat(outcome.winner().id()).isEqualTo(2);
        assertThat(outcome.priceMicros()).isBetween(4 * UNIT, 4 * UNIT + 1);
        assertThat(outcome.clickChance()).isCloseTo(0.02f, within(1e-6f));
    }

    @Test
    void asksTheLowestPriceOfAWinnerWithoutARival() {
        assertThat(run(message(1, 3 * UNIT)).priceMicros()).isEqualTo(LOWEST_PRICE);
    }

    @Test
    void asksAtLeastTheLowestPriceWhenTheRivalOfferedLess() {
        assertThat(run(message(1, 3 * UNIT), message(2, LOWEST_PRICE)).priceMicros())
                .isBetween(LOWEST_PRICE, LOWEST_PRICE + 1);
    }

    @Test
    void neverAsksForMoreThanTheBid() {
        Auction.Outcome outcome = run(message(1, 3 * UNIT + 1), message(2, 3 * UNIT + 1));

        assertThat(outcome.winner().id()).isEqualTo(1);
        assertThat(outcome.priceMicros()).isEqualTo(3 * UNIT + 1);
    }

    @Test
    void hasNoAnswerWhenNothingFits() {
        assertThat(auction.run(new TargetingIndex(List.of(), UNTRAINED), request))
                .isNull();
        assertThat(run(message(1, LOWEST_PRICE - 1)))
                .as("a bid below the lowest price")
                .isNull();
    }

    @Test
    void saysWhichKeywordBroughtTheWinner() {
        request.addKeyword(Keywords.hash("tea"));

        Auction.Outcome outcome = run(withTargeting(message(1, UNIT), Set.of(), Set.of(), Set.of("tea"), Set.of()));

        assertThat(outcome.keywordHash()).isEqualTo(Keywords.hash("tea"));
    }

    @Test
    void passesOverACampaignThatThePersonHasSeenOftenEnough() {
        TargetingIndex index = index(funded(withViewLimit(message(1, 9 * UNIT), 2)), funded(message(2, UNIT)));

        for (int seen = 0; seen < 2; seen++) {
            assertThat(auction.run(index, request).winner().id()).isEqualTo(1);
            views.add(Auction.viewKey(request.userHash(), 1), TODAY);
        }
        assertThat(auction.run(index, request).winner().id()).isEqualTo(2);

        request.reset(1, Device.DESKTOP, 43, NOW);
        assertThat(auction.run(index, request).winner().id())
                .as("another person")
                .isEqualTo(1);
        request.reset(1, Device.DESKTOP, 42, NOW + 24 * 3_600_000);
        index.campaign(0).budget().lend(TODAY + 1, 100 * UNIT);
        assertThat(auction.run(index, request).winner().id()).as("the next day").isEqualTo(1);
    }

    @Test
    void passesOverACampaignWithoutMoneyAndNotesThatItWantsSome() {
        Campaign poor = new Campaign(message(1, 9 * UNIT), new Budget());
        poor.budget().lend(TODAY, 9 * UNIT - 1);
        Campaign rich = funded(message(2, UNIT));

        assertThat(auction.run(index(poor, rich), request).winner()).isEqualTo(rich);

        assertThat(poor.budget().takeWanted()).isTrue();
        assertThat(poor.budget().takeWanted()).as("only once").isFalse();
        assertThat(rich.budget().takeWanted()).isFalse();
    }

    @Test
    void doesNotLetARivalWithoutMoneyRaiseThePrice() {
        Campaign poor = new Campaign(message(1, 2 * UNIT), new Budget());

        assertThat(auction.run(index(funded(message(2, 3 * UNIT)), poor), request)
                        .priceMicros())
                .isEqualTo(LOWEST_PRICE);
    }

    @Test
    void refusesALowestPriceOfNothing() {
        assertThatIllegalArgumentException().isThrownBy(() -> new Auction(views, 0));
    }

    /**
     * The point of the whole index: it looks at a few campaigns and still finds what looking at all of them would find.
     * The limits of the pair weights make the bound tight (0), usual (0.25) and so loose that it hardly helps (2).
     */
    @ParameterizedTest
    @ValueSource(floats = {0, 0.25f, 2})
    void agreesWithTheAuctionThatLooksAtEveryCampaign(float pairLimit) {
        Random random = new Random(11);
        for (int round = 0; round < 12; round++) {
            ClickModel model = new JavaClickModel(ModelWeights.read(Samples.modelFile(12, pairLimit, random)));
            List<Campaign> campaigns = Samples.randomCampaigns(1 + random.nextInt(700), random);
            TargetingIndex index = new TargetingIndex(campaigns, model);

            for (int i = 0; i < 100; i++) {
                Samples.randomize(request, random);
                Reference.Answer expected = Reference.run(campaigns, model, views, LOWEST_PRICE, request);
                Auction.Outcome outcome = auction.run(index, request);

                Reference.Answer actual = outcome == null
                        ? null
                        : new Reference.Answer(outcome.winner().id(), outcome.priceMicros());
                assertThat(actual).isEqualTo(expected);
                if (outcome != null) {
                    views.add(
                            Auction.viewKey(request.userHash(), outcome.winner().id()), request.day());
                }
            }
        }
    }

    /**
     * Thousands of campaigns within a millionth of each other, and clicks so rare that the bound is as good as exact. The
     * rounding of the scores alone could now put a campaign behind a bound that it does not reach.
     */
    @Test
    void agreesAlsoWhereOnlyRoundingDecides() {
        Random random = new Random(21);
        MemorySegment file = Samples.modelFile(12, 0, random);
        file.set(ModelWeights.FLOAT, 20, -17f);
        ClickModel model = new JavaClickModel(ModelWeights.read(Samples.sealed(file)));
        List<Campaign> campaigns = new ArrayList<>();
        for (int id = 1; id <= 3_000; id++) {
            long bid = Math.round(100 * UNIT * Math.exp(-model.weights().campaign(id)));
            campaigns.add(funded(message(id, bid + random.nextInt(20))));
        }
        TargetingIndex index = new TargetingIndex(campaigns, model);

        for (int i = 0; i < 40; i++) {
            request.reset(random.nextInt(200), Device.DESKTOP, 1, NOW);
            Auction.Outcome outcome = auction.run(index, request);

            assertThat(new Reference.Answer(outcome.winner().id(), outcome.priceMicros()))
                    .isEqualTo(Reference.run(campaigns, model, views, LOWEST_PRICE, request));
        }
    }

    @Test
    void looksAtFewCampaignsWhenThereAreMany() {
        Random random = new Random(3);
        ClickModel model = new JavaClickModel(ModelWeights.read(Samples.modelFile(16, 0.25f, random)));
        List<Campaign> campaigns = new ArrayList<>();
        for (int id = 1; id <= 20_000; id++) {
            campaigns.add(funded(message(id, (long) (UNIT * Math.exp(random.nextGaussian() * 0.7)))));
        }
        TargetingIndex index = new TargetingIndex(campaigns, model);

        for (int i = 0; i < 100; i++) {
            Samples.randomize(request, random);
            request.reset(request.slot(), request.device(), request.userHash(), NOW);
            assertThat(auction.run(index, request)).isNotNull();
        }

        assertThat(auction.scoredCampaigns() / 100.0).as("of 20,000 that fit").isBetween(64.0, 500.0);
    }

    /** The winner would still have won with this price as its bid, and not with one micro less. */
    @Test
    void asksForTheLeastThatWouldStillHaveWon() {
        Random random = new Random(8);
        ClickModel model = new JavaClickModel(ModelWeights.read(Samples.modelFile(12, 0.25f, random)));
        int checked = 0;
        for (int i = 0; i < 200; i++) {
            List<CampaignMessage> campaigns = new ArrayList<>();
            for (int id = 1; id <= 5; id++) {
                campaigns.add(message(id, UNIT / 2 + random.nextInt(1_000_000)));
            }
            Auction.Outcome outcome = auction.run(indexOf(campaigns, model), request);
            if (outcome.priceMicros() == outcome.winner().bidMicros()) {
                continue;
            }

            assertThat(winnerWithBid(campaigns, outcome.winner().id(), outcome.priceMicros() + 1, model))
                    .isEqualTo(outcome.winner().id());
            assertThat(winnerWithBid(campaigns, outcome.winner().id(), outcome.priceMicros() - 1, model))
                    .isNotEqualTo(outcome.winner().id());
            checked++;
        }
        assertThat(checked).isGreaterThan(150);
    }

    private int winnerWithBid(List<CampaignMessage> campaigns, int id, long bid, ClickModel model) {
        List<CampaignMessage> changed = campaigns.stream()
                .map(campaign -> campaign.id() == id ? message(id, bid) : campaign)
                .toList();
        return auction.run(indexOf(changed, model), request).winner().id();
    }

    private Auction.Outcome run(CampaignMessage... campaigns) {
        return auction.run(indexOf(List.of(campaigns), UNTRAINED), request);
    }

    private static TargetingIndex indexOf(List<CampaignMessage> campaigns, ClickModel model) {
        return new TargetingIndex(campaigns.stream().map(Samples::funded).toList(), model);
    }

    private static TargetingIndex index(Campaign... campaigns) {
        return new TargetingIndex(List.of(campaigns), UNTRAINED);
    }
}
