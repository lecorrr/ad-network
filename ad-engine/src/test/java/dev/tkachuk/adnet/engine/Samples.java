package dev.tkachuk.adnet.engine;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Keywords;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.zip.CRC32C;

/** Campaigns, requests and models for tests, made by hand or at random. */
final class Samples {

    /** 2026-12-14, a Monday, 10:00 UTC. */
    static final long NOW = 1_797_242_400_000L;

    static final int TODAY = AdRequest.dayOf(NOW);
    static final long UNIT = 1_000_000;

    private static final List<String> COUNTRIES = List.of("UA", "PL", "DE", "FR", "US");
    private static final List<String> WORDS =
            List.of("shoes", "running shoes", "coffee", "travel", "java", "garden", "music", "bicycle", "books", "tea");

    private static final List<Device> DEVICES = List.of(Device.values());
    private static final List<Integer> HOURS = IntStream.range(0, 24).boxed().toList();

    private Samples() {}

    static CampaignMessage message(int id, long bidMicros) {
        return new CampaignMessage(
                id,
                1,
                1,
                true,
                bidMicros,
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of(),
                0,
                "t",
                "x",
                "https://shop.example/");
    }

    static CampaignMessage withTargeting(
            CampaignMessage message,
            Set<String> countries,
            Set<Device> devices,
            Set<String> keywords,
            Set<Integer> hours) {
        return new CampaignMessage(
                message.id(),
                message.advertiserId(),
                message.version(),
                message.active(),
                message.bidMicros(),
                countries,
                devices,
                keywords,
                hours,
                message.viewsPerUserAndDay(),
                message.title(),
                message.text(),
                message.landingUrl());
    }

    static CampaignMessage withViewLimit(CampaignMessage message, int viewsPerUserAndDay) {
        return new CampaignMessage(
                message.id(),
                message.advertiserId(),
                message.version(),
                message.active(),
                message.bidMicros(),
                message.countries(),
                message.devices(),
                message.keywords(),
                message.hours(),
                viewsPerUserAndDay,
                message.title(),
                message.text(),
                message.landingUrl());
    }

    static CampaignMessage paused(CampaignMessage message) {
        return new CampaignMessage(
                message.id(),
                message.advertiserId(),
                message.version(),
                false,
                message.bidMicros(),
                message.countries(),
                message.devices(),
                message.keywords(),
                message.hours(),
                message.viewsPerUserAndDay(),
                message.title(),
                message.text(),
                message.landingUrl());
    }

    /** A campaign with plenty of money for today. */
    static Campaign funded(CampaignMessage message) {
        Budget budget = new Budget();
        budget.lend(TODAY, 1000 * UNIT);
        return new Campaign(message, budget);
    }

    static AdRequest request() {
        return new AdRequest().reset(1, Device.DESKTOP, 42, NOW);
    }

    static List<Campaign> randomCampaigns(int count, Random random) {
        List<Campaign> campaigns = new ArrayList<>(count);
        for (int id = 1; id <= count; id++) {
            long bid = (long) (UNIT * 0.2 * Math.exp(random.nextGaussian() * 0.7)) + 1;
            CampaignMessage message = withTargeting(
                    message(id, bid),
                    pick(COUNTRIES, random, 0.4, 2),
                    pick(DEVICES, random, 0.7, 2),
                    pick(WORDS, random, 0.3, 3),
                    pick(HOURS, random, 0.75, 12));
            if (random.nextInt(10) == 0) {
                message = withViewLimit(message, 1 + random.nextInt(3));
            }
            campaigns.add(random.nextInt(20) == 0 ? new Campaign(message, new Budget()) : funded(message));
        }
        return campaigns;
    }

    private static <T> Set<T> pick(List<T> values, Random random, double none, int most) {
        if (random.nextDouble() < none) {
            return Set.of();
        }
        Set<T> picked = new HashSet<>();
        int count = 1 + random.nextInt(most);
        for (int i = 0; i < count; i++) {
            picked.add(values.get(random.nextInt(values.size())));
        }
        return Set.copyOf(picked);
    }

    static void randomize(AdRequest request, Random random) {
        Device device = DEVICES.get(random.nextInt(DEVICES.size()));
        request.reset(random.nextInt(200), device, 1 + random.nextInt(50), NOW + random.nextInt(24) * 3_600_000L);
        if (random.nextInt(8) > 0) {
            String country = COUNTRIES.get(random.nextInt(COUNTRIES.size()));
            request.setCountry((byte) country.charAt(0), (byte) country.charAt(1));
        }
        for (int i = random.nextInt(5); i > 0; i--) {
            request.addKeyword(Keywords.hash(WORDS.get(random.nextInt(WORDS.size()))));
        }
    }

    /** A model file with random weights, as adtrain would write it. */
    static MemorySegment modelFile(int bits, float pairLimit, Random random) {
        int tableSize = 1 << bits;
        MemorySegment file = Arena.ofAuto().allocate(64 + 3L * tableSize * Float.BYTES, 64);
        file.set(ModelWeights.INT, 0, 0x4D434441);
        file.set(ModelWeights.INT, 4, 1);
        file.set(ModelWeights.INT, 8, bits);
        file.set(ModelWeights.INT, 12, bits);
        file.set(ModelWeights.INT, 16, bits);
        file.set(ModelWeights.FLOAT, 20, -3.5f);
        file.set(ModelWeights.FLOAT, 24, pairLimit);
        file.set(ModelWeights.LONG, 32, 77);
        file.set(ModelWeights.LONG, 40, 1_000_000);
        for (int i = 0; i < 3 * tableSize; i++) {
            // Pairs are spread evenly up to the limit. Cut off there, many would be the same number, and four of them
            // can add up to 0: a test on such weights once passed without the pairs being added at all.
            float weight = i < 2 * tableSize
                    ? (float) (random.nextGaussian() * 0.4)
                    : pairLimit * (2 * random.nextFloat() - 1);
            file.set(ModelWeights.FLOAT, 64 + (long) i * Float.BYTES, weight);
        }
        return sealed(file);
    }

    /** Puts the right checksum into a file that a test has changed. */
    static MemorySegment sealed(MemorySegment file) {
        CRC32C crc = new CRC32C();
        crc.update(file.asSlice(0, 60).asByteBuffer());
        crc.update(file.asSlice(64).asByteBuffer());
        file.set(ModelWeights.INT, 60, (int) crc.getValue());
        return file;
    }
}
