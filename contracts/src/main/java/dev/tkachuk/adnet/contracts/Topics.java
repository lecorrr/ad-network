package dev.tkachuk.adnet.contracts;

/** The Kafka topics. */
public final class Topics {

    /**
     * Every campaign as {@link CampaignMessage} in JSON, keyed by its id. The topic is compacted: it always holds the
     * last state of each campaign, so a server that starts reads it from the beginning and knows them all.
     */
    public static final String CAMPAIGNS = "adnet.campaigns";

    /** Views and clicks in blocks, see {@link EventBlock}. */
    public static final String EVENTS = "adnet.events";

    private Topics() {}
}
