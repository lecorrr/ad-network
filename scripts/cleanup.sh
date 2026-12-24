#!/usr/bin/env bash
# Says what this project has put on the machine and how large it is. Removes it only if it is told to.
#
#   scripts/cleanup.sh                          only looks
#   scripts/cleanup.sh --remove                 removes the containers, the network, the databases with all their data,
#                                               the images of this project and what was built in this folder
#   scripts/cleanup.sh --remove --base-images   also the images of others that it uses (PostgreSQL, Kafka, ...), except
#                                               those that a container of another project uses
#
# Never touched: this folder's sources and .env, the Maven repository in the home directory, and everything in Docker
# that belongs to another project.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

remove=false
base_images=false
for option; do
    case "$option" in
        --remove) remove=true ;;
        --base-images) base_images=true ;;
        *)
            sed -n 's/^# \{0,1\}//; 3,8p' "$0" >&2
            exit 2
            ;;
    esac
done
if $base_images && ! $remove; then
    echo "--base-images only goes together with --remove" >&2
    exit 2
fi

readonly OURS="label=com.docker.compose.project=ad-network"
readonly OUR_IMAGES="label=dev.tkachuk.project=ad-network"

have_docker=true
if ! docker version >/dev/null 2>&1; then
    have_docker=false
    echo "Docker does not answer, so only what lies in this folder can be shown."
fi

built() {
    find . -type d \( -name target -o -path ./native/build -o -path ./bench-results \) -prune -print0
}

# The images of others, each under two names: Compose fetches it by its digest and the tests by its tag.
foreign_images() {
    sed -nE 's/^(FROM| *image:)( &[^ ]+)? ([^ :@]+)(:[^ @]+)@(sha256:[0-9a-f]+).*/\3@\5\n\3\4/p' Dockerfile compose.yaml \
        | sort -u
}

show_foreign_images() {
    local name about
    foreign_images | while read -r name; do
        # For an image that is not there Docker prints not only its error but also an empty line.
        if about="$(docker image inspect --format '{{.Id}} {{.Size}}' "$name" 2>/dev/null)"; then
            echo "$about ${name/@sha256:*/ (by digest)}"
        fi
    done | sort -u -k1,1 | cut -d' ' -f2- | numfmt --to=si --suffix=B | sed 's/^/  /'
}

echo "Built in this folder:"
built | du --files0-from=- --summarize --human-readable --total 2>/dev/null | tail -1
if $have_docker; then
    echo "Containers:"
    docker ps --all --size --filter "$OURS" --format '{{.Names}}  {{.Status}}  {{.Size}}' | sed 's/^/  /'
    echo "Volumes, which hold the databases:"
    docker volume ls --quiet --filter "$OURS" | sed 's/^/  /'
    echo "Images of this project:"
    docker image ls --filter "$OUR_IMAGES" --format '{{.Repository}}:{{.Tag}}  {{.Size}}' | sed 's/^/  /'
    echo "Images of others that it uses, and perhaps other projects, too:"
    show_foreign_images
fi

if ! $remove; then
    echo "Nothing was removed. To remove it: scripts/cleanup.sh --remove"
    exit 0
fi

echo
echo "Removing:"
built | xargs -0 --no-run-if-empty rm -rf --
if $have_docker; then
    docker ps --all --quiet --filter "$OURS" | xargs --no-run-if-empty docker rm --force --volumes
    docker volume ls --quiet --filter "$OURS" | xargs --no-run-if-empty docker volume rm
    docker network ls --quiet --filter "$OURS" | xargs --no-run-if-empty docker network rm
    docker image ls --quiet --filter "$OUR_IMAGES" | sort -u | xargs --no-run-if-empty docker image rm --force
    if $base_images; then
        foreign_images | while read -r name; do
            if docker image inspect "$name" >/dev/null 2>&1; then
                docker image rm "$name" || echo "$name stays"
            fi
        done
    fi
    # What Maven has downloaded for the images. The other parts of the cache do not say which project they belong to.
    docker buildx prune --force --filter 'description~=adnet-maven' >/dev/null
    echo "Docker keeps a cache of all builds of all projects, $(docker buildx du | awk '$1 == "Total:" { print $2 }') now."
    echo "'docker builder prune' empties it. Then the next build of any project takes longer."
fi
echo "Done. This folder itself can go when the project is safe somewhere else."
