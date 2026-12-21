package com.pawcycle.backend.commerce.delivery.domain;

/** Canonical delivery lifecycle statuses persisted in {@code deliveries.status}. */
public enum DeliveryStatus {
  PREPARING,
  SHIPPED,
  DELIVERED,
  FAILED,
  CANCELLED
}
