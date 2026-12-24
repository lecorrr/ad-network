package dev.tkachuk.adnet.campaigns;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Keywords;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * What an advertiser decides about a campaign. Terms that break a rule cannot be made. The rules that the ad servers rely
 * on are those of {@link CampaignMessage}; here are the others.
 *
 * @param name for the advertiser only, and different for each of their campaigns
 * @param dailyBudgetMicros the most that all clicks of one day may cost, in UTC
 * @param keywords in any form; they are kept as {@link Keywords#normalize} gives them
 */
record CampaignTerms(
        String name,
        boolean active,
        long bidMicros,
        long dailyBudgetMicros,
        Set<String> countries,
        Set<Device> devices,
        Set<String> keywords,
        Set<Integer> hours,
        int viewsPerUserAndDay,
        String title,
        String text,
        String landingUrl) {

    static final int MAX_NAME_LENGTH = 100;

    /** 140 million units of the currency. An ad server keeps a campaign's money of the day in 47 bits. */
    static final long MAX_DAILY_BUDGET_MICROS = 140_000_000_000_000L;

    static final int MAX_KEYWORDS = 1_000;
    static final int MAX_KEYWORD_LENGTH = 80;

    CampaignTerms {
        require(
                isGiven(name) && name.length() <= MAX_NAME_LENGTH,
                "a name has 1 to " + MAX_NAME_LENGTH + " characters");
        require(isGiven(title), "a title is missing");
        require(isGiven(text), "a text is missing");
        require(isGiven(landingUrl), "a landing page is missing");
        countries = orEmpty(countries);
        devices = orEmpty(devices);
        hours = orEmpty(hours);
        keywords = orEmpty(keywords).stream().map(Keywords::normalize).collect(Collectors.toUnmodifiableSet());
        require(keywords.size() <= MAX_KEYWORDS, "a campaign has at most " + MAX_KEYWORDS + " keywords");
        require(
                keywords.stream().allMatch(keyword -> keyword.length() <= MAX_KEYWORD_LENGTH),
                "a keyword has at most " + MAX_KEYWORD_LENGTH + " characters");
        CampaignMessage checked = new CampaignMessage(
                1,
                1,
                1,
                active,
                bidMicros,
                countries,
                devices,
                keywords,
                hours,
                viewsPerUserAndDay,
                title,
                text,
                landingUrl);
        require(
                dailyBudgetMicros >= checked.bidMicros() && dailyBudgetMicros <= MAX_DAILY_BUDGET_MICROS,
                "a daily budget pays at least one click and is at most " + MAX_DAILY_BUDGET_MICROS);
    }

    CampaignMessage toMessage(int id, int advertiserId, long version) {
        return new CampaignMessage(
                id,
                advertiserId,
                version,
                active,
                bidMicros,
                countries,
                devices,
                keywords,
                hours,
                viewsPerUserAndDay,
                title,
                text,
                landingUrl);
    }

    /** A field that the JSON does not have arrives as null, whatever its type says. */
    private static boolean isGiven(@Nullable String value) {
        return value != null && !value.isBlank();
    }

    private static <T> Set<T> orEmpty(@Nullable Set<T> values) {
        return values == null ? Set.of() : Set.copyOf(values);
    }

    private static void require(boolean condition, String rule) {
        if (!condition) {
            throw new IllegalArgumentException(rule);
        }
    }
}
