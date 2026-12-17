#!/bin/sh
# Runs run.py where there is a screen: in a container, as you. Everything in it ends with it.
set -eu
here=$(cd "$(dirname "$0")/.." && pwd)
cache=${OVERLOBBY_SMOKE_CACHE:-$HOME/.cache/overlobby-smoke}
shots=${OVERLOBBY_SMOKE_SHOTS:-$cache/shots}
mkdir -p "$cache" "$shots"
docker build -q -t overlobby-mc-smoke "$here/smoke" >/dev/null
exec docker run --rm --init --shm-size 1g --user "$(id -u):$(id -g)" \
    -v "$here:$here:ro" -v "$cache:$cache" -v "$shots:$shots" -v "$HOME/.jdks:$HOME/.jdks:ro" \
    -e "OVERLOBBY_SMOKE_CACHE=$cache" -e "OVERLOBBY_JDKS=$HOME/.jdks" -e PYTHONDONTWRITEBYTECODE=1 \
    overlobby-mc-smoke python3 -u "$here/smoke/run.py" "$@" --shots "$shots"
