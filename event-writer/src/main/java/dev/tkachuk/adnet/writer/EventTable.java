package dev.tkachuk.adnet.writer;

import java.io.IOException;

/** Where the batches go. */
interface EventTable {

    /**
     * Stores the rows. If it has stored rows under this token before, it does nothing.
     *
     * @throws IOException if they are not stored, or if nobody can say whether they are. Then the call can be repeated
     */
    void insert(String token, EventRows rows) throws IOException, InterruptedException;
}
