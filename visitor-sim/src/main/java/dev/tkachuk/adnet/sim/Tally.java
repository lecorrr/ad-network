package dev.tkachuk.adnet.sim;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** What the visitors know. The network does not see it before the end. */
final class Tally {

    final LongAdder visits = new LongAdder();
    final LongAdder withoutAd = new LongAdder();

    /** The ad was one that this simulation has not made. */
    final LongAdder strangeAds = new LongAdder();

    /** No ad server could be reached, or the answer was lost. */
    final LongAdder unanswered = new LongAdder();

    private final Map<Integer, Campaign> campaigns = new ConcurrentHashMap<>();

    /**
     * What happened with one campaign's ads. Something is in doubt when the request was sent and no answer came: the
     * server may have counted it before the line broke.
     */
    static final class Campaign {
        final LongAdder views = new LongAdder();
        final LongAdder viewsInDoubt = new LongAdder();
        final LongAdder clicks = new LongAdder();
        final LongAdder clicksInDoubt = new LongAdder();

        /** Clicks that must not cost anything: the second one on the same ad, or one that came at once. */
        final LongAdder freeClicks = new LongAdder();
    }

    Campaign of(int campaignId) {
        return campaigns.computeIfAbsent(campaignId, id -> new Campaign());
    }

    long views() {
        return campaigns.values().stream().mapToLong(seen -> seen.views.sum()).sum();
    }

    long clicks() {
        return campaigns.values().stream().mapToLong(seen -> seen.clicks.sum()).sum();
    }
}
