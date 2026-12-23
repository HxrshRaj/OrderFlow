package com.orderflow.order.dashboard;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;

@Repository
public class OrderDashboardRepository {

    private final JdbcTemplate jdbc;

    public OrderDashboardRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The last {@code days} UTC days including today, newest first. */
    public List<DailyOrderStat> dailyStats(int days) {
        return jdbc.query("""
                SELECT day, status, orders, amount, refreshed_at
                  FROM daily_order_stats
                 WHERE day > (now() AT TIME ZONE 'UTC')::date - ?
                 ORDER BY day DESC, status
                """,
                (rs, i) -> new DailyOrderStat(rs.getObject("day", LocalDate.class), rs.getString("status"),
                        rs.getLong("orders"), rs.getBigDecimal("amount"),
                        rs.getTimestamp("refreshed_at").toInstant()),
                days);
    }

    public void refresh() {
        jdbc.execute("REFRESH MATERIALIZED VIEW CONCURRENTLY daily_order_stats");
    }
}
