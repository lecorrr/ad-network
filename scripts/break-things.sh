#!/usr/bin/env bash
# Kills one part of the network after the other while visitors look at ads and click, and then compares the reports with
# what the visitors have counted. Ends with 0 if not a single view or click is missing or counted twice.
#
# --ad-server-too   also kills an ad server, which is the one thing that costs something: what it had not sent yet to
#                   Kafka is gone. The comparison then says how much that was, and the script ends with 1.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

kill_ad_server=false
case "${1-}" in
    "") ;;
    --ad-server-too) kill_ad_server=true ;;
    *)
        echo "usage: $0 [--ad-server-too]" >&2
        exit 2
        ;;
esac

began=$SECONDS
say() {
    printf '%3d s  %s\n' $((SECONDS - began)) "$*"
}

# start_again SERVICE: and wait until it is healthy. "docker compose start --wait" exists only since Compose 5.
start_again() {
    docker compose --progress quiet up --detach --wait --no-deps "$1"
    say "$1 is back"
}

# break_it SERVICE SECONDS: kill -9, as when the machine loses power for it alone, and start it again after a while.
break_it() {
    say "$1 is killed, for $2 seconds"
    docker compose --progress quiet kill --signal SIGKILL "$1"
    sleep "$2"
    start_again "$1"
    sleep 3
}

docker compose --progress quiet up --detach --wait
output=$(mktemp)
trap 'rm -f "$output"; docker compose --progress quiet up --detach' EXIT
SIM_SECONDS=${SIM_SECONDS:-100} docker compose --progress quiet run --rm -T visitor-sim >"$output" 2>&1 &
visitors=$!
say "visitors are coming"
sleep 8

break_it event-writer 2
break_it clickhouse 6
break_it campaign-service 4
break_it kafka 6
break_it event-writer 1
say "ad-server-2 is stopped in the orderly way, as for a new version"
docker compose --progress quiet stop ad-server-2
start_again ad-server-2
if $kill_ad_server; then
    break_it ad-server-1 2
fi

if ! kill -0 "$visitors" 2>/dev/null; then
    say "the visitors have gone too early, so not everything was tested; set SIM_SECONDS higher"
    cat "$output"
    exit 1
fi
say "waiting for the last visitors and for the reports"
if wait "$visitors"; then result=0; else result=1; fi
cat "$output"
exit "$result"
