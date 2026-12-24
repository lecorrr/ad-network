package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.engine.TargetingIndex;
import java.util.Collection;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * All campaigns as they are at one moment. A change makes a new catalog, and a loop looks up the newest one once per
 * request, so within a request nothing changes.
 *
 * @param index the campaigns that are active
 * @param ads all campaigns by number, the paused ones too: a click on an ad that is still on a page has to lead somewhere
 */
record Catalog(TargetingIndex index, Map<Integer, Ad> ads) {

    @Nullable Ad ad(int campaignId) {
        return ads.get(campaignId);
    }

    Collection<Ad> all() {
        return ads.values();
    }
}
