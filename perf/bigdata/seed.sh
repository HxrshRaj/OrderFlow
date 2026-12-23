#!/usr/bin/env bash
# Load the big data set into the local "orderflow-big" stack. Never point this at the live demo.
#   perf/bigdata/seed.sh [orders] [products] [customers]
set -euo pipefail
cd "$(dirname "$0")/../.."
ORDERS=${1:-1000000}; PRODUCTS=${2:-100000}; CUSTOMERS=${3:-200000}
dc() { docker compose -p orderflow-big -f docker-compose.yml -f docker-compose.bigdata.yml "$@"; }
dc exec -T inventory-db psql -q -U inventory -d inventory_db -v products="$PRODUCTS" < perf/bigdata/seed_inventory.sql
dc exec -T order-db psql -q -U orders -d order_db -v orders="$ORDERS" -v products="$PRODUCTS" -v customers="$CUSTOMERS" \
  < perf/bigdata/seed_orders.sql
