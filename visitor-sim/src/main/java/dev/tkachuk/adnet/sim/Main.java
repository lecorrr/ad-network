package dev.tkachuk.adnet.sim;

import dev.tkachuk.adnet.service.Secret;
import dev.tkachuk.adnet.service.Startup;
import java.io.IOException;
import java.io.PrintStream;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntConsumer;

/**
 * Makes campaigns, lets people look at pages and click, and then asks for the reports. Ends with 0 if the reports say what
 * the people have seen, and with 1 if not.
 */
public final class Main {

    private static final int CAMPAIGNS_PER_ADVERTISER = 20;

    /** The writer waits a second for more events, and a part of the way may be starting again. */
    private static final Duration PATIENCE = Duration.ofSeconds(30);

    private final Settings settings;
    private final Clock clock;
    private final PrintStream out;
    private final Duration patience;

    /** For each campaign, in the order of their numbers in the world, its id and its advertiser's key. */
    private final List<Made> made = new ArrayList<>();

    private record Made(int id, Secret key) {}

    /** Says how many of the last ads were clicked. That goes up when the servers get a better click model. */
    private static final class Progress implements IntConsumer {
        private final Tally tally;
        private final PrintStream out;
        private long viewsBefore;
        private long clicksBefore;

        Progress(Tally tally, PrintStream out) {
            this.tally = tally;
            this.out = out;
        }

        @Override
        public void accept(int seconds) {
            long views = tally.views() - viewsBefore;
            long clicks = tally.clicks() - clicksBefore;
            out.printf(
                    Locale.ROOT,
                    "%4d s %7d views %6.2f%% clicked%n",
                    seconds,
                    views,
                    100.0 * clicks / Math.max(1, views));
            viewsBefore += views;
            clicksBefore += clicks;
        }
    }

    /** @param patience how long to wait for the reports when nothing new appears in them */
    Main(Settings settings, Clock clock, PrintStream out, Duration patience) {
        this.settings = settings;
        this.clock = clock;
        this.out = out;
        this.patience = patience;
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        Settings settings = Startup.begin(Main.class, "visitor-sim", Settings::from);
        boolean addsUp = new Main(settings, Clock.systemUTC(), System.out, PATIENCE).run();
        System.exit(addsUp ? 0 : 1);
    }

    /** True if everything adds up. */
    boolean run() throws IOException, InterruptedException {
        String run = "run-" + Long.toString(clock.millis(), 36);
        World world = new World(settings.seed(), run, settings.campaigns(), settings.clickBoost());
        Tally tally = new Tally();
        LocalDate firstDay = today();
        try (CampaignClient service = new CampaignClient(settings.campaignService())) {
            makeCampaigns(service, world, run);
            out.printf(
                    "%d campaigns, %d visits a second for %d seconds%n",
                    made.size(), settings.visitsPerSecond(), settings.duration().toSeconds());
            try (AdClient ads = new AdClient(settings.adServers(), settings.countryHeader())) {
                Map<Integer, Integer> numbers = new HashMap<>();
                for (int i = 0; i < made.size(); i++) {
                    numbers.put(made.get(i).id(), i);
                }
                new Traffic(world, numbers, ads, tally, settings.seed())
                        .run(settings.visitsPerSecond(), settings.duration(), new Progress(tally, out));
            }
            out.printf(
                    "%d visits, %d without an ad, %d with an ad of somebody else, %d without an answer%n",
                    tally.visits.sum(), tally.withoutAd.sum(), tally.strangeAds.sum(), tally.unanswered.sum());
            Comparison comparison = awaitReports(service, world, tally, firstDay);
            out.print(comparison.summary());
            List<String> problems = comparison.problems();
            problems.forEach(out::println);
            out.println(problems.isEmpty() ? "everything adds up" : problems.size() + " things do not add up");
            return problems.isEmpty();
        }
    }

    private void makeCampaigns(CampaignClient service, World world, String run)
            throws IOException, InterruptedException {
        Secret key = settings.operatorKey(); // Replaced before the first campaign.
        for (World.Terms terms : world.campaigns()) {
            if (made.size() % CAMPAIGNS_PER_ADVERTISER == 0) {
                String name = run + " advertiser " + made.size() / CAMPAIGNS_PER_ADVERTISER;
                key = service.addAdvertiser(settings.operatorKey(), name);
            }
            made.add(new Made(service.create(key, terms), key));
        }
        for (Made campaign : made) {
            while (!service.isPublished(campaign.key(), campaign.id())) {
                Thread.sleep(100);
            }
        }
    }

    /** Asks until everything has arrived, or nothing new comes any more. */
    private Comparison awaitReports(CampaignClient service, World world, Tally tally, LocalDate firstDay)
            throws IOException, InterruptedException {
        long lastNews = System.nanoTime();
        String before = "";
        while (true) {
            Comparison comparison = compare(service, world, tally, firstDay);
            String summary = comparison.summary();
            long now = System.nanoTime();
            if (!summary.equals(before)) {
                lastNews = now;
                before = summary;
            }
            if (comparison.isComplete()) {
                // Once more, a little later: something may still come twice.
                Thread.sleep(3_000);
                return compare(service, world, tally, firstDay);
            }
            if (now - lastNews > patience.toNanos()) {
                return comparison;
            }
            Thread.sleep(500);
        }
    }

    private Comparison compare(CampaignClient service, World world, Tally tally, LocalDate firstDay)
            throws IOException, InterruptedException {
        LocalDate lastDay = today();
        List<Comparison.Line> lines = new ArrayList<>();
        for (int i = 0; i < made.size(); i++) {
            Made campaign = made.get(i);
            lines.add(new Comparison.Line(
                    campaign.id(),
                    world.campaigns().get(i),
                    tally.of(campaign.id()),
                    Comparison.Report.of(service.report(campaign.key(), campaign.id(), firstDay, lastDay))));
        }
        return new Comparison(lines, Math.toIntExact(ChronoUnit.DAYS.between(firstDay, lastDay) + 1));
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
