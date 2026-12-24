package dev.tkachuk.adnet.engine;

import org.jspecify.annotations.Nullable;

/**
 * Picks the ad that is expected to earn the most: bid times the chance of a click. The winner pays the least that would
 * still have won. One per loop.
 *
 * <p>It gives the same answer as scoring every campaign that fits, but looks at few of them. The model says how much a
 * request can add to a campaign's strength at most, and the campaigns come in the order of their strength. So once the
 * strongest one that is left could not beat the second best even with all of that, none after it can.
 */
public final class Auction {

    /**
     * The ad to show.
     *
     * @param priceMicros what a click will cost
     * @param keywordHash the keyword of the page that brought the ad here
     */
    public record Outcome(Campaign winner, long priceMicros, float clickChance, long keywordHash) {}

    /** How many campaigns are scored at once. */
    static final int BATCH = 64;

    /** The bound is computed another way than the scores, so it gets room for the rounding errors of both. */
    private static final double ROUNDING = 1.0001;

    private final CountTable views;
    private final long lowestPrice;

    private @Nullable TargetingIndex index;
    private ClickModel.@Nullable Scorer scorer;
    private @Nullable Matches matches;

    private final int[] places = new int[BATCH];
    private final int[] campaigns = new int[BATCH];
    private final long[] keywords = new long[BATCH];
    private final int[] keywordKeys = new int[BATCH];
    private final float[] chances = new float[BATCH];

    private @Nullable Campaign best;
    private float bestChance;
    private long bestKeyword;
    private double bestValue;
    private double secondValue;

    private long scored;

    /**
     * An auction for one loop.
     *
     * @param views how often a person has seen a campaign, with days as periods; all loops share it
     * @param lowestPrice what a click costs at least. Who bids less takes no part
     */
    public Auction(CountTable views, long lowestPrice) {
        if (lowestPrice < 1) {
            throw new IllegalArgumentException("a click costs at least 1 micro, not " + lowestPrice);
        }
        this.views = views;
        this.lowestPrice = lowestPrice;
    }

    /** The key under which {@code views} counts how often this person has seen this campaign. */
    public static long viewKey(long userHash, int campaignId) {
        return CountTable.key(userHash, campaignId);
    }

    /** Returns the winner, or null if no campaign fits this request and has money left. */
    public @Nullable Outcome run(TargetingIndex index, AdRequest request) {
        ClickModel.Scorer scorer = this.scorer;
        Matches matches = this.matches;
        if (index != this.index || scorer == null || matches == null) {
            this.index = index;
            this.scorer = scorer = index.model().newScorer();
            this.matches = matches = new Matches(index);
        }
        best = null;
        bestValue = 0;
        secondValue = 0;
        scorer.begin(request);
        matches.begin(request);
        double mostFromRequest =
                Math.exp(scorer.sharedLogit() + index.model().weights().mostFromPairs()) * ROUNDING;

        int count = 0;
        while (matches.next()) {
            // A click chance 1 / (1 + e^-z) is always below e^z, so this is a bound and not an estimate.
            if (index.strength(matches.firstPlace()) * mostFromRequest <= secondValue) {
                break;
            }
            for (long bits = matches.bits(); bits != 0; bits &= bits - 1) {
                int place = matches.firstPlace() + Long.numberOfTrailingZeros(bits);
                places[count] = place;
                campaigns[count] = index.id(place);
                keywords[count] = matches.keyword(place);
                keywordKeys[count] = Features.keywordKey(keywords[count]);
                if (++count == BATCH) {
                    scoreBatch(index, scorer, request, count);
                    count = 0;
                }
            }
        }
        if (count > 0) {
            scoreBatch(index, scorer, request, count);
        }
        return outcome();
    }

    private void scoreBatch(TargetingIndex index, ClickModel.Scorer scorer, AdRequest request, int count) {
        scorer.score(campaigns, keywordKeys, count, chances);
        scored += count;
        for (int i = 0; i < count; i++) {
            Campaign campaign = index.campaign(places[i]);
            double value = campaign.bidMicros() * (double) chances[i];
            // Only who would get among the first two is asked for money and views. Both are a trip to memory.
            if (value > secondValue && mayTakePart(campaign, request)) {
                if (value > bestValue) {
                    secondValue = bestValue;
                    bestValue = value;
                    best = campaign;
                    bestChance = chances[i];
                    bestKeyword = keywords[i];
                } else {
                    secondValue = value;
                }
            }
        }
    }

    private boolean mayTakePart(Campaign campaign, AdRequest request) {
        if (campaign.bidMicros() < lowestPrice) {
            return false;
        }
        int limit = campaign.viewsPerUserAndDay();
        if (limit > 0 && views.count(viewKey(request.userHash(), campaign.id()), request.day()) >= limit) {
            return false;
        }
        return campaign.budget().covers(request.day(), campaign.bidMicros());
    }

    private @Nullable Outcome outcome() {
        Campaign winner = best;
        if (winner == null) {
            return null;
        }
        long price = Math.max(lowestPrice, (long) Math.ceil(secondValue / bestChance));
        return new Outcome(winner, Math.min(price, winner.bidMicros()), bestChance, bestKeyword);
    }

    /** How many campaigns this object has scored in all its auctions. */
    public long scoredCampaigns() {
        return scored;
    }
}
