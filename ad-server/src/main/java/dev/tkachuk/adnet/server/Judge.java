package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.contracts.ClickVerdict;
import dev.tkachuk.adnet.engine.AdRequest;
import dev.tkachuk.adnet.engine.AdTicket;
import dev.tkachuk.adnet.engine.Budget;
import dev.tkachuk.adnet.engine.CountTable;
import dev.tkachuk.adnet.engine.CountTable.WhenFull;
import dev.tkachuk.adnet.engine.ImpressionIds;

/**
 * Decides whether a view or a click that comes back counts. An ad counts as seen once and as clicked once, and only here,
 * on the server that served it. All loops share this.
 *
 * <p>Where it is not certain that something is the first of its kind, it does not count: a click too few costs the network
 * a little, a click too many costs an advertiser.
 */
final class Judge {

    /** Views and clicks count for this long after the ad was served. */
    static final long MAX_AGE_MILLIS = 30 * 60_000;

    /** Nobody reads an ad and clicks it sooner than this. */
    static final long MIN_CLICK_AGE_MILLIS = 1_000;

    /**
     * What the tables count in. An entry is made in the period in which its ad was served, and can be overwritten when an
     * ad comes back that is at least one whole period younger. By then the first ad has been too old for ten minutes, so
     * not even a thread that was stopped between looking at the clock and at the table counts it twice.
     */
    private static final long PERIOD_MILLIS = MAX_AGE_MILLIS + 10 * 60_000;

    private static final int LIVE_PERIODS = 2;

    private final int server;
    private final long startMillis;
    private final CountTable seen;
    private final CountTable clicked;

    /**
     * A judge that remembers nothing yet.
     *
     * @param startMillis what was served before cannot be judged: the tables are empty after a restart
     * @param views how many views to have room for within 80 minutes, with a quarter as many clicks
     */
    Judge(int server, long startMillis, long views) {
        this.server = server;
        this.startMillis = startMillis;
        this.seen = new CountTable(views, LIVE_PERIODS, WhenFull.REFUSE);
        this.clicked = new CountTable(Math.max(1, views / 4), LIVE_PERIODS, WhenFull.REFUSE);
    }

    boolean countsAsView(AdTicket ticket, long nowMillis) {
        return problemOf(ticket, nowMillis) == ClickVerdict.NONE && addTo(seen, ticket) == 1;
    }

    /**
     * Judges a click, and charges it if it is good. The caller has made sure that its event will be sent.
     *
     * @return anything but {@link ClickVerdict#NONE}
     */
    ClickVerdict judgeClick(AdTicket ticket, Budget budget, long nowMillis) {
        ClickVerdict problem = problemOf(ticket, nowMillis);
        if (problem != ClickVerdict.NONE) {
            return problem;
        }
        if (nowMillis - ImpressionIds.timeMillis(ticket.impressionId()) < MIN_CLICK_AGE_MILLIS) {
            return ClickVerdict.TOO_FAST;
        }
        int count = addTo(clicked, ticket);
        if (count != 1) {
            return count == CountTable.FULL ? ClickVerdict.NOT_REMEMBERED : ClickVerdict.REPEATED;
        }
        return budget.charge(AdRequest.dayOf(nowMillis), ticket.priceMicros())
                ? ClickVerdict.CHARGED
                : ClickVerdict.NO_BUDGET;
    }

    private ClickVerdict problemOf(AdTicket ticket, long nowMillis) {
        if (ImpressionIds.server(ticket.impressionId()) != server) {
            return ClickVerdict.OTHER_SERVER;
        }
        long servedMillis = ImpressionIds.timeMillis(ticket.impressionId());
        if (nowMillis - servedMillis > MAX_AGE_MILLIS) {
            return ClickVerdict.EXPIRED;
        }
        return servedMillis < startMillis ? ClickVerdict.NOT_REMEMBERED : ClickVerdict.NONE;
    }

    /** All that comes back about one ad is counted in the same period, whenever it comes. */
    private static int addTo(CountTable table, AdTicket ticket) {
        long id = ticket.impressionId();
        return table.add(CountTable.key(id, 0), (int) (ImpressionIds.timeMillis(id) / PERIOD_MILLIS));
    }
}
