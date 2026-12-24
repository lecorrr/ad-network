package dev.tkachuk.adnet.campaigns;

/**
 * Spreads a day's budget over the day. The money becomes free at an even pace, and the ad servers can borrow only what is
 * free. Without this an ad with many keywords would be gone by breakfast.
 *
 * <p>A loan is between a thousandth and a hundredth of the budget. The upper limit keeps small what several servers hold
 * and do not spend. The lower one keeps the ledger small: a campaign has at most a thousand loans a day, and up to a
 * thousandth of its budget can stay unspent for it.
 */
final class Pacing {

    private static final long SECONDS_PER_DAY = 86_400;

    /** This much of the day's budget is free at midnight, or early visitors would see no ad at all. */
    private static final long HEAD_START_SECONDS = 3_600;

    private static final long FEWEST_LOANS = 100;
    private static final long MOST_LOANS = 1_000;

    private Pacing() {}

    /**
     * How much of the budget may be lent in total by this second of the day. One click can be paid at any time, however
     * small the budget is.
     */
    static long free(long bidMicros, long budgetMicros, long secondOfDay) {
        long seconds = Math.min(SECONDS_PER_DAY, secondOfDay + HEAD_START_SECONDS);
        // In two parts, since the product of a large budget and the seconds has more than 64 bits.
        long micros =
                budgetMicros / SECONDS_PER_DAY * seconds + budgetMicros % SECONDS_PER_DAY * seconds / SECONDS_PER_DAY;
        return Math.min(budgetMicros, Math.max(bidMicros, micros));
    }

    /** The next loan, or 0 if there is not enough for one now. */
    static long nextLoan(long bidMicros, long budgetMicros, long lentMicros, long secondOfDay) {
        long left = free(bidMicros, budgetMicros, secondOfDay) - lentMicros;
        long smallest = Math.max(bidMicros, budgetMicros / MOST_LOANS);
        long largest = Math.max(bidMicros, budgetMicros / FEWEST_LOANS);
        return left >= smallest ? Math.min(left, largest) : 0;
    }
}
