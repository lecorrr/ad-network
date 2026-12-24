package dev.tkachuk.adnet.engine;

import static dev.tkachuk.adnet.engine.Samples.UNIT;
import static dev.tkachuk.adnet.engine.Samples.funded;
import static dev.tkachuk.adnet.engine.Samples.message;
import static dev.tkachuk.adnet.engine.Samples.paused;
import static dev.tkachuk.adnet.engine.Samples.request;
import static dev.tkachuk.adnet.engine.Samples.withTargeting;
import static org.assertj.core.api.Assertions.assertThat;

import dev.tkachuk.adnet.contracts.CampaignMessage;
import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Keywords;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TargetingIndexTest {

    private static final ClickModel UNTRAINED = new JavaClickModel(ModelWeights.untrained(0.02));

    private final AdRequest request = request();

    /** A campaign the walk has come across. */
    private record Match(int campaignId, long keyword) {}

    @Test
    void showsACampaignWithoutWishesEverywhere() {
        assertThat(ids(index(message(1, UNIT)), request)).containsExactly(1);
    }

    @Test
    void holdsACampaignToItsCountries() {
        TargetingIndex index = index(withTargeting(message(1, UNIT), Set.of("UA", "PL"), Set.of(), Set.of(), Set.of()));

        assertThat(ids(index, request)).as("a country that is not known").isEmpty();
        request.setCountry((byte) 'P', (byte) 'L');
        assertThat(ids(index, request)).containsExactly(1);
        request.setCountry((byte) 'D', (byte) 'E');
        assertThat(ids(index, request)).isEmpty();
    }

    @Test
    void holdsACampaignToItsDevices() {
        TargetingIndex index =
                index(withTargeting(message(1, UNIT), Set.of(), Set.of(Device.MOBILE), Set.of(), Set.of()));

        assertThat(ids(index, request)).isEmpty();
        request.reset(1, Device.MOBILE, 42, Samples.NOW);
        assertThat(ids(index, request)).containsExactly(1);
    }

    @Test
    void holdsACampaignToItsHours() {
        assertThat(ids(index(withTargeting(message(1, UNIT), Set.of(), Set.of(), Set.of(), Set.of(10))), request))
                .containsExactly(1);
        assertThat(ids(index(withTargeting(message(1, UNIT), Set.of(), Set.of(), Set.of(), Set.of(9, 11))), request))
                .isEmpty();
    }

    @Test
    void holdsACampaignToItsKeywordsAndSaysWhichOneOfThePageCameFirst() {
        TargetingIndex index =
                index(withTargeting(message(1, UNIT), Set.of(), Set.of(), Set.of("tea", "coffee"), Set.of()));

        assertThat(ids(index, request)).isEmpty();
        request.addKeyword(Keywords.hash("garden"));
        request.addKeyword(Keywords.hash("coffee"));
        request.addKeyword(Keywords.hash("tea"));
        assertThat(walk(index, request)).containsExactly(new Match(1, Keywords.hash("coffee")));
    }

    @Test
    void wantsAllWishesFulfilledAtOnce() {
        TargetingIndex index =
                index(withTargeting(message(1, UNIT), Set.of("UA"), Set.of(Device.DESKTOP), Set.of("tea"), Set.of(10)));

        request.addKeyword(Keywords.hash("tea"));
        assertThat(ids(index, request)).isEmpty();
        request.setCountry((byte) 'U', (byte) 'A');
        assertThat(ids(index, request)).containsExactly(1);
    }

    @Test
    void leavesOutCampaignsThatArePaused() {
        TargetingIndex index = index(message(1, UNIT), paused(message(2, UNIT)));

        assertThat(index.size()).isEqualTo(1);
        assertThat(ids(index, request)).containsExactly(1);
    }

    @Test
    void putsTheStrongestFirstAndTheOlderOneFirstIfTheyAreEqual() {
        assertThat(ids(index(message(1, UNIT), message(3, 5 * UNIT), message(2, 5 * UNIT)), request))
                .containsExactly(2, 3, 1);
    }

    @Test
    void ranksByWhatTheModelKnowsAndNotByTheBidAlone() {
        ModelWeights weights = ModelWeights.read(Samples.modelFile(10, 0.2f, new Random(1)));
        List<Campaign> campaigns = Samples.randomCampaigns(500, new Random(2));

        TargetingIndex index = new TargetingIndex(campaigns, new JavaClickModel(weights));

        for (int place = 1; place < index.size(); place++) {
            assertThat(index.strength(place)).isLessThanOrEqualTo(index.strength(place - 1));
        }
        assertThat(index.strength(0))
                .isEqualTo(index.campaign(0).bidMicros() * Math.exp(weights.campaign(index.id(0))));
    }

    @Test
    void worksWithoutAnyCampaign() {
        assertThat(ids(index(), request)).isEmpty();
    }

    /** The sizes stand around the borders of the words of 64 bits. */
    @ParameterizedTest
    @ValueSource(ints = {1, 63, 64, 65, 128, 1000})
    void findsExactlyWhatCheckingEveryCampaignFinds(int count) {
        Random random = new Random(count);
        List<Campaign> campaigns = Samples.randomCampaigns(count, random);
        Collections.shuffle(campaigns, random);
        TargetingIndex index = new TargetingIndex(campaigns, UNTRAINED);
        AdRequest request = request();
        Matches matches = new Matches(index);

        for (int i = 0; i < 300; i++) {
            // An auction leaves off early, so what the walk before has left behind must not show in this one.
            Samples.randomize(request, random);
            matches.begin(request);
            for (int steps = random.nextInt(4); steps > 0 && matches.next(); steps--) {}
            Samples.randomize(request, random);

            assertThat(walk(index, matches, request)).isEqualTo(checkingEveryOne(index, request));
        }
    }

    private static List<Match> checkingEveryOne(TargetingIndex index, AdRequest request) {
        List<Match> matches = new ArrayList<>();
        for (int place = 0; place < index.size(); place++) {
            CampaignMessage campaign = index.campaign(place).message();
            Long keyword = Reference.keywordFor(campaign, request);
            if (keyword != null) {
                matches.add(new Match(campaign.id(), keyword));
            }
        }
        return matches;
    }

    private static List<Integer> ids(TargetingIndex index, AdRequest request) {
        return walk(index, request).stream().map(Match::campaignId).toList();
    }

    private static List<Match> walk(TargetingIndex index, AdRequest request) {
        return walk(index, new Matches(index), request);
    }

    private static List<Match> walk(TargetingIndex index, Matches matches, AdRequest request) {
        matches.begin(request);
        List<Match> found = new ArrayList<>();
        while (matches.next()) {
            for (long bits = matches.bits(); bits != 0; bits &= bits - 1) {
                int place = matches.firstPlace() + Long.numberOfTrailingZeros(bits);
                found.add(new Match(index.id(place), matches.keyword(place)));
            }
        }
        return found;
    }

    private static TargetingIndex index(CampaignMessage... campaigns) {
        List<Campaign> funded = new ArrayList<>();
        for (CampaignMessage campaign : campaigns) {
            funded.add(funded(campaign));
        }
        return new TargetingIndex(funded, UNTRAINED);
    }
}
