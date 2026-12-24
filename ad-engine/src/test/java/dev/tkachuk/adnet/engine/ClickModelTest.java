package dev.tkachuk.adnet.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.within;

import dev.tkachuk.adnet.contracts.Device;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Random;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ClickModelTest {

    private static final int BITS = 8;
    private static final int TABLE_BYTES = Float.BYTES << BITS;

    @Test
    void readsWhatTheFileSays() {
        ModelWeights model = ModelWeights.read(Samples.modelFile(BITS, 0.25f, new Random(1)));

        assertThat(model.number()).isEqualTo(77);
        assertThat(model.views()).isEqualTo(1_000_000);
        assertThat(model.bias()).isEqualTo(-3.5f);
        assertThat(model.mostFromPairs()).isEqualTo(1.0f);
    }

    /** What the scorer in C++ gets. */
    @Test
    void handsOutItsTables() {
        MemorySegment file = Samples.modelFile(BITS, 0.25f, new Random(1));
        ModelWeights model = ModelWeights.read(file);
        assertThat(model.campaignWeights().toArray(ValueLayout.JAVA_BYTE))
                .isEqualTo(file.asSlice(64 + TABLE_BYTES, TABLE_BYTES).toArray(ValueLayout.JAVA_BYTE));
        assertThat(model.pairWeights().toArray(ValueLayout.JAVA_BYTE))
                .isEqualTo(file.asSlice(64 + 2 * TABLE_BYTES, TABLE_BYTES).toArray(ValueLayout.JAVA_BYTE));
    }

    /** Adds up the nine weights from their places in the file, without any of the code that is tested here. */
    @Test
    void addsUpTheWeightsOfTheRequestTheCampaignAndTheirPairs() {
        MemorySegment file = Samples.modelFile(BITS, 0.25f, new Random(2));
        AdRequest request = new AdRequest().reset(31, Device.MOBILE, 1, Samples.NOW);
        request.setCountry((byte) 'U', (byte) 'A');
        int campaign = 1234;
        int keyword = Features.key(Features.KEYWORD, 99);
        int slot = Features.key(1, 31);
        int country = Features.key(2, 20 * 26);
        int device = Features.key(3, 1);
        int hour = Features.key(4, 10);
        float logit = -3.5f
                + weight(file, 0, slot)
                + weight(file, 0, country)
                + weight(file, 0, device)
                + weight(file, 0, hour)
                + weight(file, 1, Features.mix(campaign))
                + weight(file, 2, Features.cross(campaign, slot))
                + weight(file, 2, Features.cross(campaign, country))
                + weight(file, 2, Features.cross(campaign, device))
                + weight(file, 2, Features.cross(campaign, keyword));

        assertThat(chance(new JavaClickModel(ModelWeights.read(file)), request, campaign, keyword))
                .isCloseTo((float) (1 / (1 + Math.exp(-logit))), within(1e-6f));
    }

    /** Known answers. native/tests/features_test.cpp has the same ones, so both sides are held to one table. */
    @Test
    void placesFeaturesWhereTheTrainerPlacesThem() {
        assertThat(Features.mix(0)).isZero();
        assertThat(Features.mix(1)).isEqualTo(0x514E28B7);
        assertThat(Features.mix(-1)).isEqualTo(0x81F16F39);
        assertThat(Features.key(Features.SLOT, 31)).isEqualTo(0xAE87B3C3);
        assertThat(Features.keywordKey(0x0123_4567_89AB_CDEFL)).isEqualTo(0xED3349CA);
        assertThat(Features.cross(1234, 0xAE87B3C3)).isEqualTo(0xDA22FAEC);
    }

    @Test
    void givesEveryCampaignTheSameChanceBeforeItHasLearned() {
        ClickModel model = new JavaClickModel(ModelWeights.untrained(0.03));

        assertThat(chance(model, Samples.request(), 1, 0)).isCloseTo(0.03f, within(1e-7f));
        assertThat(chance(model, Samples.request(), 999, 7)).isCloseTo(0.03f, within(1e-7f));
        assertThat(model.weights().mostFromPairs()).isZero();
    }

    @ParameterizedTest
    @ValueSource(doubles = {0, 1, -0.1, Double.NaN})
    void refusesAClickRateThatIsNone(double rate) {
        assertThatIllegalArgumentException().isThrownBy(() -> ModelWeights.untrained(rate));
    }

    static Stream<Arguments> damage() {
        return Stream.of(
                damage("not a model file", file -> file.set(ModelWeights.INT, 0, 1)),
                damage("a model of format 2", file -> file.set(ModelWeights.INT, 4, 2)),
                damage("a table of 2^27", file -> file.set(ModelWeights.INT, 8, 27)),
                damage("a table of 2^-1", file -> file.set(ModelWeights.INT, 16, -1)),
                damage("the header promises", file -> file.set(ModelWeights.INT, 12, BITS - 1)),
                damage("the bias is NaN", file -> file.set(ModelWeights.FLOAT, 20, Float.NaN)),
                damage("the largest weight", file -> file.set(ModelWeights.FLOAT, 24, -1)),
                damage("weight 3 is Infinity", file -> file.set(ModelWeights.FLOAT, 64 + 12, Float.POSITIVE_INFINITY)),
                damage("beyond the limit", file -> file.set(ModelWeights.FLOAT, 64 + 2 * TABLE_BYTES, 0.3f)));
    }

    private static Arguments damage(String problem, Consumer<MemorySegment> change) {
        return Arguments.of(problem, change);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("damage")
    void refusesAModelThatBreaksTheRules(String problem, Consumer<MemorySegment> change) {
        MemorySegment file = Samples.modelFile(BITS, 0.25f, new Random(1));
        change.accept(file);
        Samples.sealed(file);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> ModelWeights.read(file))
                .withMessageContaining(problem);
    }

    /** One byte in each part of the file: the header, each table, the checksum itself. */
    @ParameterizedTest
    @ValueSource(ints = {21, 30, 41, 63, 64, 64 + TABLE_BYTES, 64 + 3 * TABLE_BYTES - 1})
    void noticesASingleWrongByte(int at) {
        MemorySegment file = Samples.modelFile(BITS, 0.25f, new Random(1));
        file.set(ValueLayout.JAVA_BYTE, at, (byte) (file.get(ValueLayout.JAVA_BYTE, at) ^ 1));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> ModelWeights.read(file))
                .withMessageContaining("checksum");
    }

    @Test
    void refusesAFileThatWasCut() {
        MemorySegment file = Samples.modelFile(BITS, 0.25f, new Random(1));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> ModelWeights.read(file.asSlice(0, file.byteSize() - 4)))
                .withMessageContaining("room for");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> ModelWeights.read(Arena.ofAuto().allocate(63)))
                .withMessageContaining("no header");
    }

    private static float weight(MemorySegment file, int table, int hash) {
        return file.get(ModelWeights.FLOAT, 64 + (long) table * TABLE_BYTES + (hash & ((1 << BITS) - 1)) * 4L);
    }

    private static float chance(ClickModel model, AdRequest request, int campaign, int keywordKey) {
        ClickModel.Scorer scorer = model.newScorer();
        scorer.begin(request);
        float[] chances = new float[1];
        scorer.score(new int[] {campaign}, new int[] {keywordKey}, 1, chances);
        return chances[0];
    }
}
