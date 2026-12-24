package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.engine.ClickModel;
import dev.tkachuk.adnet.engine.ModelWeights;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.ref.Reference;
import java.nio.file.Path;

/**
 * The C++ library that scores ads, called without JNI. {@code native/include/adscore/adscore.h} is the other side of this
 * class: whoever changes one has to change both and the version number.
 */
final class NativeScorer {

    private static final int VERSION = 1;

    /** {@code struct adscore_request} */
    private static final StructLayout REQUEST = MemoryLayout.structLayout(
            ValueLayout.ADDRESS.withName("campaign_weights"),
            ValueLayout.ADDRESS.withName("pair_weights"),
            ValueLayout.JAVA_INT.withName("campaign_mask"),
            ValueLayout.JAVA_INT.withName("pair_mask"),
            ValueLayout.JAVA_FLOAT.withName("shared_logit"),
            ValueLayout.JAVA_INT.withName("slot_key"),
            ValueLayout.JAVA_INT.withName("country_key"),
            ValueLayout.JAVA_INT.withName("device_key"));

    private static final long SHARED_LOGIT = offsetOf("shared_logit");
    private static final long SLOT_KEY = offsetOf("slot_key");
    private static final long COUNTRY_KEY = offsetOf("country_key");
    private static final long DEVICE_KEY = offsetOf("device_key");

    private final MethodHandle score;
    private final String level;

    private NativeScorer(MethodHandle score, String level) {
        this.score = score;
        this.level = level;
    }

    /**
     * Loads the library. It stays loaded until the program ends.
     *
     * @throws IllegalArgumentException if there is no such library or it is not the version this class knows
     */
    @SuppressWarnings("restricted") // Calling foreign code can break the JVM. That is what this class is for.
    static NativeScorer load(Path library) {
        Linker linker = Linker.nativeLinker();
        SymbolLookup symbols = SymbolLookup.libraryLookup(library, Arena.global());
        MethodHandle version =
                linker.downcallHandle(symbol(symbols, "adscore_version"), FunctionDescriptor.of(ValueLayout.JAVA_INT));
        MethodHandle level =
                linker.downcallHandle(symbol(symbols, "adscore_level"), FunctionDescriptor.of(ValueLayout.ADDRESS));
        // "critical": the call is too short to leave the Java state for, and it may read arrays where they lie in the
        // heap.
        MethodHandle score = linker.downcallHandle(
                symbol(symbols, "adscore_score"),
                FunctionDescriptor.ofVoid(
                        ValueLayout.ADDRESS,
                        ValueLayout.ADDRESS,
                        ValueLayout.ADDRESS,
                        ValueLayout.JAVA_INT,
                        ValueLayout.ADDRESS),
                Linker.Option.critical(true));
        try {
            int found = (int) version.invokeExact();
            if (found != VERSION) {
                throw new IllegalArgumentException(library + " has version " + found + ", needed is " + VERSION);
            }
            MemorySegment name = (MemorySegment) level.invokeExact();
            return new NativeScorer(score, name.reinterpret(32).getString(0));
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("a C function threw an exception", e);
        }
    }

    private static MemorySegment symbol(SymbolLookup symbols, String name) {
        return symbols.find(name).orElseThrow(() -> new IllegalArgumentException("the library has no " + name));
    }

    private static long offsetOf(String field) {
        return REQUEST.byteOffset(PathElement.groupElement(field));
    }

    ClickModel modelOf(ModelWeights weights) {
        return new NativeClickModel(weights);
    }

    private final class NativeClickModel implements ClickModel {

        private final ModelWeights weights;

        NativeClickModel(ModelWeights weights) {
            this.weights = weights;
        }

        @Override
        public ModelWeights weights() {
            return weights;
        }

        @Override
        public String description() {
            return "C++ with " + level;
        }

        @Override
        public Scorer newScorer() {
            return new NativeRequestScorer(weights);
        }
    }

    private final class NativeRequestScorer extends ClickModel.Scorer {

        private final MemorySegment campaignWeights;
        private final MemorySegment pairWeights;
        private final MemorySegment request = Arena.ofAuto().allocate(REQUEST);

        NativeRequestScorer(ModelWeights weights) {
            super(weights);
            this.campaignWeights = weights.campaignWeights();
            this.pairWeights = weights.pairWeights();
            request.set(ValueLayout.ADDRESS, offsetOf("campaign_weights"), campaignWeights);
            request.set(ValueLayout.ADDRESS, offsetOf("pair_weights"), pairWeights);
            request.set(ValueLayout.JAVA_INT, offsetOf("campaign_mask"), maskOf(campaignWeights));
            request.set(ValueLayout.JAVA_INT, offsetOf("pair_mask"), maskOf(pairWeights));
        }

        /** The number of weights is a power of two. */
        private static int maskOf(MemorySegment table) {
            return (int) (table.byteSize() / Float.BYTES) - 1;
        }

        @Override
        protected void score(
                float sharedLogit,
                int slotKey,
                int countryKey,
                int deviceKey,
                int[] campaigns,
                int[] keywordKeys,
                int count,
                float[] chances) {
            // C++ does not check whether it reads beyond the end of an array.
            if (count < 0 || count > campaigns.length || count > keywordKeys.length || count > chances.length) {
                throw new IndexOutOfBoundsException(count);
            }
            request.set(ValueLayout.JAVA_FLOAT, SHARED_LOGIT, sharedLogit);
            request.set(ValueLayout.JAVA_INT, SLOT_KEY, slotKey);
            request.set(ValueLayout.JAVA_INT, COUNTRY_KEY, countryKey);
            request.set(ValueLayout.JAVA_INT, DEVICE_KEY, deviceKey);
            try {
                score.invokeExact(
                        request,
                        MemorySegment.ofArray(campaigns),
                        MemorySegment.ofArray(keywordKeys),
                        count,
                        MemorySegment.ofArray(chances));
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable e) {
                throw new IllegalStateException("a C function threw an exception", e);
            } finally {
                // The struct holds bare addresses. Without this, the memory behind them could be freed during the call.
                Reference.reachabilityFence(campaignWeights);
                Reference.reachabilityFence(pairWeights);
            }
        }
    }
}
