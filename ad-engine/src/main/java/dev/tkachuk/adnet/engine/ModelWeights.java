package dev.tkachuk.adnet.engine;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.zip.CRC32C;

/**
 * What {@code adtrain} has learned, as it lies in the model file: a header of 64 bytes, then three tables of floats.
 *
 * <pre>
 *  0  "ADCM"                      24  the largest weight in the table of pairs
 *  4  version of the format, 1    28  not used, 0
 *  8  bits of the shared table    32  number of the model, the time of the last view it has seen
 * 12  bits of the campaign table  40  number of views it has learned from
 * 16  bits of the table of pairs  48  not used, 0
 * 20  the bias                    60  CRC-32C of the file without these four bytes
 * </pre>
 *
 * <p>The logit of a click is the bias, plus one weight for each of slot, country, device and hour, plus one for the
 * campaign, plus one for the campaign together with each of slot, country, device and keyword.
 *
 * @param pairLimit no weight of the last table is further from 0 than this. The search in {@link Auction} relies on it,
 *     so it is checked for every weight when a model is loaded
 */
public record ModelWeights(
        int sharedBits,
        int campaignBits,
        int pairBits,
        float bias,
        float pairLimit,
        long number,
        long views,
        MemorySegment weights) {

    static final int HEADER_BYTES = 64;
    static final int CHECKSUM = 60;
    static final int PAIRS_PER_CAMPAIGN = 4;

    private static final int MAGIC = 0x4D434441; // "ADCM"
    private static final int VERSION = 1;
    private static final int MAX_BITS = 26;

    static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT.withOrder(ByteOrder.LITTLE_ENDIAN);
    static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG.withOrder(ByteOrder.LITTLE_ENDIAN);
    static final ValueLayout.OfFloat FLOAT = ValueLayout.JAVA_FLOAT.withOrder(ByteOrder.LITTLE_ENDIAN);

    /**
     * A model that knows nothing but how often ads are clicked at all. Every campaign gets the same chance, and the
     * highest bid wins, until there are clicks to learn from.
     */
    public static ModelWeights untrained(double clickRate) {
        if (!(clickRate > 0 && clickRate < 1)) {
            throw new IllegalArgumentException("a click rate lies between 0 and 1, not at " + clickRate);
        }
        float bias = (float) Math.log(clickRate / (1 - clickRate));
        return new ModelWeights(0, 0, 0, bias, 0, 0, 0, Arena.ofAuto().allocate(3 * Float.BYTES, 64));
    }

    /**
     * Reads a model file.
     *
     * @param file the whole file; it stays in use, so it must live as long as the model
     * @throws IllegalArgumentException if the file is damaged, cut or of another kind
     */
    public static ModelWeights read(MemorySegment file) {
        require(file.byteSize() >= HEADER_BYTES, "a file of " + file.byteSize() + " bytes has no header");
        require(file.get(INT, 0) == MAGIC, "this is not a model file");
        require(file.get(INT, 4) == VERSION, "a model of format " + file.get(INT, 4) + ", known is " + VERSION);
        int sharedBits = file.get(INT, 8);
        int campaignBits = file.get(INT, 12);
        int pairBits = file.get(INT, 16);
        for (int bits : new int[] {sharedBits, campaignBits, pairBits}) {
            require(bits >= 0 && bits <= MAX_BITS, "a table of 2^" + bits + " weights");
        }
        long count = (1L << sharedBits) + (1L << campaignBits) + (1L << pairBits);
        MemorySegment weights = file.asSlice(HEADER_BYTES);
        require(
                weights.byteSize() == count * Float.BYTES,
                "the header promises " + count + " weights, the file has room for " + weights.byteSize() / Float.BYTES);

        CRC32C crc = new CRC32C();
        crc.update(file.asSlice(0, CHECKSUM).asByteBuffer());
        crc.update(weights.asByteBuffer());
        require((int) crc.getValue() == file.get(INT, CHECKSUM), "the checksum is wrong, the file is damaged");

        ModelWeights model = new ModelWeights(
                sharedBits,
                campaignBits,
                pairBits,
                file.get(FLOAT, 20),
                file.get(FLOAT, 24),
                file.get(LONG, 32),
                file.get(LONG, 40),
                weights);
        model.checkValues(count);
        return model;
    }

    private void checkValues(long count) {
        require(Float.isFinite(bias), "the bias is " + bias);
        require(pairLimit >= 0 && pairLimit <= 10, "the largest weight of a pair is given as " + pairLimit);
        long firstPair = pairOffset();
        for (long i = 0; i < count; i++) {
            float weight = weights.get(FLOAT, i * Float.BYTES);
            require(Float.isFinite(weight), "weight " + i + " is " + weight);
            require(
                    i < firstPair || Math.abs(weight) <= pairLimit,
                    "weight " + i + " is " + weight + ", beyond the limit of " + pairLimit);
        }
    }

    private static void require(boolean condition, String problem) {
        if (!condition) {
            throw new IllegalArgumentException(problem);
        }
    }

    /** The table with one weight for each campaign, for a scorer that is not written in Java. */
    public MemorySegment campaignWeights() {
        return weights.asSlice(campaignOffset() * Float.BYTES, (1L << campaignBits) * Float.BYTES);
    }

    /** The table of campaigns together with something else. */
    public MemorySegment pairWeights() {
        return weights.asSlice(pairOffset() * Float.BYTES, (1L << pairBits) * Float.BYTES);
    }

    long campaignOffset() {
        return 1L << sharedBits;
    }

    long pairOffset() {
        return (1L << sharedBits) + (1L << campaignBits);
    }

    private float weight(long index) {
        return weights.get(FLOAT, index * Float.BYTES);
    }

    float shared(int key) {
        return weight(key & ((1 << sharedBits) - 1));
    }

    /** What the model knows about a campaign alone. */
    float campaign(int campaignId) {
        return weight(campaignOffset() + (Features.mix(campaignId) & ((1 << campaignBits) - 1)));
    }

    float pair(int campaignId, int key) {
        return weight(pairOffset() + (Features.cross(campaignId, key) & ((1 << pairBits) - 1)));
    }

    /** How much all pairs together can add to a campaign's logit, whatever the request is. */
    float mostFromPairs() {
        return PAIRS_PER_CAMPAIGN * pairLimit;
    }
}
