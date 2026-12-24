package dev.tkachuk.adnet.contracts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.HashSet;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CampaignMessageTest {

    private static final String PAGE = "https://shop.example/tea?from=ad";

    @Test
    void takesACampaignThatKeepsTheRules() {
        CampaignMessage campaign = campaign(1, 1, Set.of("UA", "ZZ"), Set.of("green tea"), Set.of(0, 23), 250, PAGE);

        assertThat(campaign.countries()).containsExactlyInAnyOrder("UA", "ZZ");
        assertThat(campaign.hours()).containsExactlyInAnyOrder(0, 23);
    }

    @Test
    void doesNotChangeWhenTheSetsItWasMadeFromDo() {
        Set<String> countries = new HashSet<>(Set.of("UA"));
        CampaignMessage campaign = campaign(1, 1, countries, Set.of(), Set.of(), 0, PAGE);
        countries.add("PL");

        assertThat(campaign.countries()).containsExactly("UA");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void refusesAnIdThatIsNotAboveZero(int id) {
        refuses("above 0, not " + id, () -> campaign(id, 1, Set.of(), Set.of(), Set.of(), 0, PAGE));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -5})
    void refusesABidThatIsNotAboveZero(long bid) {
        refuses("above 0, not " + bid, () -> campaign(1, bid, Set.of(), Set.of(), Set.of(), 0, PAGE));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 251})
    void refusesALimitOfViewsThatCannotBeCounted(int views) {
        refuses("0 to 250, not " + views, () -> campaign(1, 1, Set.of(), Set.of(), Set.of(), views, PAGE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "U", "ua", "UKR", "U1"})
    void refusesACountryThatIsNotTwoCapitalLetters(String country) {
        refuses("two capital letters", () -> campaign(1, 1, Set.of(country), Set.of(), Set.of(), 0, PAGE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "Tea", "green  tea", " tea"})
    void refusesAKeywordThatIsNotInItsNormalForm(String keyword) {
        refuses("normal form", () -> campaign(1, 1, Set.of(), Set.of(keyword), Set.of(), 0, PAGE));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 24})
    void refusesAnHourThatTheDayDoesNotHave(int hour) {
        refuses("0 to 23, not " + hour, () -> campaign(1, 1, Set.of(), Set.of(), Set.of(hour), 0, PAGE));
    }

    /** The last two would add a line of their own to the headers of an answer. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "https://",
                "shop.example",
                "javascript:alert(1)",
                "ftp://shop.example/",
                "https://shop.example/a b",
                "https://shop.example/чай",
                "https://shop.example/\r\nSet-Cookie: a=b",
                "https://shop.example/\n"
            })
    void refusesALandingPageThatIsNoWebAddress(String url) {
        refuses("http address", () -> campaign(1, 1, Set.of(), Set.of(), Set.of(), 0, url));
        refuses("http address", () -> campaign(1, 1, Set.of(), Set.of(), Set.of(), 0, PAGE + "a".repeat(1_000)));
    }

    @Test
    void refusesATitleOrTextThatIsEmptyOrTooLong() {
        withWords("t".repeat(60), "x".repeat(200));
        refuses("a title has 1 to 60 characters, not 0", () -> withWords("", "x"));
        refuses("a title has 1 to 60 characters, not 1", () -> withWords(" ", "x"));
        refuses("a title has 1 to 60 characters, not 61", () -> withWords("t".repeat(61), "x"));
        refuses("a text has 1 to 200 characters, not 0", () -> withWords("t", ""));
        refuses("a text has 1 to 200 characters, not 201", () -> withWords("t", "x".repeat(201)));
    }

    private static CampaignMessage withWords(String title, String text) {
        return new CampaignMessage(1, 1, 1, true, 1, Set.of(), Set.of(), Set.of(), Set.of(), 0, title, text, PAGE);
    }

    private static void refuses(String rule, ThrowingCallable campaign) {
        assertThatIllegalArgumentException().isThrownBy(campaign).withMessageContaining(rule);
    }

    private static CampaignMessage campaign(
            int id, long bid, Set<String> countries, Set<String> keywords, Set<Integer> hours, int views, String page) {
        return new CampaignMessage(id, 1, 1, true, bid, countries, Set.of(), keywords, hours, views, "t", "x", page);
    }
}
