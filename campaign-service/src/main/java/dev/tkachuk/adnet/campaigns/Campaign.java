package dev.tkachuk.adnet.campaigns;

import java.time.Instant;

/**
 * A campaign as its advertiser gets it.
 *
 * @param version grows with every change; a change has to name the version it was made from
 * @param published whether this version is on its way to the ad servers
 */
record Campaign(int id, long version, boolean published, Instant changedAt, CampaignTerms terms) {}
