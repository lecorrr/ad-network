package dev.tkachuk.adnet.engine;

import dev.tkachuk.adnet.contracts.CampaignMessage;

/**
 * A campaign that takes part in auctions.
 *
 * @param budget lives longer than an index: when a campaign changes, the new one goes on with the same money
 */
public record Campaign(CampaignMessage message, Budget budget) {

    public int id() {
        return message.id();
    }

    long bidMicros() {
        return message.bidMicros();
    }

    int viewsPerUserAndDay() {
        return message.viewsPerUserAndDay();
    }
}
