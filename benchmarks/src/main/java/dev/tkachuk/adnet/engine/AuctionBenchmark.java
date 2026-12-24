package dev.tkachuk.adnet.engine;

import dev.tkachuk.adnet.engine.CountTable.WhenFull;
import dev.tkachuk.adnet.server.Scorers;
import java.util.List;
import java.util.concurrent.TimeUnit;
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
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

/** What it brings to stop the search early, and to score in C++. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 2, jvmArgsAppend = "--enable-native-access=ALL-UNNAMED")
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
public class AuctionBenchmark {

    /** What an ad server has by default. */
    private static final int REMEMBERED_VIEWS = 4_000_000;

    @Param({"1000", "10000", "100000"})
    public int campaigns;

    @Param({"true", "false"})
    public boolean stopsEarly;

    @Param({"JAVA", "CPP"})
    public Scorers scorer;

    private final CountTable views = new CountTable(REMEMBERED_VIEWS, 1, WhenFull.FORGET_ANOTHER);
    private final Auction auction = new Auction(views, 1);
    private TargetingIndex index;
    private AdRequest[] requests;
    private int next;
    private long auctions;

    @Setup
    public void prepare() {
        Market market = new Market();
        List<Campaign> all = market.campaigns(campaigns);
        requests = market.requests();
        index = new TargetingIndex(all, scorer.modelOf(market.model(stopsEarly)));
    }

    @Benchmark
    public Auction.Outcome auction() {
        auctions++;
        return auction.run(index, requests[next++ & (Market.REQUESTS - 1)]);
    }

    @TearDown
    public void sayHowManyWereScored() {
        System.out.printf("%n# %.0f campaigns scored per auction%n", (double) auction.scoredCampaigns() / auctions);
    }
}
