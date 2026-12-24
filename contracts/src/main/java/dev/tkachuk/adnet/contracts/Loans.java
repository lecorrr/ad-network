package dev.tkachuk.adnet.contracts;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * How an ad server gets money to spend: it asks campaign-service for a loan from a campaign's budget of the day, and gives
 * back what is left when it stops. Both are POST requests with JSON.
 *
 * <p>Every request has an id. A server that got no answer asks again with the same id and gets the same loans, so a lost
 * answer costs nobody anything.
 */
public final class Loans {

    public static final String REQUEST_PATH = "/internal/loans";
    public static final String RETURN_PATH = "/internal/loans/returns";

    /** At most this many campaigns in one request. */
    public static final int MAX_CAMPAIGNS = 1_000;

    private Loans() {}

    /** Asks for money for these campaigns. The answer says for which there is some. */
    public record Request(UUID requestId, int server, List<Integer> campaigns) {
        public Request {
            Objects.requireNonNull(requestId, "a request has an id");
            campaigns = List.copyOf(campaigns);
        }
    }

    /**
     * Money that a server may spend.
     *
     * @param day days since 1970 in UTC; after it the money is worth nothing
     */
    public record Loan(int campaignId, int day, long micros) {
        public Loan {
            if (micros <= 0) {
                throw new IllegalArgumentException("a loan is above 0, not " + micros);
            }
        }
    }

    /** A campaign that is not in here gets nothing now. The server asks again when it could have shown its ad. */
    public record Reply(List<Loan> loans) {
        public Reply {
            loans = List.copyOf(loans);
        }
    }

    /** Gives back what a server has not spent. */
    public record Return(UUID requestId, int server, List<Loan> unspent) {
        public Return {
            Objects.requireNonNull(requestId, "a return has an id");
            unspent = List.copyOf(unspent);
        }
    }
}
