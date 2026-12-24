package dev.tkachuk.adnet.engine;

/** Says how likely a visitor is to click an ad. Safe to use from many threads; a {@link Scorer} is not. */
public interface ClickModel {

    ModelWeights weights();

    /** A scorer for one thread. */
    Scorer newScorer();

    /** What this is, for the log. */
    String description();

    /** Scores the campaigns of one request after another. Keeps what the campaigns of a request have in common. */
    abstract class Scorer {

        private final ModelWeights weights;
        private float sharedLogit;
        private int slotKey;
        private int countryKey;
        private int deviceKey;

        protected Scorer(ModelWeights weights) {
            this.weights = weights;
        }

        final void begin(AdRequest request) {
            slotKey = Features.key(Features.SLOT, request.slot());
            countryKey = Features.key(Features.COUNTRY, request.country());
            deviceKey = Features.key(Features.DEVICE, request.device().code());
            int hourKey = Features.key(Features.HOUR, request.hourOfDay());
            sharedLogit = weights.bias()
                    + weights.shared(slotKey)
                    + weights.shared(countryKey)
                    + weights.shared(deviceKey)
                    + weights.shared(hourKey);
        }

        /**
         * Fills {@code chances} with the click chance of the first {@code count} campaigns.
         *
         * @param keywordKeys for each campaign the key of the keyword that brought it here
         */
        final void score(int[] campaigns, int[] keywordKeys, int count, float[] chances) {
            score(sharedLogit, slotKey, countryKey, deviceKey, campaigns, keywordKeys, count, chances);
        }

        protected abstract void score(
                float sharedLogit,
                int slotKey,
                int countryKey,
                int deviceKey,
                int[] campaigns,
                int[] keywordKeys,
                int count,
                float[] chances);

        final float sharedLogit() {
            return sharedLogit;
        }
    }
}
