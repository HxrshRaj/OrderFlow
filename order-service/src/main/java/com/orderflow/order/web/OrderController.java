package com.orderflow.order.web;

import com.orderflow.order.dashboard.OrderDashboardRepository;
import com.orderflow.order.domain.Order;
import com.orderflow.order.domain.OrderStatus;
import com.orderflow.order.service.OrderPageService;
import com.orderflow.order.service.OrderService;
import com.orderflow.order.web.dto.DashboardResponse;
import com.orderflow.order.web.dto.OrderPageResponse;
import com.orderflow.order.web.dto.OrderResponse;
import com.orderflow.order.web.dto.PlaceOrderRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.List;

@RestController
@RequestMapping("/api/v1/orders")
@Tag(name = "Orders", description = "Order lifecycle")
public class OrderController {

    private final OrderService orderService;
    private final OrderPageService orderPages;
    private final OrderDashboardRepository dashboard;

    public OrderController(OrderService orderService, OrderPageService orderPages,
                           OrderDashboardRepository dashboard) {
        this.orderService = orderService;
        this.orderPages = orderPages;
        this.dashboard = dashboard;
    }

    @PostMapping
    @Operation(summary = "Place an order",
            description = "Always returns 201 with the created order. Inspect `status`: CONFIRMED "
                    + "(stock held), REJECTED (`rejectionReason` explains the shortfall), or PLACED "
                    + "(Inventory was unreachable; the reconciler will retry).")
    public ResponseEntity<OrderResponse> place(@Valid @RequestBody PlaceOrderRequest request,
                                               UriComponentsBuilder uriBuilder) {
        Order order = orderService.placeOrder(request.toCommand());
        URI location = uriBuilder.path("/api/v1/orders/{orderNumber}").build(order.getOrderNumber());
        return ResponseEntity.created(location).body(OrderResponse.from(order));
    }

    @GetMapping("/{orderNumber}")
    @Operation(summary = "Get an order by its number")
    public OrderResponse get(@PathVariable String orderNumber) {
        return OrderResponse.from(orderService.getByNumber(orderNumber));
    }

    @GetMapping
    @Operation(summary = "List a customer's orders, newest first")
    public List<OrderResponse> listForCustomer(@RequestParam String customerId) {
        return orderService.listByCustomer(customerId).stream().map(OrderResponse::from).toList();
    }

    @GetMapping("/page")
    @Operation(summary = "Page through orders, newest first (keyset pagination)",
            description = "Pass `nextCursor` from one response as `cursor` in the next; it is null on the "
                    + "last page. The cost does not grow with depth. `limit` is clamped to 1..100.")
    public OrderPageResponse page(@RequestParam(required = false) String customerId,
                                  @RequestParam(required = false) OrderStatus status,
                                  @RequestParam(required = false) String cursor,
                                  @RequestParam(defaultValue = "20") int limit) {
        return OrderPageResponse.from(orderPages.page(customerId, status, cursor, limit));
    }

    @GetMapping("/dashboard")
    @Operation(summary = "Orders and revenue per UTC day and status",
            description = "Read from a materialised view, so figures are as of `refreshedAt`. `days` is clamped to 1..730.")
    public DashboardResponse dashboard(@RequestParam(defaultValue = "30") int days) {
        return DashboardResponse.from(dashboard.dailyStats(Math.min(Math.max(days, 1), 730)));
    }

    @PostMapping("/{orderNumber}/ship")
    @Operation(summary = "Ship a CONFIRMED order (commits the stock reservation)")
    public OrderResponse ship(@PathVariable String orderNumber) {
        return OrderResponse.from(orderService.ship(orderNumber));
    }

    @PostMapping("/{orderNumber}/cancel")
    @Operation(summary = "Cancel a PLACED or CONFIRMED order (releases any stock hold)")
    public OrderResponse cancel(@PathVariable String orderNumber) {
        return OrderResponse.from(orderService.cancel(orderNumber));
    }
}
