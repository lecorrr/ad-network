package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.contracts.Loans;
import java.io.IOException;

/** Whoever lends money: campaign-service, or a fake in tests. */
interface Bank {

    /** Asks for money. The same request again gives the same loans again, so it is safe to repeat. */
    Loans.Reply borrow(Loans.Request request) throws IOException, InterruptedException;

    void giveBack(Loans.Return unspent) throws IOException, InterruptedException;
}
