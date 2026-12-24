package dev.tkachuk.adnet.sim;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.ToLongFunction;

/** Compares what the visitors have counted with what the advertisers are told. */
final class Comparison {

    private static final double MICROS = 1_000_000;

    private final List<Line> lines;
    private final int days;

    /** Both sides of one campaign. */
    record Line(int campaign, World.Terms terms, Tally.Campaign seen, Report told) {}

    /** The sums of a campaign's reports. */
    record Report(long views, long clicks, long chargedClicks, long costMicros, double expectedClicks) {

        static Report of(List<CampaignClient.Day> days) {
            return new Report(
                    days.stream().mapToLong(CampaignClient.Day::views).sum(),
                    days.stream().mapToLong(CampaignClient.Day::clicks).sum(),
                    days.stream().mapToLong(CampaignClient.Day::chargedClicks).sum(),
                    days.stream().mapToLong(CampaignClient.Day::costMicros).sum(),
                    days.stream()
                            .mapToDouble(CampaignClient.Day::expectedClicks)
                            .sum());
        }
    }

    /** @param days how many days in UTC the simulation touched. Each has a budget of its own */
    Comparison(List<Line> lines, int days) {
        this.lines = List.copyOf(lines);
        this.days = days;
    }

    /** Whether the reports have everything that the visitors are sure of. */
    boolean isComplete() {
        return lines.stream()
                .allMatch(line -> line.told().views() >= line.seen().views.sum()
                        && line.told().clicks() >= line.seen().clicks.sum());
    }

    /** What must not be, one sentence each. Empty if everything adds up. */
    List<String> problems() {
        List<String> problems = new ArrayList<>();
        for (Line line : lines) {
            Tally.Campaign seen = line.seen();
            Report told = line.told();
            String campaign = "campaign " + line.campaign() + ": ";
            compare(campaign, "views", told.views(), seen.views.sum(), seen.viewsInDoubt.sum(), problems);
            compare(campaign, "clicks", told.clicks(), seen.clicks.sum(), seen.clicksInDoubt.sum(), problems);
            long mayCost = told.clicks() - seen.freeClicks.sum();
            if (told.chargedClicks() > mayCost) {
                problems.add(campaign + told.chargedClicks() + " clicks were charged, but only " + mayCost
                        + " were worth money");
            }
            if (told.costMicros() > told.chargedClicks() * line.terms().bidMicros()) {
                problems.add(campaign + "a click cost more than the bid");
            }
            if (told.costMicros() > days * line.terms().dailyBudgetMicros()) {
                problems.add(campaign + "it cost " + units(told.costMicros()) + ", its budget is "
                        + units(line.terms().dailyBudgetMicros()) + " a day");
            }
        }
        if (told(Report::views) == 0 || told(Report::chargedClicks) == 0) {
            problems.add("there was no view or no charged click, so this proves nothing");
        }
        return problems;
    }

    private static void compare(
            String campaign, String what, long told, long seen, long inDoubt, List<String> problems) {
        if (told < seen) {
            problems.add(campaign + (seen - told) + " of " + seen + ' ' + what + " are missing in the report");
        } else if (told > seen + inDoubt) {
            problems.add(campaign + (told - seen - inDoubt) + " more " + what + " in the report than there were");
        }
    }

    /** All campaigns together, for people. */
    String summary() {
        long views = told(Report::views);
        long cost = told(Report::costMicros);
        double expected =
                lines.stream().mapToDouble(line -> line.told().expectedClicks()).sum();
        return String.format(
                Locale.ROOT,
                """
                                      visitors     in doubt      reports
                views             %12d %12d %12d
                clicks            %12d %12d %12d
                clicks charged                             %12d
                clicks expected by the model               %12.1f
                cost                                       %12.2f
                cost of 1,000 views                        %12.2f
                """,
                seen(line -> line.views.sum()),
                seen(line -> line.viewsInDoubt.sum()),
                views,
                seen(line -> line.clicks.sum()),
                seen(line -> line.clicksInDoubt.sum()),
                told(Report::clicks),
                told(Report::chargedClicks),
                expected,
                cost / MICROS,
                views == 0 ? 0 : cost / MICROS * 1_000 / views);
    }

    private long told(ToLongFunction<Report> value) {
        return lines.stream().mapToLong(line -> value.applyAsLong(line.told())).sum();
    }

    private long seen(ToLongFunction<Tally.Campaign> value) {
        return lines.stream().mapToLong(line -> value.applyAsLong(line.seen())).sum();
    }

    private static String units(long micros) {
        return String.format(Locale.ROOT, "%.2f", micros / MICROS);
    }
}
