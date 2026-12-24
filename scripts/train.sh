#!/usr/bin/env bash
# Trains the click model with what visitors have seen and clicked. The ad servers use a new model within ten seconds. A
# model that is not better than counting clicks per campaign is thrown away, and the script ends with 3.
#
#   scripts/train.sh                 the views of the last 30 days that are at least 30 minutes old
#   SETTLED=10 scripts/train.sh      also those that are only 10 seconds old, to try it out
#   scripts/train.sh --help          options that go to the trainer
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

# The password stays inside the container.
# shellcheck disable=SC2016
rows() {
    docker compose exec -T clickhouse sh -c '
        CLICKHOUSE_PASSWORD=$TRAINING_PASSWORD exec clickhouse-client \
            --user training --database adnet --param_days="$1" --param_settled="$2"
    ' rows "${DAYS:-30}" "${SETTLED:-1800}" <scripts/training_rows.sql
}

if [[ ${1-} == --help ]]; then
    docker compose --progress quiet run --rm -T trainer --help
    exit
fi
rows | docker compose --progress quiet run --rm -T trainer --out /models/click.model "$@"
