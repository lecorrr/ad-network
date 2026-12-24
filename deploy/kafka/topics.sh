#!/bin/sh
# Makes the two topics if they are not there. The broker does not make any by itself: a misspelled name would go unnoticed.
set -eu

topic() {
    /opt/kafka/bin/kafka-topics.sh --bootstrap-server "$KAFKA" --create --if-not-exists --topic "$@"
}

# The newest version of every campaign, for ever: an ad server that starts reads all of it.
topic adnet.campaigns --partitions 1 --config cleanup.policy=compact

# Every partition is written to ClickHouse by one event-writer, so this many can share the work. A week is the time there
# is to repair ClickHouse before events are lost.
topic adnet.events --partitions 4 --config cleanup.policy=delete --config retention.ms=604800000
