package dev.tkachuk.adnet.contracts;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * A campaign as the ad servers get it. One that breaks the rules below cannot be made, so neither side of the topic has
 * to check again.
 *
 * @param id never used again, also after the campaign has ended
 * @param advertiserId whose campaign it is
 * @param version grows with every change; an older one that arrives late is ignored
 * @param active false when the campaign is paused, ended or deleted
 * @param bidMicros the most a click may cost, in millionths of the currency unit
 * @param countries two capital letters each; empty means everywhere
 * @param devices empty means all
 * @param keywords in the form {@link Keywords#normalize} gives; empty means any page
 * @param hours of the day in UTC, 0 to 23; empty means all day
 * @param viewsPerUserAndDay how often one person may see the ad in a day; 0 means no limit
 * @param landingUrl where a click leads. It ends up in a header of the answer, so it is plain ASCII without spaces
 */
public record CampaignMessage(
        int id,
        int advertiserId,
        long version,
        boolean active,
        long bidMicros,
        Set<String> countries,
        Set<Device> devices,
        Set<String> keywords,
        Set<Integer> hours,
        int viewsPerUserAndDay,
        String title,
        String text,
        String landingUrl) {

    /** The servers count the views of a person in eight bits. */
    public static final int MAX_VIEWS_PER_USER_AND_DAY = 250;

    public static final int MAX_TITLE_LENGTH = 60;
    public static final int MAX_TEXT_LENGTH = 200;
    public static final int MAX_LANDING_URL_LENGTH = 1_000;

    private static final Pattern COUNTRY = Pattern.compile("[A-Z]{2}");
    private static final Pattern WEB_ADDRESS = Pattern.compile("https?://[!-~]+");

    public CampaignMessage {
        countries = Set.copyOf(countries);
        devices = Set.copyOf(devices);
        keywords = Set.copyOf(keywords);
        hours = Set.copyOf(hours);
        require(id > 0, "a campaign has a number above 0, not", id);
        require(bidMicros > 0, "a bid is above 0, not", bidMicros);
        require(
                viewsPerUserAndDay >= 0 && viewsPerUserAndDay <= MAX_VIEWS_PER_USER_AND_DAY,
                "the limit of views is 0 to " + MAX_VIEWS_PER_USER_AND_DAY + ", not",
                viewsPerUserAndDay);
        countries.forEach(country ->
                require(COUNTRY.matcher(country).matches(), "a country is two capital letters, not", country));
        hours.forEach(hour -> require(hour >= 0 && hour <= 23, "an hour is 0 to 23, not", hour));
        keywords.forEach(keyword -> require(
                !keyword.isEmpty() && keyword.equals(Keywords.normalize(keyword)),
                "a keyword is in its normal form, not",
                keyword));
        require(
                WEB_ADDRESS.matcher(landingUrl).matches() && landingUrl.length() <= MAX_LANDING_URL_LENGTH,
                "a landing page is an http address, not",
                landingUrl);
        require(
                !title.isBlank() && title.length() <= MAX_TITLE_LENGTH,
                "a title has 1 to " + MAX_TITLE_LENGTH + " characters, not",
                title.length());
        require(
                !text.isBlank() && text.length() <= MAX_TEXT_LENGTH,
                "a text has 1 to " + MAX_TEXT_LENGTH + " characters, not",
                text.length());
    }

    private static void require(boolean condition, String rule, Object value) {
        if (!condition) {
            throw new IllegalArgumentException(rule + " " + value);
        }
    }
}
