package com.pawcycle.backend.commerce.order.domain;

/** Canonical order lifecycle statuses persisted in {@code orders.status}. */
public enum OrderStatus {
  PAYMENT_PENDING,
  PAID,
  PAYMENT_FAILED,
  PAYMENT_ACTION_REQUIRED,
  EXPIRED
}
