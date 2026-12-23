package com.orderflow.order;

import com.orderflow.order.dashboard.OrderDashboardRepository;
import com.orderflow.order.domain.Order;
import com.orderflow.order.domain.OrderStatus;
import com.orderflow.order.repository.OrderRepository;
import com.orderflow.order.service.OrderPage;
import com.orderflow.order.service.OrderPageService;
import com.orderflow.order.support.AbstractPostgresIntegrationTest;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** Keyset pagination, the dashboard view and the N+1 fix, on real PostgreSQL. */
class OrderScaleQueriesIT extends AbstractPostgresIntegrationTest {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    OrderPageService pages;
    @Autowired
    OrderRepository orders;
    @Autowired
    OrderDashboardRepository dashboard;
    @Autowired
    EntityManagerFactory emf;
    @Autowired
    TestRestTemplate http;

    @BeforeEach
    void seed() {
        // Only this test's rows: other tests read the seeded history in the same database.
        jdbc.update("DELETE FROM orders WHERE customer_id IN ('page-cust', 'other-cust')");
        // 25 orders for one customer. Every five share a created_at, so the id tie-break matters.
        for (int i = 0; i < 25; i++) {
            insert("page-cust", i % 5 == 0 ? "SHIPPED" : "CONFIRMED", i, "now() - interval '" + (i / 5) + " hours'");
        }
        insert("other-cust", "PLACED", 100, "now() - interval '1 minute'");
    }

    @AfterEach
    void removeOwnRows() {
        jdbc.update("DELETE FROM orders WHERE customer_id IN ('page-cust', 'other-cust')");
    }

    private void insert(String customer, String status, int n, String createdAt) {
        Long id = jdbc.queryForObject("""
                INSERT INTO orders (order_number, reservation_id, customer_id, status, total_amount, created_at)
                VALUES (?, gen_random_uuid(), ?, ?, 10, date_trunc('hour', %s)) RETURNING id
                """.formatted(createdAt), Long.class, "PAGE-" + n, customer, status);
        jdbc.update("INSERT INTO order_item (order_fk, sku, quantity, unit_price) VALUES (?, 'A', 1, 5), (?, 'B', 1, 5)",
                id, id);
    }

    private List<Order> walk(String customer, OrderStatus status, int limit) {
        List<Order> all = new ArrayList<>();
        String cursor = null;
        do {
            OrderPage page = pages.page(customer, status, cursor, limit);
            all.addAll(page.orders());
            cursor = page.nextCursor();
        } while (cursor != null);
        return all;
    }

    @Test
    void walking_every_page_returns_each_order_once_newest_first() {
        List<Order> all = walk("page-cust", null, 7);

        List<String> expected = jdbc.queryForList("SELECT order_number FROM orders WHERE customer_id = 'page-cust' "
                + "ORDER BY created_at DESC, id DESC", String.class);
        assertThat(all).extracting(Order::getOrderNumber).containsExactlyElementsOf(expected);
        assertThat(all).allSatisfy(order -> assertThat(order.getItems()).hasSize(2));
    }

    @Test
    void an_exact_multiple_of_the_page_size_ends_without_an_empty_page() {
        OrderPage first = pages.page("page-cust", null, null, 25);
        assertThat(first.orders()).hasSize(25);
        assertThat(first.nextCursor()).isNull();
    }

    @Test
    void filters_by_status_and_spans_customers_without_a_customer_filter() {
        assertThat(walk("page-cust", OrderStatus.SHIPPED, 2)).hasSize(5);
        assertThat(walk(null, null, 10)).hasSize(jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class))
                .extracting(Order::getCustomerId).contains("page-cust", "other-cust");
    }

    @Test
    void an_order_placed_while_paging_does_not_shift_the_next_page() {
        OrderPage first = pages.page("page-cust", null, null, 10);
        insert("page-cust", "CONFIRMED", 999, "now() + interval '1 hour'");
        OrderPage second = pages.page("page-cust", null, first.nextCursor(), 10);
        assertThat(second.orders()).doesNotContainAnyElementsOf(first.orders()).hasSize(10);
    }

    @Test
    void a_malformed_cursor_is_a_400() {
        assertThat(http.getForEntity("/api/v1/orders/page?cursor=nonsense", String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void listing_a_customers_orders_loads_all_items_in_one_query() {
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        stats.clear();
        assertThat(orders.findByCustomerIdOrderByCreatedAtDesc("page-cust")).hasSize(25);
        assertThat(stats.getPrepareStatementCount()).isEqualTo(1);
    }

    @Test
    void stale_placed_lookup_finds_only_placed_orders_before_the_cutoff() {
        assertThat(orders.findStalePlaced(Instant.now().plusSeconds(60)))
                .allSatisfy(order -> assertThat(order.getStatus()).isEqualTo(OrderStatus.PLACED))
                .extracting(Order::getOrderNumber).contains("PAGE-100");
        assertThat(orders.findStalePlaced(Instant.EPOCH)).isEmpty();
    }

    @Test
    void dashboard_matches_the_orders_table_after_a_refresh() {
        dashboard.refresh();
        Map<?, ?> body = http.getForObject("/api/v1/orders/dashboard?days=730", Map.class);
        List<Map<?, ?>> days = (List<Map<?, ?>>) body.get("days");
        assertThat(body.get("refreshedAt")).isNotNull();
        String window = " FROM orders WHERE (created_at AT TIME ZONE 'UTC')::date > (now() AT TIME ZONE 'UTC')::date - 730";
        assertThat(days.stream().mapToInt(d -> (Integer) d.get("orders")).sum())
                .isEqualTo(jdbc.queryForObject("SELECT COUNT(*)" + window, Integer.class));
        assertThat(days.stream().mapToDouble(d -> ((Number) d.get("amount")).doubleValue()).sum())
                .isCloseTo(jdbc.queryForObject("SELECT SUM(total_amount)" + window, Double.class), within(0.01));
    }
}
