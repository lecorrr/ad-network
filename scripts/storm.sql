-- Makes 10,000 campaigns for scripts/storm.sh, or switches them on or off if they are there. Nobody has the key of
-- their advertiser. Bids, countries and keywords are spread as in the micro benchmarks: a few are wanted by many.
\set ON_ERROR_STOP on
BEGIN;
SELECT setseed(0.5) \g /dev/null

INSERT INTO advertisers (name, key_hash)
VALUES ('storm', sha256(gen_random_uuid()::text::bytea))
ON CONFLICT (name) DO NOTHING;

INSERT INTO campaigns (advertiser_id, name, active, bid_micros, daily_budget_micros, countries, devices, keywords, hours,
                       views_per_user_and_day, title, text, landing_url)
SELECT advertisers.id,
       'storm ' || n,
       :active,
       bid,
       1000000 * bid,
       CASE WHEN a < 0.6 THEN ARRAY [chr(65 + country / 26) || chr(65 + country % 26)] ELSE '{}' END,
       CASE WHEN b < 0.3 THEN ARRAY ['MOBILE'] ELSE '{}' END,
       CASE WHEN c < 0.7 THEN ARRAY ['word ' || word, 'word ' || word + 1] ELSE '{}' END,
       '{}',
       3,
       'Ad number ' || n,
       'The text of an ad',
       'https://shop.example/' || n
FROM advertisers,
     (SELECT n,
             random()                                            AS a,
             random()                                            AS b,
             random()                                            AS c,
             (200000 * exp(0.7 * random_normal()))::bigint + 1   AS bid,
             floor(exp(random() * ln(41)))::integer - 1          AS country,
             floor(exp(random() * ln(5001)))::integer            AS word
      FROM generate_series(1, 10000) AS n) AS drawn
WHERE advertisers.name = 'storm'
ON CONFLICT (advertiser_id, name) DO UPDATE
    SET active     = excluded.active,
        version    = campaigns.version + 1,
        changed_at = now()
    WHERE campaigns.active <> excluded.active;
COMMIT;
