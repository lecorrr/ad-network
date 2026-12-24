package dev.tkachuk.adnet.server;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.engine.Campaign;
import dev.tkachuk.adnet.http.HttpHeader;
import java.nio.ByteBuffer;
import tools.jackson.databind.json.JsonMapper;

/** A campaign with what the answers need of it, made once and not again for every request. */
final class Ad {

    private static final JsonMapper JSON = JsonMapper.shared();

    private final Campaign campaign;
    private final byte[] json;
    private final HttpHeader location;

    Ad(Campaign campaign) {
        CampaignMessage message = campaign.message();
        this.campaign = campaign;
        this.json = ("{\"campaign\":" + message.id()
                        + ",\"title\":" + JSON.writeValueAsString(message.title())
                        + ",\"text\":" + JSON.writeValueAsString(message.text()))
                .getBytes(UTF_8);
        this.location = HttpHeader.of("Location", message.landingUrl());
    }

    Campaign campaign() {
        return campaign;
    }

    /** Where a click leads. */
    HttpHeader location() {
        return location;
    }

    /** Writes the JSON object of this ad up to its last field that is the same for every request. */
    void writeTo(ByteBuffer out) {
        out.put(json);
    }
}
