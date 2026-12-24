package dev.tkachuk.adnet.campaigns;

import dev.tkachuk.adnet.contracts.Loans.Loan;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Which server has which money, in PostgreSQL. A day is a number of days since 1970, as in the contract. */
@Repository
class LoanLedger {

    private final JdbcClient jdbc;

    LoanLedger(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** What is known about a campaign's money for one day. */
    record Budget(int campaignId, long bidMicros, long budgetMicros, long lentMicros) {}

    /**
     * Writes down that this request is being answered. False if it was before. If another transaction is answering it at
     * this moment, this waits for its end.
     */
    boolean begin(UUID requestId, int server) {
        return jdbc.sql("INSERT INTO loan_requests (id, server) VALUES (:id, :server) ON CONFLICT DO NOTHING")
                        .param("id", requestId)
                        .param("server", server)
                        .update()
                == 1;
    }

    List<Loan> loansOf(UUID requestId) {
        return jdbc.sql("""
                        SELECT campaign_id, day - date '1970-01-01' AS day, micros
                        FROM loans WHERE request_id = :id AND micros > 0 ORDER BY campaign_id
                        """)
                .param("id", requestId)
                .query((row, number) -> new Loan(row.getInt("campaign_id"), row.getInt("day"), row.getLong("micros")))
                .list();
    }

    /** The budgets of those that are active, as they are at this moment. Locks nothing. */
    List<Budget> read(int[] campaigns, int day) {
        return jdbc.sql("""
                        SELECT id, bid_micros, coalesce(lent_micros, 0) AS lent_micros,
                            greatest(daily_budget_micros, coalesce(lent_micros, 0)) AS budget_micros
                        FROM campaigns LEFT JOIN budget_days ON campaign_id = id AND day = date '1970-01-01' + :day
                        WHERE id = ANY (:ids) AND active
                        """)
                .param("ids", campaigns)
                .param("day", day)
                .query((row, number) -> budget(row))
                .list();
    }

    /**
     * The same, but nobody else can change them until this transaction ends. The rows are locked in the order of their
     * ids, so two requests cannot wait for each other. A budget that was changed today counts at once; one that is now
     * below what has been lent is over.
     */
    List<Budget> lock(int[] campaigns, int day) {
        return jdbc.sql("""
                        WITH locked AS (
                            INSERT INTO budget_days (campaign_id, day, budget_micros)
                            SELECT id, date '1970-01-01' + :day, daily_budget_micros
                            FROM campaigns WHERE id = ANY (:ids) AND active ORDER BY id
                            ON CONFLICT (campaign_id, day) DO UPDATE
                                SET budget_micros = greatest(excluded.budget_micros, budget_days.lent_micros)
                            RETURNING campaign_id, budget_micros, lent_micros
                        )
                        SELECT id, bid_micros, locked.budget_micros, locked.lent_micros
                        FROM locked JOIN campaigns ON id = campaign_id
                        """)
                .param("ids", campaigns)
                .param("day", day)
                .query((row, number) -> budget(row))
                .list();
    }

    /**
     * The first campaign for which the server gives back more than it has, or 0. Also locks the rows of these campaigns,
     * so the answer stays true until this transaction ends.
     */
    int firstWithTooMuch(int server, List<Loan> givenBack) {
        jdbc.sql("""
                        SELECT 1 FROM budget_days
                        JOIN unnest(:campaigns, :days) AS given (campaign_id, day)
                            ON budget_days.campaign_id = given.campaign_id AND budget_days.day = date '1970-01-01' + given.day
                        ORDER BY budget_days.campaign_id, budget_days.day
                        FOR UPDATE OF budget_days
                        """)
                .param("campaigns", campaigns(givenBack))
                .param("days", days(givenBack))
                .query(Integer.class)
                .list();
        return jdbc.sql("""
                        SELECT given.campaign_id
                        FROM unnest(:campaigns, :days, :micros) AS given (campaign_id, day, micros)
                        LEFT JOIN loans ON loans.campaign_id = given.campaign_id
                            AND loans.day = date '1970-01-01' + given.day AND loans.server = :server
                        GROUP BY given.campaign_id, given.day, given.micros
                        HAVING coalesce(sum(loans.micros), 0) < given.micros
                        ORDER BY given.campaign_id LIMIT 1
                        """)
                .param("campaigns", campaigns(givenBack))
                .param("days", days(givenBack))
                .param("micros", micros(givenBack, 1))
                .param("server", server)
                .query(Integer.class)
                .optional()
                .orElse(0);
    }

    void lend(UUID requestId, int server, List<Loan> loans) {
        move(requestId, server, loans, 1);
    }

    void takeBack(UUID requestId, int server, List<Loan> givenBack) {
        move(requestId, server, givenBack, -1);
    }

    private void move(UUID requestId, int server, List<Loan> loans, int sign) {
        jdbc.sql("""
                        WITH moved AS (
                            SELECT campaign_id, date '1970-01-01' + day AS day, micros
                            FROM unnest(:campaigns, :days, :micros) AS given (campaign_id, day, micros)
                        ), written AS (
                            INSERT INTO loans (request_id, campaign_id, day, server, micros)
                            SELECT :request, campaign_id, day, :server, micros FROM moved
                        )
                        UPDATE budget_days SET lent_micros = lent_micros + moved.micros
                        FROM moved WHERE budget_days.campaign_id = moved.campaign_id AND budget_days.day = moved.day
                        """)
                .param("campaigns", campaigns(loans))
                .param("days", days(loans))
                .param("micros", micros(loans, sign))
                .param("request", requestId)
                .param("server", server)
                .update();
    }

    /** Deletes some of the requests that are older than this, with their loans, and says how many. */
    int forget(Duration age, int limit) {
        return jdbc.sql("""
                        DELETE FROM loan_requests WHERE id IN (
                            SELECT id FROM loan_requests WHERE created_at < now() - make_interval(secs => :age)
                            ORDER BY created_at LIMIT :limit)
                        """).param("age", age.toSeconds()).param("limit", limit).update();
    }

    private static Budget budget(ResultSet row) throws SQLException {
        return new Budget(
                row.getInt("id"), row.getLong("bid_micros"), row.getLong("budget_micros"), row.getLong("lent_micros"));
    }

    private static int[] campaigns(List<Loan> loans) {
        return loans.stream().mapToInt(Loan::campaignId).toArray();
    }

    private static int[] days(List<Loan> loans) {
        return loans.stream().mapToInt(Loan::day).toArray();
    }

    private static long[] micros(List<Loan> loans, int sign) {
        return loans.stream().mapToLong(loan -> sign * loan.micros()).toArray();
    }
}
