package dev.tkachuk.adnet.engine;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Keywords;
import java.util.List;
import java.util.Set;

/** The auction written down as simply as it can be: look at every campaign, take the best two. Slow, and easy to check. */
final class Reference {

    record Answer(int campaignId, long priceMicros) {}

    private Reference() {}

    static Answer run(
            List<Campaign> campaigns, ClickModel model, CountTable views, long lowestPrice, AdRequest request) {
        Campaign best = null;
        double bestValue = 0;
        double secondValue = 0;
        float bestChance = 0;
        ClickModel.Scorer scorer = model.newScorer();
        scorer.begin(request);
        // The order decides between equal values, as it does in the index: by strength, then by id.
        List<Campaign> ordered = campaigns.stream()
                .sorted((a, b) -> {
                    int byStrength = Double.compare(strength(b, model), strength(a, model));
                    return byStrength != 0 ? byStrength : Integer.compare(a.id(), b.id());
                })
                .toList();
        for (Campaign campaign : ordered) {
            Long keyword = campaign.message().active() ? keywordFor(campaign.message(), request) : null;
            if (keyword == null || campaign.bidMicros() < lowestPrice || !hasMoney(campaign, request)) {
                continue;
            }
            int limit = campaign.viewsPerUserAndDay();
            if (limit > 0 && views.count(Auction.viewKey(request.userHash(), campaign.id()), request.day()) >= limit) {
                continue;
            }
            float[] chance = new float[1];
            scorer.score(new int[] {campaign.id()}, new int[] {Features.keywordKey(keyword)}, 1, chance);
            double value = campaign.bidMicros() * (double) chance[0];
            if (value > bestValue) {
                secondValue = bestValue;
                bestValue = value;
                bestChance = chance[0];
                best = campaign;
            } else if (value > secondValue) {
                secondValue = value;
            }
        }
        if (best == null) {
            return null;
        }
        long price = Math.max(lowestPrice, (long) Math.ceil(secondValue / bestChance));
        return new Answer(best.id(), Math.min(price, best.bidMicros()));
    }

    private static double strength(Campaign campaign, ClickModel model) {
        return campaign.bidMicros() * Math.exp(model.weights().campaign(campaign.id()));
    }

    private static boolean hasMoney(Campaign campaign, AdRequest request) {
        return campaign.budget().left(request.day()) >= campaign.bidMicros();
    }

    /** The keyword that brings the campaign to this page, {@link Keywords#NONE} if it needs none, null if it does not fit. */
    static Long keywordFor(CampaignMessage campaign, AdRequest request) {
        String country = "" + (char) request.countryFirst() + (char) request.countrySecond();
        if (!accepts(campaign.countries(), country)
                || !accepts(campaign.devices(), request.device())
                || !accepts(campaign.hours(), request.hourOfDay())) {
            return null;
        }
        if (campaign.keywords().isEmpty()) {
            return Keywords.NONE;
        }
        for (int i = 0; i < request.keywordCount(); i++) {
            for (String keyword : campaign.keywords()) {
                if (Keywords.hash(keyword) == request.keyword(i)) {
                    return request.keyword(i);
                }
            }
        }
        return null;
    }

    private static <T> boolean accepts(Set<T> wanted, T value) {
        return wanted.isEmpty() || wanted.contains(value);
    }
}
