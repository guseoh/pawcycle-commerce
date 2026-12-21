package com.pawcycle.backend.commerce.payment.domain;

/** Canonical payment lifecycle statuses persisted in {@code payments.status}. */
public enum PaymentStatus {
  READY,
  PROCESSING,
  SUCCEEDED,
  FAILED,
  UNKNOWN
}
