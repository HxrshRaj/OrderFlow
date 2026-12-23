package com.orderflow.order.recommendation;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Item-to-item "bought together" recommendations. Only CONFIRMED and SHIPPED orders count:
 * rejected, cancelled and not-yet-held orders are not evidence of what people buy.
 *
 * <p>Two inputs with very different costs. Which SKUs share orders with the seeds is read live
 * from the indexes. How many orders contain <em>each</em> SKU needs the whole order history
 * (seconds at a million orders) but barely changes from one minute to the next, so those counts
 * are kept in memory for {@code recommendations.counts-ttl} and shared by every request.
 */
@Repository
public class RecommendationRepository {

    /** SKUs that share at least {@code minSupport} orders with a seed, found from the seeds' own orders. */
    private static final String PAIRS = """
            WITH seed_orders AS (
                SELECT DISTINCT oi.sku AS seed, oi.order_fk
                  FROM order_item oi
                  JOIN orders o ON o.id = oi.order_fk
                 WHERE oi.sku IN (:seeds) AND o.status IN ('CONFIRMED', 'SHIPPED')
            ),
            seed_counts AS (
                SELECT seed, COUNT(*) AS n FROM seed_orders GROUP BY seed
            ),
            pairs AS (
                SELECT s.seed, b.sku AS candidate, COUNT(DISTINCT b.order_fk) AS co
                  FROM seed_orders s
                  JOIN order_item b ON b.order_fk = s.order_fk
                 WHERE b.sku NOT IN (:seeds)
                 GROUP BY s.seed, b.sku
                HAVING COUNT(DISTINCT b.order_fk) >= :minSupport
            )
            SELECT p.candidate, p.co, c.n AS seed_orders
              FROM pairs p
              JOIN seed_counts c ON c.seed = p.seed
            """;

    private static final String ORDERS_PER_SKU = """
            SELECT oi.sku, COUNT(DISTINCT oi.order_fk) AS n
              FROM order_item oi
              JOIN orders o ON o.id = oi.order_fk
             WHERE o.status IN ('CONFIRMED', 'SHIPPED')
             GROUP BY oi.sku
            """;

    private record Pair(String candidate, long together, long seedOrders) {
    }

    private record SkuCount(String sku, long orders) {
    }

    /** @param mostOrdered every SKU, most-ordered first */
    private record Counts(Map<String, Long> bySku, List<SkuCount> mostOrdered, long loadedAtNanos) {
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final long ttlNanos;
    private final ReentrantLock reloading = new ReentrantLock();
    private volatile Counts counts;

    public RecommendationRepository(NamedParameterJdbcTemplate jdbc,
                                    @Value("${recommendations.counts-ttl:PT10M}") Duration ttl) {
        this.jdbc = jdbc;
        this.ttlNanos = ttl.toNanos();
    }

    /** Ranked by Jaccard similarity summed over the seeds. {@code seeds} must be non-empty. */
    public List<Recommendation> boughtTogether(Collection<String> seeds, int minSupport, int limit) {
        List<Pair> pairs = jdbc.query(PAIRS,
                new MapSqlParameterSource().addValue("seeds", seeds).addValue("minSupport", minSupport),
                (rs, i) -> new Pair(rs.getString("candidate"), rs.getLong("co"), rs.getLong("seed_orders")));
        if (pairs.isEmpty()) {
            return List.of();
        }
        Map<String, Long> ordersPerSku = counts().bySku();
        Map<String, Recommendation> bySku = new HashMap<>();
        for (Pair pair : pairs) {
            // A cached count can lag behind the live pairs, but it can never truly be smaller.
            long candidateOrders = Math.max(ordersPerSku.getOrDefault(pair.candidate(), 0L), pair.together());
            double jaccard = (double) pair.together() / (pair.seedOrders() + candidateOrders - pair.together());
            bySku.merge(pair.candidate(),
                    new Recommendation(pair.candidate(), jaccard, pair.together(), Recommendation.Reason.BOUGHT_TOGETHER),
                    (a, b) -> new Recommendation(a.sku(), a.score() + b.score(),
                            a.coOccurrences() + b.coOccurrences(), a.reason()));
        }
        return bySku.values().stream()
                .sorted(Comparator.comparingDouble(Recommendation::score).reversed()
                        .thenComparing(Comparator.comparingLong(Recommendation::coOccurrences).reversed())
                        .thenComparing(Recommendation::sku))
                .limit(limit)
                .toList();
    }

    /** The most-ordered SKUs overall, leaving out {@code excluded}. */
    public List<Recommendation> popular(Collection<String> excluded, int limit) {
        return counts().mostOrdered().stream()
                .filter(count -> !excluded.contains(count.sku()))
                .limit(limit)
                .map(count -> new Recommendation(count.sku(), 0.0, count.orders(), Recommendation.Reason.POPULAR))
                .toList();
    }

    /** One request reloads expired counts; the others keep using the old ones meanwhile. */
    private Counts counts() {
        Counts current = counts;
        if (isFresh(current)) {
            return current;
        }
        if (current != null && ttlNanos > 0) {
            if (!reloading.tryLock()) {
                return current;
            }
        } else {
            reloading.lock();
        }
        try {
            if (!isFresh(counts)) {
                counts = load();
            }
            return counts;
        } finally {
            reloading.unlock();
        }
    }

    private boolean isFresh(Counts loaded) {
        return loaded != null && System.nanoTime() - loaded.loadedAtNanos() < ttlNanos;
    }

    private Counts load() {
        List<SkuCount> mostOrdered = jdbc.query(ORDERS_PER_SKU,
                        (rs, i) -> new SkuCount(rs.getString("sku"), rs.getLong("n"))).stream()
                .sorted(Comparator.comparingLong(SkuCount::orders).reversed().thenComparing(SkuCount::sku))
                .toList();
        Map<String, Long> bySku = new HashMap<>(mostOrdered.size() * 2);
        mostOrdered.forEach(count -> bySku.put(count.sku(), count.orders()));
        return new Counts(bySku, mostOrdered, System.nanoTime());
    }
}
