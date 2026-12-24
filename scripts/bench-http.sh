#!/usr/bin/env bash
# The same answer of 400 bytes from five HTTP servers: how many a second each of them can give, how much processor time
# it takes for one, and how long a visitor waits at a rate that all of them can hold. A server gets one processor and
# one thread, and adstorm gets the other processors, so that the server is what is measured. Every round starts every
# server anew, and the table shows the middle one of the rounds.
#
#   make bench-http                                     builds first; about ten minutes
#   SERVERS="ours netty" ROUNDS=1 scripts/bench-http.sh
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

read -ra servers <<<"${SERVERS:-ours netty netty-epoll activej jdk}"
rounds=${ROUNDS:-3}
rate=${RATE:-10000}
port=${PORT:-9000}
processors=$(nproc)
if ((processors < 4)); then
    echo "four processors are needed, one for the server and the others for adstorm; here are $processors" >&2
    exit 1
fi

requests=$(mktemp)
results=$(mktemp)
server=
stop_server() {
    if [[ -n $server ]]; then
        kill "$server" 2>/dev/null || true
        wait "$server" 2>/dev/null || true
        server=
    fi
}
trap 'stop_server; rm -f "$requests" "$results"' EXIT

# What a browser sends when a page asks for an ad.
printf '%s\t' "/v1/ad?slot=17&kw=shoes,running" "Accept: */*" "Accept-Language: uk,en;q=0.5" \
    "Accept-Encoding: gzip, deflate, br" "Referer: https://news.example/" "Cookie: adnet=0123456789abcdef" >"$requests"
printf '%s\n' "User-Agent: Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0" >>"$requests"

storm() {
    taskset --cpu-list "1-$((processors - 1))" native/build/release/adstorm --requests "$requests" \
        --target "127.0.0.1:$port" --connections 64 --threads 3 --format json "$@"
}

# How long the server has worked so far, in microseconds, user and system together.
worked() {
    awk -v per_second="$(getconf CLK_TCK)" '{ printf "%d", ($14 + $15) * 1000000 / per_second }' "/proc/$server/stat"
}

field() {
    sed -E "s/.*\"$1\":([0-9.]+).*/\1/" <<<"$2"
}

# start NAME: with the same heap and the same rights for all.
start() {
    taskset --cpu-list 0 env -u JAVA_TOOL_OPTIONS -u _JAVA_OPTIONS "${JAVA_HOME:+$JAVA_HOME/bin/}java" \
        -Xms512m -Xmx512m --enable-native-access=ALL-UNNAMED --sun-misc-unsafe-memory-access=allow \
        -cp "$(echo benchmarks/target/benchmarks-*.jar)" dev.tkachuk.adnet.HttpServers "$1" "$port" 1 >/dev/null 2>&1 &
    server=$!
    for ((i = 0; i < 100; i++)); do
        if (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
            return
        fi
        sleep 0.1
    done
    echo "$1 does not answer on port $port" >&2
    exit 1
}

for ((round = 1; round <= rounds; round++)); do
    for name in "${servers[@]}"; do
        start "$name"
        # On one processor the JVM needs this long to compile what it uses. Netty was at half its rate after 8 seconds.
        storm --rate 0 --seconds 20 >/dev/null
        before=$(worked)
        most=$(storm --rate 0 --seconds 6)
        cost=$(awk -v micros=$(($(worked) - before)) -v answers="$(field answered "$most")" 'BEGIN { print micros / answers }')
        # A new rate makes the JVM compile some of it again, and that would be counted as slow answers.
        storm --rate "$rate" --seconds 5 >/dev/null
        steady=$(storm --rate "$rate" --seconds 6)
        stop_server
        echo "$name $(field per_second "$most") $(field p50_ms "$steady") $(field p99_ms "$steady")" \
            "$(field p999_ms "$steady") $cost $(field status_2xx "$steady") of $(field due "$steady")" \
            | tee -a "$results" >&2
    done
done

middle() { # middle NAME COLUMN
    awk -v name="$1" -v column="$2" '$1 == name { print $column }' "$results" | sort -n | sed -n "$(((rounds + 1) / 2))p"
}
printf '\n%-12s %10s %14s | at %s a second\n' "" "most" "processor" "$rate"
printf '%-12s %10s %14s | %8s %8s %10s\n' "" "answers/s" "µs/answer" "p50 ms" "p99 ms" "p99.9 ms"
for name in "${servers[@]}"; do
    printf '%-12s %10.0f %14.1f | %8s %8s %10s\n' "$name" "$(middle "$name" 2)" "$(middle "$name" 6)" \
        "$(middle "$name" 3)" "$(middle "$name" 4)" "$(middle "$name" 5)"
done
