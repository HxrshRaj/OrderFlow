package com.orderflow.order.repository;

import com.orderflow.order.domain.Order;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface OrderRepository extends JpaRepository<Order, Long> {

    Optional<Order> findByOrderNumber(String orderNumber);

    // The entity graph loads items in the same query; without it every order costs one extra SELECT.
    @EntityGraph(attributePaths = "items")
    List<Order> findByCustomerIdOrderByCreatedAtDesc(String customerId);

    @EntityGraph(attributePaths = "items")
    List<Order> findByIdIn(Collection<Long> ids);

    /** Orders still waiting for a stock decision, oldest first. */
    @EntityGraph(attributePaths = "items")
    @Query("SELECT o FROM Order o WHERE o.status = com.orderflow.order.domain.OrderStatus.PLACED "
            + "AND o.createdAt < :cutoff ORDER BY o.createdAt")
    List<Order> findStalePlaced(@Param("cutoff") Instant cutoff);

    @Query(value = "SELECT nextval('order_number_seq')", nativeQuery = true)
    long nextOrderSequence();
}
