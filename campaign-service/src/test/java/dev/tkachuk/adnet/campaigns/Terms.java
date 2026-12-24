package dev.tkachuk.adnet.campaigns;

import dev.tkachuk.adnet.contracts.Device;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** Terms for tests. Each has a name of its own, since an advertiser cannot use one twice. */
final class Terms {

    static final long UNIT = 1_000_000;

    private static final AtomicInteger NEXT = new AtomicInteger(1);

    private Terms() {}

    static CampaignTerms of(long bidMicros, long dailyBudgetMicros) {
        return new CampaignTerms(
                "campaign " + NEXT.getAndIncrement(),
                true,
                bidMicros,
                dailyBudgetMicros,
                Set.of("UA", "PL"),
                Set.of(Device.MOBILE, Device.TABLET),
                Set.of("Running  Shoes", "кросівки"),
                Set.of(8, 9, 23),
                3,
                "Shoes",
                "Light ones",
                "https://shop.example/shoes?from=ad");
    }

    static CampaignTerms with(CampaignTerms terms, boolean active, long bidMicros, long dailyBudgetMicros) {
        return new CampaignTerms(
                terms.name(),
                active,
                bidMicros,
                dailyBudgetMicros,
                terms.countries(),
                terms.devices(),
                terms.keywords(),
                terms.hours(),
                terms.viewsPerUserAndDay(),
                terms.title(),
                terms.text(),
                terms.landingUrl());
    }
}
