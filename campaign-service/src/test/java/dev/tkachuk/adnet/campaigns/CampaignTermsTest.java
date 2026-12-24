package dev.tkachuk.adnet.campaigns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** From the JSON of an advertiser to terms, or to words that say what is wrong with it. */
class CampaignTermsTest {

    private static final JsonMapper JSON = JsonMapper.shared();

    private final ObjectNode json = JSON.valueToTree(Terms.of(250_000, 10_000_000));

    @Test
    void keepsKeywordsInTheirNormalForm() {
        json.putArray("keywords").add(" Running\tShoes ").add("running shoes").add("КРОСІВКИ");
        assertThat(read().keywords()).containsExactlyInAnyOrder("running shoes", "кросівки");
    }

    @Test
    void aListThatIsLeftOutMeansNoLimit() {
        json.remove(Set.of("countries", "devices", "keywords", "hours"));
        CampaignTerms terms = read();
        assertThat(terms.countries()).isEmpty();
        assertThat(terms.devices()).isEmpty();
        assertThat(terms.keywords()).isEmpty();
        assertThat(terms.hours()).isEmpty();
    }

    @Test
    void becomesAMessageWithEverythingTheAdServersNeed() {
        CampaignTerms terms = read();
        assertThat(terms.toMessage(5, 7, 9))
                .isEqualTo(new CampaignMessage(
                        5,
                        7,
                        9,
                        true,
                        250_000,
                        terms.countries(),
                        terms.devices(),
                        terms.keywords(),
                        terms.hours(),
                        3,
                        "Shoes",
                        "Light ones",
                        "https://shop.example/shoes?from=ad"));
    }

    @ParameterizedTest
    @CsvSource({
        "name, '', a name has",
        "title, ' ', a title is missing",
        "text, '', a text is missing",
        "landingUrl, javascript:alert(1), a landing page is an http address",
    })
    void saysWhichTextIsWrong(String field, String value, String words) {
        json.put(field, value);
        assertRefused(words);
    }

    @ParameterizedTest
    @CsvSource({"name, a name has", "title, a title is", "text, a text is", "landingUrl, a landing page is"})
    void saysWhichTextIsMissing(String field, String words) {
        json.remove(field);
        assertRefused(words);
    }

    @ParameterizedTest
    @CsvSource({
        "bidMicros, 0, a bid is above 0",
        "dailyBudgetMicros, 249999, a daily budget pays at least one click",
        "dailyBudgetMicros, 140000000000001, a daily budget pays at least one click",
        "viewsPerUserAndDay, 251, the limit of views",
    })
    void saysWhichNumberIsWrong(String field, long value, String words) {
        json.put(field, value);
        assertRefused(words);
    }

    @Test
    void takesTheLimits() {
        json.put("dailyBudgetMicros", 250_000);
        assertThat(read().dailyBudgetMicros()).isEqualTo(250_000);
        json.put("dailyBudgetMicros", CampaignTerms.MAX_DAILY_BUDGET_MICROS);
        json.put("name", "n".repeat(CampaignTerms.MAX_NAME_LENGTH));
        json.set("keywords", JSON.valueToTree(keywords(CampaignTerms.MAX_KEYWORDS)));
        assertThat(read().keywords()).hasSize(CampaignTerms.MAX_KEYWORDS);
    }

    @Test
    void refusesTooMuch() {
        json.set("keywords", JSON.valueToTree(keywords(CampaignTerms.MAX_KEYWORDS + 1)));
        assertRefused("at most 1000 keywords");
        json.putArray("keywords").add("k".repeat(CampaignTerms.MAX_KEYWORD_LENGTH + 1));
        assertRefused("a keyword has at most 80");
        json.putArray("keywords");
        json.put("name", "n".repeat(CampaignTerms.MAX_NAME_LENGTH + 1));
        assertRefused("a name has 1 to 100");
    }

    private static Set<String> keywords(int count) {
        return IntStream.range(0, count).mapToObj(i -> "keyword " + i).collect(Collectors.toSet());
    }

    private CampaignTerms read() {
        return JSON.treeToValue(json, CampaignTerms.class);
    }

    private void assertRefused(String words) {
        assertThatThrownBy(this::read)
                .rootCause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(words);
    }
}
