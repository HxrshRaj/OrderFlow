package com.orderflow.order.dashboard;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Keeps the dashboard's materialised view fresh. Disabled in tests, which refresh explicitly. */
@Component
@ConditionalOnProperty(name = "order.dashboard.refresh-enabled", havingValue = "true", matchIfMissing = true)
public class DashboardRefresher {

    private final OrderDashboardRepository dashboard;

    public DashboardRefresher(OrderDashboardRepository dashboard) {
        this.dashboard = dashboard;
    }

    @Scheduled(fixedDelayString = "${order.dashboard.refresh-interval:PT10M}")
    public void refresh() {
        dashboard.refresh();
    }
}
