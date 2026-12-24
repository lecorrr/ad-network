package dev.tkachuk.adnet.sim;

import dev.tkachuk.adnet.contracts.Device;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.stream.Collectors;

/**
 * The campaigns, pages and people of a simulation, and the thing that nobody in the network knows: how likely it is that
 * somebody clicks. The click model has to find that out from the events.
 */
final class World {

    private static final List<String> TOPICS = List.of(
            "running shoes",
            "marathon",
            "trail running",
            "fitness",
            "yoga",
            "кросівки",
            "біг",
            "спорт",
            "bicycles",
            "camping",
            "tents",
            "hiking boots",
            "подорожі",
            "flights",
            "hotels",
            "city breaks",
            "laptops",
            "mechanical keyboards",
            "monitors",
            "ноутбуки",
            "phones",
            "headphones",
            "cameras",
            "photography",
            "coffee",
            "espresso machines",
            "recipes",
            "кава",
            "baking",
            "gardening",
            "tools",
            "furniture",
            "меблі",
            "lighting",
            "books",
            "online courses",
            "programming",
            "java",
            "insurance",
            "car tyres");

    private static final List<String> COUNTRIES = List.of("UA", "UA", "UA", "UA", "PL", "PL", "DE", "US");

    private static final int PEOPLE = 20_000;
    private static final int PAGES = 60;

    /** One visitor in a hundred clicks a typical ad. */
    private static final double TYPICAL_LOGIT = -4.6;

    private final long seed;
    private final String run;
    private final double clickBoost;
    private final List<Terms> campaigns = new ArrayList<>();
    private final List<Set<String>> topicsOfCampaigns = new ArrayList<>();
    private final List<Person> people = new ArrayList<>();
    private final List<Page> pages = new ArrayList<>();

    /** What campaign-service wants to know about a campaign, in the words of its API. */
    record Terms(
            String name,
            boolean active,
            long bidMicros,
            long dailyBudgetMicros,
            Set<String> countries,
            Set<Device> devices,
            Set<String> keywords,
            Set<Integer> hours,
            int viewsPerUserAndDay,
            String title,
            String text,
            String landingUrl) {}

    record Person(String cookie, String country, Device device) {}

    /** @param keywords what the page sends for its topics */
    record Page(int slot, Set<String> topics, List<String> keywords) {}

    /**
     * Makes everything up.
     *
     * @param run different for every run. It is a part of every name and every keyword, so campaigns that are left from
     *     earlier runs do not fit the pages of this one
     */
    World(long seed, String run, int campaignCount, double clickBoost) {
        this.seed = seed;
        this.run = run;
        this.clickBoost = clickBoost;
        Random random = new Random(seed);
        for (int i = 0; i < campaignCount; i++) {
            // One in five is for any page, the others for a few topics.
            Set<String> topics = i % 5 == 0 ? Set.of() : someTopics(1 + random.nextInt(5), random);
            topicsOfCampaigns.add(topics);
            campaigns.add(campaign(i, topics.isEmpty() ? Set.of(run) : keywords(topics), random));
        }
        for (int i = 0; i < PEOPLE; i++) {
            // As the ad server would have made it up. 0 is not a number of a visitor.
            String cookie = "adnet=" + HexFormat.of().toHexDigits(random.nextLong() | 1);
            people.add(new Person(cookie, pick(COUNTRIES, random), device(random)));
        }
        for (int i = 0; i < PAGES; i++) {
            Set<String> topics = someTopics(1 + random.nextInt(4), random);
            List<String> keywords = new ArrayList<>(keywords(topics));
            keywords.add(run);
            pages.add(new Page(1 + i % 12, topics, keywords));
        }
    }

    List<Terms> campaigns() {
        return campaigns;
    }

    Person somebody(SplittableRandom random) {
        return people.get(random.nextInt(people.size()));
    }

    Page somePage(SplittableRandom random) {
        return pages.get(random.nextInt(pages.size()));
    }

    private Set<String> keywords(Set<String> topics) {
        return topics.stream().map(topic -> topic + ' ' + run).collect(Collectors.toSet());
    }

    private Terms campaign(int number, Set<String> keywords, Random random) {
        long bid = Math.round(250_000 * Math.exp(0.6 * random.nextGaussian()));
        // One in six has money for a few clicks only: it has to stop in time. The others run dry sooner or later, and
        // then
        // somebody else gets the pages.
        long budget = bid * (number % 6 == 5 ? 4 : 30 + random.nextInt(570));
        Set<String> countries = number % 4 == 1 ? Set.of("UA") : Set.of();
        Set<Device> devices = number % 7 == 3 ? EnumSet.of(Device.MOBILE, Device.TABLET) : Set.of();
        return new Terms(
                run + " campaign " + number,
                true,
                bid,
                budget,
                countries,
                devices,
                keywords,
                Set.of(),
                number % 10 == 7 ? 2 : 0,
                "Offer " + number,
                "Реклама " + number + " with \"quotes\" and <tags>",
                "https://shop" + number + ".example/?from=ad&run=" + run);
    }

    private static Set<String> someTopics(int count, Random random) {
        Set<String> topics = new HashSet<>();
        while (topics.size() < count) {
            topics.add(pick(TOPICS, random));
        }
        return topics;
    }

    private static Device device(Random random) {
        double share = random.nextDouble();
        return share < 0.6 ? Device.MOBILE : share < 0.95 ? Device.DESKTOP : Device.TABLET;
    }

    private static <T> T pick(List<T> values, Random random) {
        return values.get(random.nextInt(values.size()));
    }

    /**
     * How likely this person clicks this campaign's ad on this page. Every campaign has its own appeal and is liked more
     * on some devices, in some countries and next to some topics; the slots differ in how well they are seen.
     */
    double clickChance(int campaign, Person person, Page page) {
        double logit = TYPICAL_LOGIT
                + clickBoost
                + 0.8 * taste("campaign", campaign)
                + 0.5 * taste("slot", page.slot())
                + 0.4 * taste("device" + person.device(), campaign)
                + 0.3 * taste("country" + person.country(), campaign);
        for (String topic : page.topics()) {
            if (topicsOfCampaigns.get(campaign).contains(topic)) {
                logit += 0.4 + 0.3 * taste(topic, campaign);
            }
        }
        return 1 / (1 + Math.exp(-logit));
    }

    /** From a normal distribution, and always the same for the same thing. */
    private double taste(String kind, int number) {
        return new Random(seed * 31 + kind.hashCode() * 1_000_003L + number * 7_919L).nextGaussian();
    }
}
