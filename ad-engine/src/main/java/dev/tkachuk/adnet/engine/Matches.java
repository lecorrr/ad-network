package dev.tkachuk.adnet.engine;

import dev.tkachuk.adnet.contracts.Keywords;

/**
 * Walks through the campaigns of an index that fit a request, 64 places at a time, the strongest first. One per loop and
 * index, used again for every request.
 */
final class Matches {

    private static final int NO_PLACE = Integer.MAX_VALUE;

    private final TargetingIndex index;
    private final long[] withoutKeywords;
    private final KeywordLists lists;
    private final long[][] rows = new long[TargetingIndex.DIMENSION_COUNT][];

    // The lists of the page's keywords, in the order the page gives them, and how far each has been read.
    private final int[] positions = new int[AdRequest.MAX_KEYWORDS];
    private final int[] ends = new int[AdRequest.MAX_KEYWORDS];
    private final long[] hashes = new long[AdRequest.MAX_KEYWORDS];
    private int listCount;
    /** The lowest place that some list still has. */
    private int nextListed;

    private int word;
    private long found;
    private final byte[] broughtBy = new byte[Long.SIZE];

    Matches(TargetingIndex index) {
        this.index = index;
        this.withoutKeywords = index.withoutKeywords();
        this.lists = index.keywordLists();
    }

    void begin(AdRequest request) {
        index.rowsFor(request, rows);
        word = -1;
        found = 0;
        listCount = 0;
        for (int i = 0; i < request.keywordCount(); i++) {
            int list = lists.find(request.keyword(i));
            if (list != KeywordLists.NOT_FOUND) {
                positions[listCount] = lists.start(list);
                ends[listCount] = lists.end(list);
                hashes[listCount] = request.keyword(i);
                listCount++;
            }
        }
        findNextListed();
    }

    /** Goes on to the next 64 places that have a match among them. Returns false if there are none. */
    boolean next() {
        for (word++; word < withoutKeywords.length; word++) {
            found = withoutKeywords[word];
            for (int i = 0; found != 0 && i < rows.length; i++) {
                found &= rows[i][word];
            }
            if (nextListed >> 6 == word) {
                addListed();
            }
            if (found != 0) {
                return true;
            }
        }
        return false;
    }

    private void addListed() {
        long accepting = ~0L;
        for (long[] row : rows) {
            accepting &= row[word];
        }
        for (int i = 0; i < listCount; i++) {
            while (positions[i] < ends[i] && lists.place(positions[i]) >> 6 == word) {
                int place = lists.place(positions[i]++);
                long bit = 1L << place;
                // A campaign can want several keywords of the page. The first one of the page brings it here.
                if ((accepting & ~found & bit) != 0) {
                    found |= bit;
                    broughtBy[place & 63] = (byte) i;
                }
            }
        }
        findNextListed();
    }

    private void findNextListed() {
        nextListed = NO_PLACE;
        for (int i = 0; i < listCount; i++) {
            if (positions[i] < ends[i]) {
                nextListed = Math.min(nextListed, lists.place(positions[i]));
            }
        }
    }

    /** The first of the 64 places. */
    int firstPlace() {
        return word << 6;
    }

    /** One bit for each of the 64 places, the lowest for the first. */
    long bits() {
        return found;
    }

    /** The keyword that brought the campaign at one of these places here. */
    long keyword(int place) {
        return (withoutKeywords[word] & (1L << place)) != 0 ? Keywords.NONE : hashes[broughtBy[place & 63]];
    }
}
