-- One row for each view and click. The key follows the questions: one campaign, some days, views or clicks.
-- The deduplication window is how many inserts back a repeated batch is recognized by its token. It is off by default.
CREATE TABLE IF NOT EXISTS events
(
    time          DateTime64(3, 'UTC') CODEC(Delta, ZSTD),
    kind          Enum8('view' = 1, 'click' = 2),
    verdict       Enum8('none' = 0, 'charged' = 1, 'repeated' = 2, 'too_fast' = 3, 'no_budget' = 4,
                        'other_server' = 5, 'expired' = 6, 'not_remembered' = 7),
    impression_id UInt64,
    campaign_id   UInt32,
    user_hash     UInt64,
    keyword_hash  UInt64,
    price_micros  Int64 CODEC(T64, ZSTD),
    slot          UInt32,
    click_chance  Float32,
    country       LowCardinality(FixedString(2)),
    device        Enum8('desktop' = 0, 'mobile' = 1, 'tablet' = 2)
)
ENGINE = MergeTree
PARTITION BY toYYYYMM(time)
ORDER BY (campaign_id, toDate(time), kind, impression_id)
-- Long enough to train the click model. The sums in campaign_days say nothing about a person and stay.
TTL toDate(time) + INTERVAL 90 DAY
SETTINGS non_replicated_deduplication_window = 10000;
