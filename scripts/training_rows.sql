-- What the click model learns from: every view, and whether a person has clicked it. adtrain expects exactly these columns
-- in the order of time, see native/adtrain/samples.hpp.
--
-- days      how far back to look
-- settled   how old a view has to be, in seconds. A younger one may still be clicked, and would teach that nobody did
WITH clicks AS
(
    -- Whoever clicks faster than a person can is a program, and has not looked at the ad either: that view is left out.
    SELECT impression_id, countIf(verdict = 'too_fast') > 0 AS by_program
    FROM events
    WHERE kind = 'click' AND time >= now() - INTERVAL {days:UInt16} DAY
    GROUP BY impression_id
)
SELECT
    toUnixTimestamp64Milli(views.time),
    views.campaign_id,
    views.slot,
    views.country,
    toUInt8(views.device),
    views.keyword_hash,
    toUInt8(clicks.impression_id = views.impression_id)
FROM events AS views
LEFT JOIN clicks ON clicks.impression_id = views.impression_id
WHERE views.kind = 'view'
    AND views.time >= now() - INTERVAL {days:UInt16} DAY
    AND views.time < now() - INTERVAL {settled:UInt32} SECOND
    AND NOT clicks.by_program
ORDER BY views.time
FORMAT RowBinary
