package com.orderflow.order.web.dto;

import com.orderflow.order.dashboard.DailyOrderStat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** @param refreshedAt when the figures were computed; null when there are no orders in the window */
public record DashboardResponse(Instant refreshedAt, List<Day> days) {

    public record Day(LocalDate day, String status, long orders, BigDecimal amount) {
    }

    public static DashboardResponse from(List<DailyOrderStat> stats) {
        return new DashboardResponse(
                stats.isEmpty() ? null : stats.get(0).refreshedAt(),
                stats.stream().map(s -> new Day(s.day(), s.status(), s.orders(), s.amount())).toList());
    }
}
