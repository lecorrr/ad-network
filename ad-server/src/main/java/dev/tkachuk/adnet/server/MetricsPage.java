package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.loop.EventLoop;
import dev.tkachuk.adnet.loop.LoopStats;
import dev.tkachuk.adnet.loop.TcpServer;
import dev.tkachuk.adnet.service.MetricsText;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** The page with everything the server counts. */
final class MetricsPage {

    private MetricsPage() {}

    static String of(
            Metrics metrics,
            Catalog catalog,
            List<EventLoop> loops,
            List<EventRing> rings,
            @Nullable TcpServer connections) {
        MetricsText page = new MetricsText("adserver_");
        page.counter("ads", "Ads that were served", metrics.adsServed.sum());
        page.counter("requests_without_ad", "Requests that no ad fits", metrics.requestsWithoutAd.sum());
        page.counter("bad_requests", "Requests that make no sense", metrics.badRequests.sum());
        page.counter("campaigns_scored", "Campaigns the click model was asked about", metrics.campaignsScored.sum());
        page.counter("views", "Views that count", metrics.viewsCounted.sum());
        page.counter("views_not_counted", "Views that were repeated or too old", metrics.viewsNotCounted.sum());
        page.family("clicks_total", "counter", "Clicks by what became of them");
        metrics.clicks.forEach((verdict, count) ->
                page.sample("clicks_total", "verdict", verdict.name().toLowerCase(Locale.ROOT), count.sum()));

        page.counter("events_sent", "Events that Kafka has confirmed", metrics.eventsSent.sum());
        page.counter("events_without_room", "Views and clicks without an event", metrics.eventsWithoutRoom.sum());
        page.counter("events_lost", "Events that had room and were lost; should be 0", metrics.eventsLost.sum());
        page.gauge(
                "events_waiting",
                "Events on their way to the publisher",
                rings.stream().mapToInt(EventRing::size).sum());

        page.gauge("campaigns", "Campaigns that take part", catalog.index().size());
        page.counter("catalogs", "How often the index was built", metrics.catalogs.sum());
        page.counter("bad_campaigns", "Messages about campaigns that make no sense", metrics.badCampaigns.sum());
        page.gauge(
                "click_model_time_seconds",
                "Time of the last view the click model has learned from; 0 without a model",
                catalog.index().model().weights().number() / 1000.0);
        page.counter("loans", "Loans from campaign-service", metrics.loans.sum());
        page.counter("failed_loan_requests", "Requests for loans without an answer", metrics.failedLoanRequests.sum());

        addLoops(page, loops);
        if (connections != null) {
            page.gauge("connections", "Open connections", connections.openConnections());
            page.counter("connections_accepted", "Connections so far", connections.acceptedConnections());
            page.counter("connections_refused", "Connections above the limit", connections.refusedConnections());
        }
        return page.toString();
    }

    private static void addLoops(MetricsText page, List<EventLoop> loops) {
        List<LoopStats> stats = loops.stream().map(EventLoop::stats).toList();
        page.family("loop_busy_seconds_total", "counter", "Time a loop has worked and not waited");
        for (int i = 0; i < loops.size(); i++) {
            page.sample(
                    "loop_busy_seconds_total",
                    "loop",
                    loops.get(i).name(),
                    stats.get(i).busyNanos() / 1e9);
        }
        page.family(
                "loop_longest_round_seconds", "gauge", "The longest a loop has let others wait since the last look");
        for (int i = 0; i < loops.size(); i++) {
            page.sample(
                    "loop_longest_round_seconds",
                    "loop",
                    loops.get(i).name(),
                    stats.get(i).longestRoundNanos() / 1e9);
        }
        page.family("loop_failed_tasks_total", "counter", "Tasks that threw an exception");
        for (int i = 0; i < loops.size(); i++) {
            page.sample(
                    "loop_failed_tasks_total",
                    "loop",
                    loops.get(i).name(),
                    stats.get(i).failedTasks());
        }
    }
}
