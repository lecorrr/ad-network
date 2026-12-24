#!/usr/bin/env bash
# How many events a second the event writer gets from Kafka into ClickHouse: stops it, puts 10 million made-up events
# into Kafka, starts it again and looks how the table grows. The events belong to campaigns that do not exist, and they
# are deleted at the end.
#
#   scripts/bench-writer.sh              needs "make up" before
#   EVENTS=50000000 scripts/bench-writer.sh
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

# The password stays inside the container.
# shellcheck disable=SC2016
clickhouse() {
    docker compose exec -T clickhouse sh -c '
        CLICKHOUSE_PASSWORD=$WRITER_PASSWORD exec clickhouse-client --user writer --database adnet --query "$1"
    ' clickhouse "$1"
}

arrived() {
    clickhouse "SELECT count() FROM events WHERE campaign_id >= 1000000000"
}

finish() {
    docker compose --progress quiet start event-writer
    for table in events campaign_days; do
        clickhouse "DELETE FROM $table WHERE campaign_id >= 1000000000"
    done
}

./mvnw --batch-mode --no-transfer-progress --quiet package -Dmaven.test.skip=true -pl benchmarks -am
docker compose --progress quiet stop event-writer
trap finish EXIT

before=$(arrived)
echo "making events"
made=$(docker compose --progress quiet run --rm -T --no-deps --entrypoint java \
    --volume "$PWD/benchmarks/target:/benchmarks:ro" event-writer \
    -cp "/benchmarks/$(basename benchmarks/target/benchmarks-*.jar)" \
    dev.tkachuk.adnet.server.MakeEvents kafka:9092 "${EVENTS:-10000000}" 2>/dev/null | tail -1)
goal=$((before + made))

echo "$made events are in Kafka, and the writer starts"
docker compose --progress quiet start event-writer
first=$before
while ((first == before)); do
    first=$(arrived)
done
began=$(date +%s%N)
count=$first
while ((count < goal)); do
    sleep 0.2
    count=$(arrived)
done
if ((count > goal)); then
    echo "$((count - goal)) events more than were made" >&2
    exit 1
fi
if ((first == goal)); then
    echo "all came at once; try it with more EVENTS" >&2
    exit 1
fi
awk -v events=$((goal - first)) -v nanos=$(($(date +%s%N) - began)) \
    'BEGIN { printf "%d events in %.1f s, %.0f a second\n", events, nanos / 1e9, events / nanos * 1e9 }'
