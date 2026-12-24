package dev.tkachuk.adnet.engine;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Keywords;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.IntPredicate;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.roaringbitmap.FastAggregation;
import org.roaringbitmap.RoaringBitmap;

/** Finding all campaigns that fit a page: the index of this project against compressed bitmaps from a library. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(2)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
public class MatchingBenchmark {

    @Param({"1000", "10000", "100000"})
    public int campaigns;

    private TargetingIndex index;
    private Matches matches;
    private AdRequest[] requests;
    private int next;

    private final RoaringBitmap withoutKeywords = new RoaringBitmap();
    private final Map<Long, RoaringBitmap> byKeyword = new HashMap<>();
    private final RoaringBitmap[] byCountry = new RoaringBitmap[AdRequest.UNKNOWN_COUNTRY + 1];
    private final RoaringBitmap[] byDevice = new RoaringBitmap[Device.values().length];
    private final RoaringBitmap[] byHour = new RoaringBitmap[24];

    @Setup
    public void prepare() {
        Market market = new Market();
        List<Campaign> all = market.campaigns(campaigns);
        requests = market.requests();
        index = new TargetingIndex(all, new JavaClickModel(ModelWeights.untrained(0.01)));
        matches = new Matches(index);

        for (int place = 0; place < index.size(); place++) {
            CampaignMessage campaign = index.campaign(place).message();
            if (campaign.keywords().isEmpty()) {
                withoutKeywords.add(place);
            }
            for (String keyword : campaign.keywords()) {
                byKeyword
                        .computeIfAbsent(Keywords.hash(keyword), hash -> new RoaringBitmap())
                        .add(place);
            }
        }
        fill(
                byCountry,
                (campaign, code) -> campaign.countries().isEmpty()
                        || campaign.countries().stream()
                                .anyMatch(country ->
                                        AdRequest.countryCode(country.charAt(0), country.charAt(1)) == code));
        fill(
                byDevice,
                (campaign, code) -> campaign.devices().isEmpty()
                        || campaign.devices().stream().anyMatch(device -> device.code() == code));
        fill(
                byHour,
                (campaign, hour) ->
                        campaign.hours().isEmpty() || campaign.hours().contains(hour));
        withoutKeywords.runOptimize();
        byKeyword.values().forEach(RoaringBitmap::runOptimize);

        for (AdRequest request : requests) {
            if (countWithBits(request) != countWithRoaring(request)) {
                throw new IllegalStateException("the two do not find the same campaigns");
            }
        }
    }

    private interface Accepts {
        boolean test(CampaignMessage campaign, int value);
    }

    private void fill(RoaringBitmap[] bitmaps, Accepts accepts) {
        for (int value = 0; value < bitmaps.length; value++) {
            int wanted = value;
            IntPredicate fits = place -> accepts.test(index.campaign(place).message(), wanted);
            bitmaps[value] = new RoaringBitmap();
            for (int place = 0; place < index.size(); place++) {
                if (fits.test(place)) {
                    bitmaps[value].add(place);
                }
            }
            bitmaps[value].runOptimize();
        }
    }

    @Benchmark
    public int bitsAndLists() {
        return countWithBits(requests[next++ & (Market.REQUESTS - 1)]);
    }

    @Benchmark
    public int roaringBitmaps() {
        return countWithRoaring(requests[next++ & (Market.REQUESTS - 1)]);
    }

    private int countWithBits(AdRequest request) {
        matches.begin(request);
        int count = 0;
        while (matches.next()) {
            count += Long.bitCount(matches.bits());
        }
        return count;
    }

    private int countWithRoaring(AdRequest request) {
        RoaringBitmap accepting = FastAggregation.and(
                byCountry[request.country()], byDevice[request.device().code()], byHour[request.hourOfDay()]);
        RoaringBitmap fitting = RoaringBitmap.and(accepting, withoutKeywords);
        for (int i = 0; i < request.keywordCount(); i++) {
            RoaringBitmap list = byKeyword.get(request.keyword(i));
            if (list != null) {
                fitting.or(RoaringBitmap.and(list, accepting));
            }
        }
        return fitting.getCardinality();
    }
}
