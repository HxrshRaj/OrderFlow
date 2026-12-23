-- Indexes for the queries that slow down first as orders grow. Before/after timings on 1M
-- orders: docs/PERFORMANCE.md.

-- "This customer's orders, newest first" and its keyset pages: filter and sort from one index.
CREATE INDEX idx_orders_customer_created ON orders (customer_id, created_at DESC, id DESC);
-- Newest-first listing across customers, with and without a status filter. The status index also
-- serves the reconciler, which polls for old PLACED orders every few seconds.
CREATE INDEX idx_orders_created ON orders (created_at DESC, id DESC);
CREATE INDEX idx_orders_status_created ON orders (status, created_at DESC, id DESC);
-- Recommendations only count orders that were really sold. This partial index answers "was this
-- order sold?" without visiting the orders table.
CREATE INDEX idx_orders_sold ON orders (id) WHERE status IN ('CONFIRMED', 'SHIPPED');
-- "Bought together": every order containing a SKU, without reading the table.
CREATE INDEX idx_order_item_sku_order ON order_item (sku, order_fk);

-- Now leading columns of the composite indexes above.
DROP INDEX idx_orders_customer;
DROP INDEX idx_orders_status;

-- Dashboard: orders and revenue per UTC day and status. Refreshed on a timer by DashboardRefresher.
CREATE MATERIALIZED VIEW daily_order_stats AS
SELECT (created_at AT TIME ZONE 'UTC')::date AS day,
       status,
       COUNT(*)          AS orders,
       SUM(total_amount) AS amount,
       now()             AS refreshed_at
  FROM orders
 GROUP BY 1, 2;

-- REFRESH ... CONCURRENTLY (readers are never blocked) needs a unique index.
CREATE UNIQUE INDEX uq_daily_order_stats ON daily_order_stats (day, status);
