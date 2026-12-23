package com.orderflow.order.dashboard;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** One row of the {@code daily_order_stats} materialised view. */
public record DailyOrderStat(LocalDate day, String status, long orders, BigDecimal amount, Instant refreshedAt) {
}
