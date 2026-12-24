#!/usr/bin/env bash
# Makes .env with random passwords and keys. Changes nothing if there is one: the databases know the old passwords.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

if [[ -e .env ]]; then
    echo ".env is there already, nothing has changed"
    exit 0
fi

# 32 random bytes. TICKET_KEY has to be real base64, for the others it does no harm.
random_key() {
    head --bytes=32 /dev/urandom | base64 --wrap=0
}

umask 077
new=$(mktemp .env.XXXXXX)
trap 'rm -f "$new"' EXIT
while IFS= read -r line; do
    if [[ $line =~ ^([A-Z_]+)=$ ]]; then
        line+=$(random_key)
    fi
    printf '%s\n' "$line"
done <.env.example >"$new"
sed --in-place '1s/.*/# Made by scripts\/secrets.sh. Belongs to this machine and not into git./' "$new"
mv "$new" .env
echo "made .env with new passwords and keys"
