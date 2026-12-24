package dev.tkachuk.adnet.sim;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tkachuk.adnet.sim.Comparison.Line;
import dev.tkachuk.adnet.sim.Comparison.Report;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** A check that cannot fail is worth nothing: here is each thing it has to notice. */
class ComparisonTest {

    private static final long BID = 200_000;
    private static final long BUDGET = 10 * BID;

    private final Tally.Campaign seen = new Tally.Campaign();

    ComparisonTest() {
        seen.views.add(100);
        seen.viewsInDoubt.add(2);
        seen.clicks.add(10);
        seen.clicksInDoubt.add(1);
        seen.freeClicks.add(3);
    }

    private List<String> problems(long views, long clicks, long charged, long cost) {
        return comparison(views, clicks, charged, cost).problems();
    }

    private Comparison comparison(long views, long clicks, long charged, long cost) {
        World.Terms terms = new World.Terms(
                "name", true, BID, BUDGET, Set.of(), Set.of(), Set.of(), Set.of(), 0, "title", "text", "https://a.b");
        return new Comparison(List.of(new Line(5, terms, seen, new Report(views, clicks, charged, cost, 9.5))), 1);
    }

    @Test
    void isContentWhenEverythingAddsUp() {
        assertThat(problems(100, 10, 7, 7 * BID)).isEmpty();
        assertThat(problems(102, 11, 8, 8 * BID))
                .as("the doubtful ones were counted")
                .isEmpty();
    }

    @Test
    void noticesWhatIsMissing() {
        assertThat(problems(99, 10, 7, BID)).containsExactly("campaign 5: 1 of 100 views are missing in the report");
        assertThat(problems(100, 8, 5, BID)).containsExactly("campaign 5: 2 of 10 clicks are missing in the report");
    }

    @Test
    void noticesWhatCameTwice() {
        assertThat(problems(200, 10, 7, BID))
                .containsExactly("campaign 5: 98 more views in the report than there were");
        assertThat(problems(100, 12, 7, BID))
                .containsExactly("campaign 5: 1 more clicks in the report than there were");
    }

    @Test
    void noticesClicksThatShouldHaveBeenFree() {
        assertThat(problems(100, 10, 8, BID))
                .containsExactly("campaign 5: 8 clicks were charged, but only 7 were worth money");
    }

    @Test
    void noticesTooHighAPrice() {
        assertThat(problems(100, 10, 7, 7 * BID + 1)).containsExactly("campaign 5: a click cost more than the bid");
    }

    @Test
    void noticesABudgetThatWasOverspent() {
        seen.clicks.add(10);
        assertThat(problems(100, 20, 11, 11 * BID))
                .containsExactly("campaign 5: it cost 2.20, its budget is 2.00 a day");
    }

    @Test
    void doesNotCallNothingASuccess() {
        assertThat(problems(100, 10, 0, 0))
                .containsExactly("there was no view or no charged click, so this proves nothing");
        assertThat(new Comparison(List.of(), 1).problems()).hasSize(1);
    }

    @Test
    void isCompleteWhenNothingIsMissing() {
        assertThat(comparison(100, 10, 0, 0).isComplete()).isTrue();
        assertThat(comparison(99, 10, 0, 0).isComplete()).isFalse();
        assertThat(comparison(100, 9, 0, 0).isComplete()).isFalse();
    }

    @Test
    void sumsUpForPeople() {
        assertThat(comparison(100, 10, 7, 9 * BID).summary())
                .contains("views                      100            2          100")
                .contains("clicks                      10            1           10")
                .containsPattern("cost of 1,000 views +18.00");
    }
}
