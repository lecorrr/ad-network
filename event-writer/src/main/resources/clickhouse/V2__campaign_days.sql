-- What the reports read: sums for a campaign, a day, a country and a device. Millions of events become a few rows.
CREATE TABLE IF NOT EXISTS campaign_days
(
    campaign_id     UInt32,
    day             Date,
    country         LowCardinality(FixedString(2)),
    device          Enum8('desktop' = 0, 'mobile' = 1, 'tablet' = 2),
    views           SimpleAggregateFunction(sum, UInt64),
    clicks          SimpleAggregateFunction(sum, UInt64),
    charged_clicks  SimpleAggregateFunction(sum, UInt64),
    cost_micros     SimpleAggregateFunction(sum, Int64),
    -- The clicks that the model expected for these views. Next to the real ones it shows how good the model is.
    expected_clicks SimpleAggregateFunction(sum, Float64),
    visitors        AggregateFunction(uniq, UInt64)
)
ENGINE = AggregatingMergeTree
PARTITION BY toYYYYMM(day)
ORDER BY (campaign_id, day, country, device)
SETTINGS non_replicated_deduplication_window = 10000;

-- Fills the table from every insert into events. An insert that is repeated must set
-- deduplicate_blocks_in_dependent_materialized_views, or it is dropped there and still counted twice here.
CREATE MATERIALIZED VIEW IF NOT EXISTS campaign_days_from_events TO campaign_days AS
SELECT
    campaign_id,
    toDate(time) AS day,
    country,
    device,
    countIf(kind = 'view') AS views,
    countIf(kind = 'click') AS clicks,
    countIf(verdict = 'charged') AS charged_clicks,
    sum(price_micros) AS cost_micros,
    sumIf(toFloat64(click_chance), kind = 'view') AS expected_clicks,
    uniqStateIf(user_hash, kind = 'view') AS visitors
FROM events
GROUP BY campaign_id, day, country, device;
