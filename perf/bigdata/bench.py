#!/usr/bin/env python3
"""Before/after timings of OrderFlow's heaviest queries on the local big-data stack.

    python perf/bigdata/bench.py [--runs 5] [--out docs/perf-results.json]

"Before" runs the old query with the indexes as they were before this work (V1-V2 for orders,
V1-V3 for inventory); "after" runs the query the services use now, with today's indexes. The old
index set is recreated inside a transaction that is rolled back, so the database is left alone.
Every number is PostgreSQL's own execution time from EXPLAIN (ANALYZE); one warm-up run is
discarded and the median of the rest is reported. Network and Java time are not included.
"""
import argparse
import json
import statistics
import subprocess

COMPOSE = ["docker", "compose", "-p", "orderflow-big", "-f", "docker-compose.yml", "-f", "docker-compose.bigdata.yml"]
DBS = {"order": ("order-db", "orders", "order_db"), "inventory": ("inventory-db", "inventory", "inventory_db")}

OLD_INDEXES = {
    "order": """
        DROP INDEX idx_orders_customer_created, idx_orders_created, idx_orders_status_created,
                   idx_orders_sold, idx_order_item_sku_order;
        CREATE INDEX idx_orders_customer ON orders (customer_id);
        CREATE INDEX idx_orders_status ON orders (status);""",
    "inventory": "DROP INDEX idx_inventory_item_sku_trgm, idx_inventory_item_name;",
}


def psql(db, sql):
    service, user, name = DBS[db]
    done = subprocess.run(COMPOSE + ["exec", "-T", service, "psql", "-U", user, "-d", name, "-qAtX", "-v", "ON_ERROR_STOP=1"],
                          input=sql, capture_output=True, text=True, encoding="utf-8")
    if done.returncode:
        raise SystemExit(done.stderr)
    return done.stdout


def nodes(plan):
    yield plan
    for child in plan.get("Plans", []):
        yield from nodes(child)


def measure(db, query, runs, setup=""):
    explain = f"EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) {query};\n"
    marked = "".join(f"SELECT '@@';\n{explain}" for _ in range(runs + 1))
    out = psql(db, f"BEGIN;\n{setup}\n{marked}ROLLBACK;")
    results = [json.loads(part)[0] for part in out.split("@@\n")[1:]]
    timed = results[1:]
    plan = results[-1]["Plan"]
    how = []
    for node in nodes(plan):
        if "Scan" in node["Node Type"] and node["Node Type"] != "CTE Scan":
            label = node["Node Type"] + " " + (node.get("Index Name") or node.get("Relation Name") or "")
            if label.strip() not in how:
                how.append(label.strip())
    return {"median_ms": round(statistics.median(r["Execution Time"] for r in timed), 3),
            "min_ms": round(min(r["Execution Time"] for r in timed), 3),
            "max_ms": round(max(r["Execution Time"] for r in timed), 3),
            "buffers": plan["Shared Hit Blocks"] + plan["Shared Read Blocks"], "scans": how}


