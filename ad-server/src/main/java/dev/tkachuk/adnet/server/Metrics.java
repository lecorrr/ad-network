package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.contracts.ClickVerdict;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/** What the server counts. All threads write, the metrics page reads. */
final class Metrics {

    final LongAdder adsServed = new LongAdder();
    /** Requests that no campaign fits, or none with money left. */
    final LongAdder requestsWithoutAd = new LongAdder();

    final LongAdder campaignsScored = new LongAdder();
    final LongAdder viewsCounted = new LongAdder();
    /** Seen before, too old, or served elsewhere. */
    final LongAdder viewsNotCounted = new LongAdder();

    final Map<ClickVerdict, LongAdder> clicks = new EnumMap<>(ClickVerdict.class);
    final LongAdder badRequests = new LongAdder();

    /** Views and clicks that did not count because their event found no room. */
    final LongAdder eventsWithoutRoom = new LongAdder();

    final LongAdder eventsSent = new LongAdder();
    /** Events that had room and still never reached Kafka. */
    final LongAdder eventsLost = new LongAdder();

    final LongAdder catalogs = new LongAdder();
    final LongAdder badCampaigns = new LongAdder();
    final LongAdder loans = new LongAdder();
    final LongAdder failedLoanRequests = new LongAdder();

    Metrics() {
        for (ClickVerdict verdict : ClickVerdict.values()) {
            if (verdict != ClickVerdict.NONE) {
                clicks.put(verdict, new LongAdder());
            }
        }
    }

    void countClick(ClickVerdict verdict) {
        LongAdder counter = clicks.get(verdict);
        if (counter == null) {
            throw new IllegalArgumentException("a click with the verdict " + verdict);
        }
        counter.increment();
    }
}
