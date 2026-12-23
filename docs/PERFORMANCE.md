# Performance at a million orders

These numbers come from one laptop, not the live demo. The live site keeps its small data set. All timings below are server-side times from `EXPLAIN (ANALYZE, BUFFERS)` or k6, measured on 23 December 2026.

| | |
|---|---|
| Data | 1,000,128 orders, 2,348,725 order lines, 100,040 products, about 185,000 customers |
| Order database size | 782 MB at the time of the query benchmark |
| Machine | Windows 11 laptop, Docker Desktop with 12 CPUs and 7.6 GB of memory, PostgreSQL 16 |

A free 0.5 GB Postgres (such as Neon's) can't hold this much data, so the run is local only.

## Queries, before and after

Median of 5 runs with a warm cache, in milliseconds. "Before" uses the old indexes and the old SQL. "After" uses the new ones.

| Query | Before | After | Plan before | Plan after |
|---|---:|---:|---|---|
| Customer's newest 20 orders | 24.1 | 0.09 | Bitmap Heap Scan orders, Bitmap Index Scan idx_orders_customer | Index Only Scan idx_orders_customer_created |
| Newest 20 SHIPPED orders | 143 | 0.36 | Seq Scan orders | Index Only Scan idx_orders_status_created |
| 20 orders at depth 500,000 | 452 | 0.08 | Seq Scan orders | Index Only Scan idx_orders_created |
| 20 orders at depth 500,000, OFFSET kept but new index | 434 | 156 | Seq Scan orders | Index Only Scan idx_orders_created |
| Stale PLACED orders (reconciler) | 1.7 | 1.1 | Index Scan idx_orders_status | Index Scan idx_orders_status_created |
| Bought together with BIG-0000106 | 8,115 | 11.8 | Index Scan idx_order_item_order, Index Scan orders_pkey, Subquery Scan | Index Only Scan idx_order_item_sku_order, Index Only Scan idx_orders_sold, Index Scan idx_order_item_order, Subquery Scan |
| Orders per SKU (now once per 10 minutes, was in every request) | 3,756 | 3,730 | Seq Scan order_item, Seq Scan orders | Seq Scan order_item, Index Only Scan idx_orders_sold |
| Dashboard, last 30 days | 163 | 0.55 | Seq Scan orders | Bitmap Heap Scan daily_order_stats, Bitmap Index Scan uq_daily_order_stats |
| Search 'walnut stylus' (specific) | 570 | 45.5 | Seq Scan inventory_item | Bitmap Heap Scan inventory_item, Bitmap Index Scan idx_inventory_item_name_fts, Bitmap Index Scan idx_inventory_item_name_trgm, Bitmap Index Scan idx_inventory_item_sku_trgm |
| Search 'keybord' (typo, broad) | 520 | 64.1 | Seq Scan inventory_item | Bitmap Heap Scan inventory_item, Bitmap Index Scan idx_inventory_item_name_fts, Bitmap Index Scan idx_inventory_item_name_trgm, Bitmap Index Scan idx_inventory_item_sku_trgm |
| First 20 products by name | 270 | 0.20 | Seq Scan inventory_item | Index Scan idx_inventory_item_name |

Full results, with minimum, maximum and buffer counts, are in [`perf-results.json`](perf-results.json).

## What changed

- **Composite indexes** match how orders are listed: `(customer_id, created_at, id)`, `(status, created_at, id)` and `(created_at, id)`. A page finds its order ids in the index alone, and that is the step timed above. The orders themselves are then loaded by id.
- **Keyset pagination** (`GET /api/v1/orders/page`, `GET /api/v1/inventory/page`) remembers the last row instead of counting past it. The new index alone doesn't fix deep pages: `OFFSET 500000` still has to walk 500,000 entries. The cursor makes page 25,000 as fast as page 1.
- **A partial index**, `idx_orders_sold`, holds only confirmed and shipped orders. Recommendations use it to check whether an order was sold without reading the orders table.
- **A materialised view**, `daily_order_stats`, answers the dashboard (`GET /api/v1/orders/dashboard`). It refreshes every 10 minutes with `REFRESH ... CONCURRENTLY`, so its figures can be up to 10 minutes old. The response says when they were computed.
- **Search** uses an indexable trigram operator (`<%`) instead of calling the similarity function on every row.
- **Recommendations** no longer count orders for the whole catalogue on every request. See below.

One change didn't pay off much: the reconciler's search for stale orders was already fast, and barely moved.

## Load test

k6, 30 virtual users for about a minute, everything on the same laptop. The mix is mostly reads (order lists, search, product pages, recommendations, dashboard) with about 10% new orders, and each new order must come back `CONFIRMED`.

**12,002 requests, 185 per second, 0 failed. All 1,068 orders were confirmed.**

| Request | Count | p50 | p95 | p99 | Max |
|---|---:|---:|---:|---:|---:|
| **All** | 12,002 | 42 ms | 571 ms | 991 ms | 4.33 s |
| Customer's orders | 2,601 | 22 ms | 77 ms | 163 ms | 949 ms |
| Orders by status, with next page | 3,106 | 21 ms | 71 ms | 130 ms | 769 ms |
| Dashboard | 556 | 11 ms | 36 ms | 125 ms | 291 ms |
| Product | 2,096 | 101 ms | 258 ms | 375 ms | 1.90 s |
| Place order | 1,068 | 208 ms | 385 ms | 541 ms | 2.61 s |
| Recommendations | 495 | 21 ms | 171 ms | 1.96 s | 3.01 s |
| Search | 2,079 | 400 ms | 984 ms | 1.31 s | 2.36 s |

The overall maximum includes the single warm-up request that fills the recommendation cache, about 4 s. k6 counts it in "All".

### The first run failed, and why

With the indexes and views in place, but recommendations still doing all their work per request, the same test managed **8.8 requests per second with a p99 of 45 s**. 19 of 44 orders were not confirmed. Every recommendation request counted the orders of all 100,000 products, which took seconds and kept the database busy for everyone else.

The fix splits the work. Finding what shares an order with a product stays live and takes about 12 ms. The per-product order counts, which take about 4 s and hardly change, are now kept in memory for 10 minutes (`recommendations.counts-ttl`).

## Known limits

- Search is now the slowest read, and a common word is the worst case because it matches thousands of products.
- Each order-service instance keeps its own counts. The first recommendation after a restart waits about 4 s at this size. Later refreshes make one request wait while the others use the old counts.
- The load generator, both services and both databases shared one laptop, so these figures say nothing about a real deployment.
- The reconciler is switched off in this stack, because the seeded `PLACED` orders have no stock held for them.

## Run it yourself

You need Docker, Python 3 and about 3 GB of disk.

```bash
docker compose -p orderflow-big -f docker-compose.yml -f docker-compose.bigdata.yml up -d --build --wait
perf/bigdata/seed.sh                 # 1M orders, 100k products; or: seed.sh 100000 10000 20000
python perf/bigdata/bench.py         # before/after timings, writes docs/perf-results.json
perf/bigdata/load.sh                 # k6 in Docker; VUS=30 HOLD=50s by default
docker compose -p orderflow-big -f docker-compose.yml -f docker-compose.bigdata.yml down -v
```
