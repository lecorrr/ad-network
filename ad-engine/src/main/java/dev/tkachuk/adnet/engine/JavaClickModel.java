package dev.tkachuk.adnet.engine;

/** The click model in plain Java: what the C++ library is measured against, and what runs where it is missing. */
public final class JavaClickModel implements ClickModel {

    private final ModelWeights weights;

    public JavaClickModel(ModelWeights weights) {
        this.weights = weights;
    }

    @Override
    public ModelWeights weights() {
        return weights;
    }

    @Override
    public String description() {
        return "Java";
    }

    @Override
    public Scorer newScorer() {
        return new Scorer(weights) {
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
                for (int i = 0; i < count; i++) {
                    int campaign = campaigns[i];
                    float logit = sharedLogit
                            + weights.campaign(campaign)
                            + weights.pair(campaign, slotKey)
                            + weights.pair(campaign, countryKey)
                            + weights.pair(campaign, deviceKey)
                            + weights.pair(campaign, keywordKeys[i]);
                    chances[i] = (float) (1 / (1 + Math.exp(-logit)));
                }
            }
        };
    }
}
