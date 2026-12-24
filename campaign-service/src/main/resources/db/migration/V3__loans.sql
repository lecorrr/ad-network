-- The money of one campaign for one day. The row is locked while a loan is decided, so two servers cannot get the same
-- money, and the constraint holds even if the code is wrong.
CREATE TABLE budget_days
(
    campaign_id   integer NOT NULL REFERENCES campaigns,
    day           date    NOT NULL,
    budget_micros bigint  NOT NULL,
    lent_micros   bigint  NOT NULL DEFAULT 0,
    PRIMARY KEY (campaign_id, day),
    CONSTRAINT budget_days_never_lends_more_than_the_budget CHECK (lent_micros BETWEEN 0 AND budget_micros)
);

-- Every request of an ad server that was answered. One that comes a second time gets the first answer again.
CREATE TABLE loan_requests
(
    id         uuid PRIMARY KEY,
    server     integer     NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX loan_requests_by_age ON loan_requests (created_at);

-- The ledger: what each request has moved. Money that a server has given back is below 0.
CREATE TABLE loans
(
    request_id  uuid    NOT NULL REFERENCES loan_requests ON DELETE CASCADE,
    campaign_id integer NOT NULL REFERENCES campaigns,
    day         date    NOT NULL,
    server      integer NOT NULL,
    micros      bigint  NOT NULL,
    PRIMARY KEY (request_id, campaign_id, day),
    CONSTRAINT loans_move_something CHECK (micros <> 0)
);

-- What one server holds of a campaign's day; it cannot give back more.
CREATE INDEX loans_of_a_server ON loans (campaign_id, day, server);

GRANT SELECT, INSERT, UPDATE ON budget_days TO ${app_role};
GRANT SELECT, INSERT, DELETE ON loan_requests, loans TO ${app_role};
