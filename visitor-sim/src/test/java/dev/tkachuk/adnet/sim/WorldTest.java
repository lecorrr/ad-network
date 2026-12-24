package dev.tkachuk.adnet.sim;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Keywords;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class WorldTest {

    private final World world = new World(1, "run", 60, 0);

    @Test
    void isTheSameForTheSameSeed() {
        World again = new World(1, "run", 60, 0);
        assertThat(again.campaigns()).isEqualTo(world.campaigns());
        SplittableRandom random = new SplittableRandom(5);
        World.Person person = world.somebody(random.split());
        World.Page page = world.somePage(random.split());
        assertThat(again.clickChance(7, person, page)).isEqualTo(world.clickChance(7, person, page));
        assertThat(new World(2, "run", 60, 0).clickChance(7, person, page))
                .isNotEqualTo(world.clickChance(7, person, page));
    }

    /** Or the simulation would find out after a minute that its campaigns are refused. */
    @Test
    void makesCampaignsThatKeepTheRules() {
        for (World.Terms terms : world.campaigns()) {
            assertThat(terms.dailyBudgetMicros()).isGreaterThanOrEqualTo(terms.bidMicros());
            new CampaignMessage(
                    1,
                    1,
                    1,
                    terms.active(),
                    terms.bidMicros(),
                    terms.countries(),
                    terms.devices(),
                    terms.keywords().stream().map(Keywords::normalize).collect(Collectors.toSet()),
                    terms.hours(),
                    terms.viewsPerUserAndDay(),
                    terms.title(),
                    terms.text(),
                    terms.landingUrl());
        }
        assertThat(world.campaigns().stream().map(World.Terms::name)).doesNotHaveDuplicates();
    }

    /** Or the campaigns of an earlier run, which are older, would win every auction of this one. */
    @Test
    void hasNothingInCommonWithAnotherRun() {
        World other = new World(1, "later", 60, 0);
        SplittableRandom random = new SplittableRandom(9);
        Set<String> keywords = world.campaigns().stream()
                .flatMap(terms -> terms.keywords().stream())
                .collect(Collectors.toSet());
        for (int i = 0; i < 200; i++) {
            assertThat(world.somePage(random).keywords())
                    .as("something fits every page")
                    .anyMatch(keywords::contains);
            assertThat(other.somePage(random).keywords()).noneMatch(keywords::contains);
        }
        assertThat(world.campaigns()).allMatch(terms -> !terms.keywords().isEmpty());
    }

    /** About one view in a hundred, and some campaigns are liked much more than others: there is something to learn. */
    @Test
    void peopleClickNowAndThenAndNotEverythingAlike() {
        SplittableRandom random = new SplittableRandom(3);
        double[] perCampaign = IntStream.range(0, 60)
                .mapToDouble(campaign -> IntStream.range(0, 2_000)
                        .mapToDouble(i -> world.clickChance(campaign, world.somebody(random), world.somePage(random)))
                        .average()
                        .orElseThrow())
                .sorted()
                .toArray();
        double mean = IntStream.range(0, 60)
                .mapToDouble(i -> perCampaign[i])
                .average()
                .orElseThrow();
        assertThat(mean).isBetween(0.01, 0.04);
        assertThat(perCampaign[54] / perCampaign[5])
                .as("a good one against a bad one")
                .isGreaterThan(4);
    }
}
