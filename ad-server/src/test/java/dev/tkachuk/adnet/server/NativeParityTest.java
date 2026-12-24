package dev.tkachuk.adnet.server;

import static dev.tkachuk.adnet.server.Samples.NOW;
import static dev.tkachuk.adnet.server.Samples.UNIT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.assertj.core.api.Assumptions.assumeThat;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Keywords;
import dev.tkachuk.adnet.engine.AdRequest;
import dev.tkachuk.adnet.engine.Auction;
import dev.tkachuk.adnet.engine.Campaign;
import dev.tkachuk.adnet.engine.ClickModel;
import dev.tkachuk.adnet.engine.CountTable;
import dev.tkachuk.adnet.engine.CountTable.WhenFull;
import dev.tkachuk.adnet.engine.JavaClickModel;
import dev.tkachuk.adnet.engine.ModelWeights;
import dev.tkachuk.adnet.engine.TargetingIndex;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The click model exists twice, in Java and in C++, and the trainer has a third copy of how features are numbered. This
 * holds auctions with both and compares them. It needs {@code native/} to be built. {@code make check} does that and sets
 * {@code adscore.required}, so there the test cannot be skipped.
 */
class NativeParityTest {

    private static final Path LIBRARY = Path.of("../native/build/release/libadscore.so");

    private static final long MIDNIGHT = NOW - 10 * 3_600_000;
    private static final List<String> WORDS = List.of("shoes", "coffee", "travel", "java");
    private static final List<Device> DEVICES = List.of(Device.values());

    private final CountTable noViews = new CountTable(8, 1, WhenFull.FORGET_ANOTHER);

    @ParameterizedTest
    @ValueSource(ints = {1, 7, 8, 9, 63, 64, 65, 500})
    void bothLanguagesHoldTheSameAuctions(int campaignCount) {
        Random random = new Random(campaignCount);
        ModelWeights weights = weights(Samples.modelFile(12, 0.3f, 1, campaignCount));
        List<Campaign> campaigns = IntStream.rangeClosed(1, campaignCount)
                .mapToObj(id -> campaign(id * 7919, random))
                .toList();
        ClickModel cpp = library().modelOf(weights);
        assertThat(cpp.description()).startsWith("C++ with ");
        TargetingIndex inJava = new TargetingIndex(campaigns, new JavaClickModel(weights));
        TargetingIndex inCpp = new TargetingIndex(campaigns, cpp);
        Auction javaAuction = new Auction(noViews, 1);
        Auction cppAuction = new Auction(noViews, 1);

        for (int i = 0; i < 2_000; i++) {
            long now = MIDNIGHT + random.nextInt(24 * 3_600_000);
            AdRequest request = new AdRequest().reset(1 + random.nextInt(500), DEVICES.get(random.nextInt(3)), 1, now);
            request.setCountry((byte) ('A' + random.nextInt(26)), (byte) ('A' + random.nextInt(26)));
            request.addKeyword(Keywords.hash(WORDS.get(random.nextInt(WORDS.size()))));
            Auction.Outcome expected = javaAuction.run(inJava, request);
            Auction.Outcome actual = cppAuction.run(inCpp, request);
            assertThat(actual).isNotNull();
            assertThat(actual.winner().id()).isEqualTo(expected.winner().id());
            assertThat(actual.keywordHash()).isEqualTo(expected.keywordHash());
            assertThat((double) actual.clickChance() / expected.clickChance()).isEqualTo(1, within(1e-6));
            assertThat((double) actual.priceMicros() / expected.priceMicros()).isEqualTo(1, within(1e-5));
        }
    }

    @Test
    void worksWithTheModelThatKnowsNothing() {
        ClickModel model = library().modelOf(ModelWeights.untrained(0.02));
        TargetingIndex index = new TargetingIndex(List.of(campaign(1, new Random(1))), model);
        Auction.Outcome outcome = new Auction(noViews, 1).run(index, new AdRequest().reset(1, Device.DESKTOP, 1, NOW));
        assertThat((double) outcome.clickChance()).isEqualTo(0.02, within(1e-8));
    }

    @Test
    void refusesALibraryThatIsNotThisOne() {
        assertThatThrownBy(() -> NativeScorer.load(Path.of("/no/such/library.so")))
                .isInstanceOf(IllegalArgumentException.class);
        assumeThat(Path.of("/lib/x86_64-linux-gnu/libm.so.6")).exists();
        assertThatThrownBy(() -> NativeScorer.load(Path.of("/lib/x86_64-linux-gnu/libm.so.6")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("adscore_version");
    }

    private static NativeScorer library() {
        if (!Boolean.getBoolean("adscore.required")) {
            assumeThat(LIBRARY).as("build native/ to run this test").exists();
        }
        assertThat(Files.exists(LIBRARY)).as("%s, built in native/", LIBRARY).isTrue();
        return NativeScorer.load(LIBRARY.toAbsolutePath());
    }

    private static ModelWeights weights(byte[] file) {
        return ModelWeights.read(Arena.ofAuto().allocate(file.length, 64).copyFrom(MemorySegment.ofArray(file)));
    }

    private static Campaign campaign(int id, Random random) {
        Set<String> keywords = id % 3 == 0 ? Set.of(WORDS.get(random.nextInt(WORDS.size()))) : Set.of();
        CampaignMessage message = Samples.message(id, 1, UNIT / 2 + random.nextInt(500_000), keywords);
        // At least one campaign has to fit every request.
        return Samples.ad(id == 7919 ? Samples.message(id, UNIT) : message, 1_000 * UNIT)
                .campaign();
    }
}
