package dev.tkachuk.adnet.contracts;

/**
 * One view or click, as it is read back. See {@link EventLayout} for how it travels.
 *
 * @param impressionId the ad this is about; a click has the id of the view it came from
 * @param userHash the visitor, as a number that says nothing else about them
 * @param keywordHash the keyword that brought the ad here, {@link Keywords#NONE} if none did
 * @param priceMicros what the advertiser pays; 0 for a view and for a click that is not charged
 * @param slot the place on the publisher's page
 * @param clickChance what the model expected when the ad was chosen
 */
public record Event(
        Kind kind,
        ClickVerdict verdict,
        long timeMillis,
        long impressionId,
        int campaignId,
        long userHash,
        long keywordHash,
        long priceMicros,
        int slot,
        float clickChance,
        String country,
        Device device) {

    /** What happened. */
    public enum Kind {
        VIEW(1),
        CLICK(2);

        private final int code;

        Kind(int code) {
            this.code = code;
        }

        public int code() {
            return code;
        }
    }
}
