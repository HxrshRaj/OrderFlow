package com.orderflow.order.service;

import com.orderflow.order.domain.Order;

import java.util.List;

/** @param nextCursor null on the last page */
public record OrderPage(List<Order> orders, String nextCursor) {
}
