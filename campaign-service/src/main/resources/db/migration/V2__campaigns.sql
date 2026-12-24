-- What the advertisers want. The rules about texts, countries and hours are in CampaignMessage, which both sides of the
-- topic use; here are those about money and identity.
CREATE TABLE campaigns
(
    id                     integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    advertiser_id          integer     NOT NULL REFERENCES advertisers,
    name                   text        NOT NULL,
    version                bigint      NOT NULL DEFAULT 1,
    -- The last version that Kafka has confirmed. The ad servers do not know what is newer.
    published_version      bigint      NOT NULL DEFAULT 0,
    active                 boolean     NOT NULL,
    bid_micros             bigint      NOT NULL,
    daily_budget_micros    bigint      NOT NULL,
    countries              text[]      NOT NULL,
    devices                text[]      NOT NULL,
    keywords               text[]      NOT NULL,
    hours                  integer[]   NOT NULL,
    views_per_user_and_day integer     NOT NULL,
    title                  text        NOT NULL,
    text                   text        NOT NULL,
    landing_url            text        NOT NULL,
    created_at             timestamptz NOT NULL DEFAULT now(),
    changed_at             timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT campaigns_name_has_1_to_100_characters CHECK (length(name) BETWEEN 1 AND 100),
    CONSTRAINT campaigns_bid_is_above_0 CHECK (bid_micros > 0),
    -- An ad server keeps the money of a campaign in 47 bits.
    CONSTRAINT campaigns_budget_pays_a_click CHECK (daily_budget_micros BETWEEN bid_micros AND 140000000000000),
    CONSTRAINT campaigns_nothing_is_published_early CHECK (published_version BETWEEN 0 AND version),
    -- So a request that is sent twice does not make two campaigns that both spend.
    CONSTRAINT campaigns_one_per_name_and_advertiser UNIQUE (advertiser_id, name)
);

-- An advertiser's list, a page at a time. It also serves the foreign key.
CREATE INDEX campaigns_of_an_advertiser ON campaigns (advertiser_id, id);

-- What still has to go to Kafka: almost always nothing, so the index is almost always empty.
CREATE INDEX campaigns_not_yet_published ON campaigns (id) WHERE published_version < version;

GRANT SELECT, INSERT, UPDATE ON campaigns TO ${app_role};
