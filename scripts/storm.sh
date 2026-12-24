#!/usr/bin/env bash
# How long a page waits for an ad when many ask at once and 10,000 campaigns want to be shown. Sends requests to
# ad-server-1 at fixed rates and then as fast as the answers come.
#
#   scripts/storm.sh                                       1,000, 5,000 and 10,000 a second, then as many as possible
#   RATES="2000 20000" SECONDS_EACH=30 scripts/storm.sh
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

read -ra rates <<<"${RATES:-1000 5000 10000 0}"

database() {
    docker compose exec -T postgres psql --username postgres --dbname campaigns --quiet --tuples-only --no-align "$@"
}

requests=$(mktemp)
finish() {
    rm -f "$requests"
    database --set active=false <scripts/storm.sql || echo "the campaigns of the storm are still active" >&2
}
trap finish EXIT

echo "10,000 campaigns are on their way to the servers"
database --set active=true <scripts/storm.sql
until [[ $(database --command "SELECT count(*) FROM campaigns WHERE published_version < version") == 0 ]]; do
    sleep 1
done
sleep 3 # a server builds a new index once a second

# 20,000 pages with three keywords each, from 40 countries.
awk 'function zipf(values) { return int(exp(rand() * log(values + 1))) }
    BEGIN {
        srand(1)
        for (i = 0; i < 20000; i++) {
            country = zipf(40) - 1
            printf "/v1/ad?slot=%d&kw=word%%20%d,word%%20%d,word%%20%d", 1 + int(rand() * 2000), zipf(5000), zipf(5000),
                zipf(5000)
            printf "\tX-Country: %c%c", 65 + int(country / 26), 65 + country % 26
            printf "\tCookie: adnet=%08x%08x", int(rand() * 2147483647), int(rand() * 2147483647)
            print "\tUser-Agent: Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0"
        }
    }' >"$requests"

# storm RATE SECONDS
storm() {
    docker compose --progress quiet run --rm -T storm --requests /dev/stdin \
        --target "127.0.0.1:${ADS_1_PORT:-8681}" --rate "$1" --seconds "$2" <"$requests"
}

storm 0 10 >/dev/null # until the JVM has compiled what it needs
for rate in "${rates[@]}"; do
    echo
    storm "$rate" 2 >/dev/null
    storm "$rate" "${SECONDS_EACH:-10}"
done
