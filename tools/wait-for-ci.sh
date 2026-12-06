#!/usr/bin/env bash
# Wait for CI on a pull request and report the result in one line.
# Usage: tools/wait-for-ci.sh <pr number> [minutes]   (default 25; 0 checks once)
# Exit 0 = green, 1 = red, 2 = not finished.
# It always reads the PR's current head commit, so run it again after pushing a fix.
set -euo pipefail

pr=${1:?usage: tools/wait-for-ci.sh <pr number> [minutes]}
limit=$(( ${2:-25} * 60 ))
repo=repos/gauravkapadia28-dev/guna-app
waited=0

while :; do
  sha=$(gh api "$repo/pulls/$pr" --jq .head.sha)
  state=$(gh api "$repo/commits/$sha/check-runs?per_page=100" --jq '
    [.check_runs[] | {name, status, conclusion}] as $c
    | ($c | map(select(.status == "completed" and .conclusion != "success"
        and .conclusion != "skipped" and .conclusion != "neutral")) | map(.name)) as $bad
    | if ((["detect", "engine", "android"] - ($c | map(.name))) | length) > 0 then "waiting"
      elif ($c | any(.status != "completed")) then "waiting"
      elif ($bad | length) == 0 then "green"
      else "red: " + ($bad | join(", "))
      end')
  case $state in
    green) echo "green (${sha:0:7})"; exit 0 ;;
    red*) echo "$state (${sha:0:7}); the failure log is in the PR comments"; exit 1 ;;
  esac
  if [ "$waited" -ge "$limit" ]; then
    echo "not finished after $(( waited / 60 )) minutes (${sha:0:7})"; exit 2
  fi
  sleep 30
  waited=$(( waited + 30 ))
done
