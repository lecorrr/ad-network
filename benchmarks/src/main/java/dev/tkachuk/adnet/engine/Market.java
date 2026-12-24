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
import java.util.function.Supplier;
import java.util.zip.CRC32C;

/**
 * Made-up campaigns and pages. Bids are spread like prices usually are (log-normal), and countries and keywords as
 * unevenly as in life (Zipf): a few are asked for by many campaigns and most by few.
 */
final class Market {

    /** 2026-12-14, 10:00 UTC. */
    static final long NOW = 1_797_242_400_000L;

    static final int REQUESTS = 1 << 12;

    private static final List<Device> DEVICES = List.of(Device.values());
    private static final int COUNTRIES = 40;
    private static final int KEYWORDS = 5_000;
    private static final int KEYWORDS_OF_A_PAGE = 5;
    private static final int PEOPLE = 1_000_000;
    private static final int SLOTS = 2_000;

    private static final int TABLE_BITS = 20;
    private static final float PAIR_LIMIT = 0.25f; // what adtrain uses if it is not told otherwise
    private static final float NO_LIMIT = 10;

    private final Random random = new Random(1);
    private final double[] countryShares = zipf(COUNTRIES);
    private final double[] keywordShares = zipf(KEYWORDS);

    private static double[] zipf(int values) {
        double[] sums = new double[values];
        double sum = 0;
        for (int i = 0; i < values; i++) {
            sum += 1.0 / (i + 1);
            sums[i] = sum;
        }
        return sums;
    }

    private int pick(double[] shares) {
        double at = random.nextDouble() * shares[shares.length - 1];
        int low = 0;
        int high = shares.length - 1;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (shares[middle] < at) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    private Device device() {
        return DEVICES.get(random.nextInt(DEVICES.size()));
    }

    private String country() {
        int number = pick(countryShares);
        return "" + (char) ('A' + number / 26) + (char) ('A' + number % 26);
    }

    private String keyword() {
        return "word " + pick(keywordShares);
    }

    private <T> Set<T> some(double chance, int most, Supplier<T> value) {
        Set<T> values = new HashSet<>();
        if (random.nextDouble() < chance) {
            for (int i = 1 + random.nextInt(most); i > 0; i--) {
                values.add(value.get());
            }
        }
        return Set.copyOf(values);
    }

    /** Of ten campaigns, six ask for countries, three for devices, two for hours and seven for keywords. */
    List<Campaign> campaigns(int count) {
        List<Campaign> campaigns = new ArrayList<>(count);
        for (int id = 1; id <= count; id++) {
            CampaignMessage message = new CampaignMessage(
                    id,
                    1,
                    1,
                    true,
                    (long) (200_000 * Math.exp(random.nextGaussian() * 0.7)) + 1,
                    some(0.6, 4, this::country),
                    some(0.3, 2, this::device),
                    some(0.7, 5, this::keyword),
                    some(0.2, 12, () -> random.nextInt(24)),
                    random.nextInt(4) == 0 ? 3 : 0,
                    "title",
                    "text",
                    "https://shop.example/");
            Budget budget = new Budget();
            if (random.nextInt(20) != 0) {
                budget.lend(AdRequest.dayOf(NOW), 1_000_000_000_000L);
            }
            campaigns.add(new Campaign(message, budget));
        }
        return campaigns;
    }

    AdRequest[] requests() {
        AdRequest[] requests = new AdRequest[REQUESTS];
        for (int i = 0; i < REQUESTS; i++) {
            AdRequest request = new AdRequest()
                    .reset(
                            random.nextInt(SLOTS),
                            device(),
                            random.nextInt(PEOPLE),
                            NOW + random.nextInt(14) * 3_600_000L);
            String country = country();
            request.setCountry((byte) country.charAt(0), (byte) country.charAt(1));
            for (int j = 0; j < KEYWORDS_OF_A_PAGE; j++) {
                request.addKeyword(Keywords.hash(keyword()));
            }
            requests[i] = request;
        }
        return requests;
    }

    /**
     * A model file as adtrain writes it, with three tables of a million weights.
     *
     * @param tellsLimit whether the header has the true limit of the weights for pairs. With a limit of 10 instead, no
     *     campaign can be ruled out, and an auction scores all that fit
     */
    ModelWeights model(boolean tellsLimit) {
        int size = 1 << TABLE_BITS;
        MemorySegment file = Arena.ofAuto().allocate(64 + 3L * size * Float.BYTES, 64);
        file.set(ModelWeights.INT, 0, 0x4D434441);
        file.set(ModelWeights.INT, 4, 1);
        file.set(ModelWeights.INT, 8, TABLE_BITS);
        file.set(ModelWeights.INT, 12, TABLE_BITS);
        file.set(ModelWeights.INT, 16, TABLE_BITS);
        file.set(ModelWeights.FLOAT, 20, -4);
        file.set(ModelWeights.FLOAT, 24, tellsLimit ? PAIR_LIMIT : NO_LIMIT);
        for (int i = 0; i < 3 * size; i++) {
            double weight = random.nextGaussian() * (i < 2 * size ? 0.4 : 0.1);
            if (i >= 2 * size) {
                weight = Math.clamp(weight, -PAIR_LIMIT, PAIR_LIMIT);
            }
            file.set(ModelWeights.FLOAT, 64 + (long) i * Float.BYTES, (float) weight);
        }
        CRC32C crc = new CRC32C();
        crc.update(file.asSlice(0, ModelWeights.CHECKSUM).asByteBuffer());
        crc.update(file.asSlice(ModelWeights.HEADER_BYTES).asByteBuffer());
        file.set(ModelWeights.INT, ModelWeights.CHECKSUM, (int) crc.getValue());
        return ModelWeights.read(file);
    }
}
