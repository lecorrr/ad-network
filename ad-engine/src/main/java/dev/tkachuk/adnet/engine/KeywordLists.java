package dev.tkachuk.adnet.engine;

import dev.tkachuk.adnet.contracts.Keywords;

/**
 * For each keyword the places of the campaigns that want it, in ascending order. Built once and then only read, so the
 * lists lie end to end in one array, and the hash table that finds them is three more.
 */
final class KeywordLists {

    /** Finds one of the lists. Everything a caller keeps about a list is two numbers. */
    static final int NOT_FOUND = -1;

    /** Open addressing: a keyword is in its home cell or in one of the next, before the first free one. */
    private final long[] hashes;

    private final int[] starts;
    private final int[] ends;
    private final int[] places;
    private final int shift;

    /** Takes the hashes of the keywords of each campaign, in the order of their places. */
    KeywordLists(long[][] keywordsByPlace) {
        int total = 0;
        for (long[] keywords : keywordsByPlace) {
            total = Math.addExact(total, keywords.length);
        }
        int cells = Integer.highestOneBit(Math.max(total, 1)) * 4;
        hashes = new long[cells];
        starts = new int[cells];
        ends = new int[cells];
        places = new int[total];
        shift = Long.SIZE - Integer.numberOfTrailingZeros(cells);

        for (long[] keywords : keywordsByPlace) {
            for (long hash : keywords) {
                int cell = cellOf(hash);
                hashes[cell] = hash;
                ends[cell]++; // for now the length of the list
            }
        }
        int start = 0;
        for (int cell = 0; cell < cells; cell++) {
            int length = ends[cell];
            starts[cell] = start;
            ends[cell] = start;
            start += length;
        }
        for (int place = 0; place < keywordsByPlace.length; place++) {
            for (long hash : keywordsByPlace[place]) {
                places[ends[cellOf(hash)]++] = place;
            }
        }
    }

    /** Where the list of this keyword is, for {@link #start} and {@link #end}, or {@link #NOT_FOUND}. */
    int find(long hash) {
        int cell = cellOf(hash);
        return hashes[cell] == hash ? cell : NOT_FOUND;
    }

    int start(int cell) {
        return starts[cell];
    }

    int end(int cell) {
        return ends[cell];
    }

    int place(int index) {
        return places[index];
    }

    /** The cell of this keyword, or the free one where it would go. At least half of the cells are free. */
    private int cellOf(long hash) {
        int cell = (int) ((hash * 0x9E3779B97F4A7C15L) >>> shift);
        while (hashes[cell] != hash && hashes[cell] != Keywords.NONE) {
            cell = (cell + 1) & (hashes.length - 1);
        }
        return cell;
    }
}
