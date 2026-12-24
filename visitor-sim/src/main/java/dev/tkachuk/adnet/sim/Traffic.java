package dev.tkachuk.adnet.sim;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import org.jspecify.annotations.Nullable;

/** Lets people come to the pages, each at their time, however long the servers take for the others. */
final class Traffic {

    /** Somebody who looks at an ad clicks after one to four seconds. */
    private static final int LEAST_THINKING_MILLIS = 1_100;

    private static final int MOST_THINKING_MILLIS = 4_000;

    /** One click in so many comes twice, and one visit in so many is a program that clicks at once. */
    private static final int DOUBLE_CLICKS = 10;

    private static final int PROGRAMS = 100;

    static final int PROGRESS_SECONDS = 10;

    private final World world;
    private final Map<Integer, Integer> numbers;
    private final AdClient client;
    private final Tally tally;
    private final long seed;

    /** What must never happen, such as an answer that the API does not have. Ends the simulation. */
    private final AtomicReference<@Nullable RuntimeException> mistake = new AtomicReference<>();

    /** @param numbers for the id of each campaign its number in the world */
    Traffic(World world, Map<Integer, Integer> numbers, AdClient client, Tally tally, long seed) {
        this.world = world;
        this.numbers = numbers;
        this.client = client;
        this.tally = tally;
        this.seed = seed;
    }

    /**
     * Runs until all visitors have gone home.
     *
     * @param progress is called every {@link #PROGRESS_SECONDS}, with how many seconds that have been
     */
    void run(int visitsPerSecond, Duration duration, IntConsumer progress) throws InterruptedException {
        long visits = visitsPerSecond * duration.toSeconds();
        long visitsPerPeriod = (long) PROGRESS_SECONDS * visitsPerSecond;
        long start = System.nanoTime();
        SplittableRandom random = new SplittableRandom(seed);
        try (ExecutorService people = Executors.newVirtualThreadPerTaskExecutor()) {
            for (long i = 0; i < visits && mistake.get() == null; i++) {
                long due = start + i * 1_000_000_000L / visitsPerSecond;
                long early = due - System.nanoTime();
                if (early > 0) {
                    Thread.sleep(Duration.ofNanos(early));
                }
                if (i > 0 && i % visitsPerPeriod == 0) {
                    progress.accept((int) (i / visitsPerSecond));
                }
                SplittableRandom own = random.split();
                people.execute(() -> visit(own));
            }
        }
        RuntimeException found = mistake.get();
        if (found != null) {
            throw found;
        }
    }

    private void visit(SplittableRandom random) {
        try {
            tally.visits.increment();
            World.Person person = world.somebody(random);
            World.Page page = world.somePage(random);
            AdClient.Ad ad = client.ad(random.nextInt(1_000), person, page);
            if (ad == null) {
                tally.withoutAd.increment();
                return;
            }
            Integer number = numbers.get(ad.campaign());
            if (number == null) {
                tally.strangeAds.increment();
                return;
            }
            see(ad, number, person, page, random);
        } catch (IOException e) {
            tally.unanswered.increment();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            mistake.compareAndSet(null, e);
        }
    }

    private void see(AdClient.Ad ad, int number, World.Person person, World.Page page, SplittableRandom random)
            throws InterruptedException {
        Tally.Campaign campaign = tally.of(ad.campaign());
        try {
            client.view(ad, person);
            campaign.views.increment();
        } catch (IOException e) {
            campaign.viewsInDoubt.increment();
            return;
        }
        if (random.nextInt(PROGRAMS) == 0) {
            click(ad, person, campaign, true);
        } else if (random.nextDouble() < world.clickChance(number, person, page)) {
            Thread.sleep(random.nextInt(LEAST_THINKING_MILLIS, MOST_THINKING_MILLIS));
            click(ad, person, campaign, false);
            if (random.nextInt(DOUBLE_CLICKS) == 0) {
                click(ad, person, campaign, true);
            }
        }
    }

    private void click(AdClient.Ad ad, World.Person person, Tally.Campaign campaign, boolean free)
            throws InterruptedException {
        try {
            client.click(ad, person);
            campaign.clicks.increment();
            if (free) {
                campaign.freeClicks.increment();
            }
        } catch (IOException e) {
            campaign.clicksInDoubt.increment();
        }
    }
}
