#!/usr/bin/env bash
# k6 load test against the local "orderflow-big" stack, from inside its Docker network.
#   VUS=30 HOLD=50s perf/bigdata/load.sh
set -euo pipefail
cd "$(dirname "$0")"
MSYS_NO_PATHCONV=1 docker run --rm -i --network orderflow-big_default \
  -e VUS="${VUS:-30}" -e HOLD="${HOLD:-50s}" grafana/k6:latest run --quiet - < load.js
