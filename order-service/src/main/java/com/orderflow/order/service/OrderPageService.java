package com.orderflow.order.service;

import com.orderflow.order.domain.Order;
import com.orderflow.order.domain.OrderStatus;
import com.orderflow.order.repository.OrderRepository;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Newest-first order listing with keyset pagination. Each page starts at the previous page's
 * last {@code (created_at, id)}, so PostgreSQL seeks straight to it in the index; OFFSET would
 * read and discard every earlier row. Orders placed while someone is paging never shift or
 * duplicate later pages.
 */
@Service
public class OrderPageService {

    static final int MAX_LIMIT = 100;

    private final NamedParameterJdbcTemplate jdbc;
    private final OrderRepository orders;

    public OrderPageService(NamedParameterJdbcTemplate jdbc, OrderRepository orders) {
        this.jdbc = jdbc;
        this.orders = orders;
    }

    @Transactional(readOnly = true)
    public OrderPage page(String customerId, OrderStatus status, String cursor, int limit) {
        int bounded = Math.min(Math.max(limit, 1), MAX_LIMIT);
        // Only the filters in use go into the SQL, so each combination gets its own index-friendly plan.
        StringBuilder sql = new StringBuilder("SELECT id, created_at FROM orders WHERE true");
        MapSqlParameterSource params = new MapSqlParameterSource("limit", bounded + 1);
        if (customerId != null && !customerId.isBlank()) {
            sql.append(" AND customer_id = :customerId");
            params.addValue("customerId", customerId);
        }
        if (status != null) {
            sql.append(" AND status = :status");
            params.addValue("status", status.name());
        }
        if (cursor != null && !cursor.isBlank()) {
            OrderCursor after = OrderCursor.decode(cursor);
            sql.append(" AND (created_at, id) < (:createdAt, :id)");
            params.addValue("createdAt", Timestamp.from(after.createdAt())).addValue("id", after.id());
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT :limit");

        List<OrderCursor> keys = jdbc.query(sql.toString(), params,
                (rs, i) -> new OrderCursor(rs.getTimestamp("created_at").toInstant(), rs.getLong("id")));
        boolean more = keys.size() > bounded; // the extra row only tells us another page exists
        List<OrderCursor> shown = more ? keys.subList(0, bounded) : keys;
        if (shown.isEmpty()) {
            return new OrderPage(List.of(), null);
        }
        Map<Long, Order> byId = orders.findByIdIn(shown.stream().map(OrderCursor::id).toList()).stream()
                .collect(Collectors.toMap(Order::getId, Function.identity()));
        List<Order> page = shown.stream().map(key -> byId.get(key.id())).toList();
        return new OrderPage(page, more ? shown.get(shown.size() - 1).encode() : null);
    }
}
