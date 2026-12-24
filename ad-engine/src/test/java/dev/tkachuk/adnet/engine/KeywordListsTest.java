package dev.tkachuk.adnet.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class KeywordListsTest {

    @Test
    void findsForEachKeywordItsPlacesInOrder() {
        KeywordLists lists = new KeywordLists(new long[][] {{7, 9}, {}, {9}, {7, 8, 9}});

        assertThat(placesOf(lists, 7)).containsExactly(0, 3);
        assertThat(placesOf(lists, 8)).containsExactly(3);
        assertThat(placesOf(lists, 9)).containsExactly(0, 2, 3);
    }

    @Test
    void knowsWhatIsNotThere() {
        assertThat(new KeywordLists(new long[][] {{7}}).find(8)).isEqualTo(KeywordLists.NOT_FOUND);
        assertThat(new KeywordLists(new long[0][]).find(8)).isEqualTo(KeywordLists.NOT_FOUND);
    }

    @Test
    void agreesWithAMapOnManyRandomKeywords() {
        Random random = new Random(5);
        // Not 1, 2, 3...: the multiplier in cellOf spreads such a row without a single collision.
        long[] vocabulary = random.longs(3_100).toArray();
        long[][] keywords = new long[2_000][];
        Map<Long, List<Integer>> expected = new HashMap<>();
        for (int place = 0; place < keywords.length; place++) {
            keywords[place] = random.ints(random.nextInt(6), 0, 3_000)
                    .mapToLong(i -> vocabulary[i])
                    .distinct()
                    .toArray();
            for (long keyword : keywords[place]) {
                expected.computeIfAbsent(keyword, k -> new ArrayList<>()).add(place);
            }
        }

        KeywordLists lists = new KeywordLists(keywords);

        for (long keyword : vocabulary) {
            assertThat(placesOf(lists, keyword)).isEqualTo(expected.getOrDefault(keyword, List.of()));
        }
    }

    private static List<Integer> placesOf(KeywordLists lists, long keyword) {
        List<Integer> places = new ArrayList<>();
        int list = lists.find(keyword);
        if (list != KeywordLists.NOT_FOUND) {
            for (int i = lists.start(list); i < lists.end(list); i++) {
                places.add(lists.place(i));
            }
        }
        return places;
    }
}