def cases():
    customer = psql("order", "SELECT customer_id FROM orders GROUP BY 1 ORDER BY count(*) DESC, 1 LIMIT 1").strip()
    seed = psql("order", "SELECT sku FROM order_item GROUP BY 1 ORDER BY count(*) DESC, 1 OFFSET 100 LIMIT 1").strip()
    depth = 500_000
    at, oid = psql("order", f"SELECT created_at, id FROM orders ORDER BY created_at DESC, id DESC OFFSET {depth - 1} LIMIT 1").strip().split("|")
    ok = "o.status IN ('CONFIRMED', 'SHIPPED')"
    score = """SELECT p.candidate AS sku, SUM(p.co::float8 / (sa.n + sc.n - p.co)) AS score, SUM(p.co) AS co
                 FROM pairs p JOIN sku_orders sa ON sa.sku = p.seed JOIN sku_orders sc ON sc.sku = p.candidate
                GROUP BY p.candidate ORDER BY score DESC, co DESC, p.candidate LIMIT 5"""
    old_reco = f"""WITH eligible AS (SELECT DISTINCT oi.order_fk, oi.sku FROM order_item oi JOIN orders o ON o.id = oi.order_fk WHERE {ok}),
        sku_orders AS (SELECT sku, COUNT(*) AS n FROM eligible GROUP BY sku),
        pairs AS (SELECT a.sku AS seed, b.sku AS candidate, COUNT(*) AS co FROM eligible a JOIN eligible b ON b.order_fk = a.order_fk AND b.sku <> a.sku
                   WHERE a.sku IN ('{seed}') AND b.sku NOT IN ('{seed}') GROUP BY a.sku, b.sku HAVING COUNT(*) >= 2) {score}"""
    new_reco = f"""WITH seed_orders AS (SELECT DISTINCT oi.sku AS seed, oi.order_fk FROM order_item oi JOIN orders o ON o.id = oi.order_fk
                                         WHERE oi.sku IN ('{seed}') AND {ok}),
        seed_counts AS (SELECT seed, COUNT(*) AS n FROM seed_orders GROUP BY seed),
        pairs AS (SELECT s.seed, b.sku AS candidate, COUNT(DISTINCT b.order_fk) AS co FROM seed_orders s JOIN order_item b ON b.order_fk = s.order_fk
                   WHERE b.sku NOT IN ('{seed}') GROUP BY s.seed, b.sku HAVING COUNT(DISTINCT b.order_fk) >= 2)
        SELECT p.candidate, p.co, c.n FROM pairs p JOIN seed_counts c ON c.seed = p.seed"""
    counts = f"SELECT oi.sku, COUNT(DISTINCT oi.order_fk) FROM order_item oi JOIN orders o ON o.id = oi.order_fk WHERE {ok} GROUP BY oi.sku"

    def search(text, ts, match):
        return f"""SELECT i.* FROM inventory_item i
             WHERE (to_tsvector('simple', i.name) @@ to_tsquery('simple', '{ts}') OR {match} OR lower(i.sku) LIKE '%{text.replace(" ", "-")}%')
             ORDER BY (ts_rank(to_tsvector('simple', i.name), to_tsquery('simple', '{ts}')) * 2 + word_similarity('{text}', i.name)) DESC, i.name LIMIT 20"""

    page = "SELECT id, created_at FROM orders"
    newest = "ORDER BY created_at DESC, id DESC"
    threshold = "SET LOCAL pg_trgm.word_similarity_threshold = 0.55;"
    return [
        ("Customer's newest 20 orders", "order", f"{page} WHERE customer_id = '{customer}' {newest} LIMIT 20", None, ""),
        ("Newest 20 SHIPPED orders", "order", f"{page} WHERE status = 'SHIPPED' {newest} LIMIT 20", None, ""),
        (f"20 orders at depth {depth:,}", "order", f"{page} {newest} OFFSET {depth} LIMIT 20",
         f"{page} WHERE (created_at, id) < ('{at}', {oid}) {newest} LIMIT 20", ""),
        (f"20 orders at depth {depth:,}, OFFSET kept but new index", "order", f"{page} {newest} OFFSET {depth} LIMIT 20", None, ""),
        ("Stale PLACED orders (reconciler)", "order", "SELECT * FROM orders WHERE status = 'PLACED' AND created_at < now() - interval '10 seconds' ORDER BY created_at", None, ""),
        (f"Bought together with {seed}", "order", old_reco, new_reco, ""),
        ("Orders per SKU (now once per 10 minutes, was in every request)", "order", counts, None, ""),
        ("Dashboard, last 30 days", "order",
         """SELECT (created_at AT TIME ZONE 'UTC')::date AS day, status, COUNT(*), SUM(total_amount) FROM orders
             WHERE (created_at AT TIME ZONE 'UTC')::date > (now() AT TIME ZONE 'UTC')::date - 30 GROUP BY 1, 2 ORDER BY 1 DESC, 2""",
         "SELECT day, status, orders, amount FROM daily_order_stats WHERE day > (now() AT TIME ZONE 'UTC')::date - 30 ORDER BY day DESC, status", ""),
        ("Search 'walnut stylus' (specific)", "inventory", search("walnut stylus", "walnut:* & stylus:*", "word_similarity('walnut stylus', i.name) >= 0.55"),
         search("walnut stylus", "walnut:* & stylus:*", "'walnut stylus' <% i.name"), threshold),
        ("Search 'keybord' (typo, broad)", "inventory", search("keybord", "keybord:*", "word_similarity('keybord', i.name) >= 0.55"),
         search("keybord", "keybord:*", "'keybord' <% i.name"), threshold),
        ("First 20 products by name", "inventory", "SELECT * FROM inventory_item ORDER BY name", "SELECT * FROM inventory_item ORDER BY name, id LIMIT 20", ""),
    ]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--runs", type=int, default=5)
    ap.add_argument("--out", default="docs/perf-results.json")
    a = ap.parse_args()
    size = psql("order", "SELECT count(*), (SELECT count(*) FROM order_item), pg_size_pretty(pg_database_size(current_database())) FROM orders").strip().split("|")
    products = psql("inventory", "SELECT count(*) FROM inventory_item").strip()
    print(f"orders={size[0]} order_items={size[1]} products={products} order_db={size[2]}\n")
    rows = []
    for name, db, old, new, setup in cases():
        before = measure(db, old, a.runs, OLD_INDEXES[db])
        after = measure(db, new or old, a.runs, setup)
        rows.append({"query": name, "before": before, "after": after})
        print(f"{name:55} {before['median_ms']:>10.2f} ms -> {after['median_ms']:>9.2f} ms  x{before['median_ms'] / after['median_ms']:.0f}"
              f"\n      before: {', '.join(before['scans'])}\n      after:  {', '.join(after['scans'])}", flush=True)
    with open(a.out, "w", encoding="utf-8", newline="\n") as f:
        json.dump({"orders": int(size[0]), "order_items": int(size[1]), "products": int(products), "order_db_size": size[2],
                   "runs": a.runs, "results": rows}, f, indent=2)
        f.write("\n")


if __name__ == "__main__":
    main()
