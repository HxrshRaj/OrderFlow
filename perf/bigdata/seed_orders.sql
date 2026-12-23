-- psql -v orders=1000000 -v products=100000 -v customers=200000
-- Synthetic order history over the last two years. Skewed on purpose, like real sales: a few
-- customers and products account for much of the volume, and about a third of the orders buy a
-- product together with its "partner" (the next SKU), so recommendations have a real signal.
\set ON_ERROR_STOP on
SELECT setseed(0.42);
SET work_mem = '128MB';

CREATE TEMP TABLE o AS
SELECT g AS n,
       'cust-' || floor(:customers * power(random(), 3))::int            AS customer_id,
       now() - random() * interval '730 days'                            AS created_at,
       random()                                                          AS s,
       1 + floor(:products * power(random(), 3))::int                    AS p1,
       random() < 0.35                                                   AS with_partner,
       floor(random() * 3)::int                                          AS extras
  FROM generate_series(1, :orders) g;

CREATE TEMP TABLE i AS
SELECT DISTINCT ON (n, p) n, p, 1 + floor(random() * 3)::int AS quantity,
       (199 + (p::bigint * 7919) % 49800)::numeric / 100 AS unit_price
  FROM (SELECT n, p1 AS p FROM o
        UNION ALL SELECT n, 1 + p1 % :products FROM o WHERE with_partner
        UNION ALL SELECT n, 1 + floor(:products * power(random(), 3))::int FROM o, generate_series(1, 2) e WHERE e <= extras) x;

INSERT INTO orders (order_number, reservation_id, customer_id, status, rejection_reason, total_amount, created_at, updated_at)
SELECT 'BIG-' || o.n, gen_random_uuid(), o.customer_id,
       CASE WHEN s < 0.82 THEN 'SHIPPED' WHEN s < 0.90 THEN 'CONFIRMED' WHEN s < 0.97 THEN 'CANCELLED'
            WHEN s < 0.999 THEN 'REJECTED' ELSE 'PLACED' END,
       CASE WHEN s >= 0.97 AND s < 0.999 THEN 'synthetic: insufficient stock' END,
       t.total, o.created_at, o.created_at
  FROM o JOIN (SELECT n, SUM(quantity * unit_price) AS total FROM i GROUP BY n) t USING (n);

INSERT INTO order_item (order_fk, sku, quantity, unit_price)
SELECT orders.id, 'BIG-' || lpad(i.p::text, 7, '0'), i.quantity, i.unit_price
  FROM i JOIN orders ON orders.order_number = 'BIG-' || i.n;

VACUUM ANALYZE orders;
VACUUM ANALYZE order_item;
REFRESH MATERIALIZED VIEW daily_order_stats;
SELECT (SELECT count(*) FROM orders) AS orders, (SELECT count(*) FROM order_item) AS order_items,
       (SELECT count(DISTINCT customer_id) FROM orders) AS customers,
       pg_size_pretty(pg_database_size(current_database())) AS database_size;
