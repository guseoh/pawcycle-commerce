package com.pawcycle.backend.commerce.order.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/** Pure domain policy determining which post-order customer actions are eligible. */
public final class OrderActionPolicy {
  private OrderActionPolicy() {}

  public static boolean canRequestCancellation(
      String orderStatus, String deliveryStatus, boolean hasCancellation, boolean hasReturn) {
    return "PAID".equals(orderStatus)
        && "PREPARING".equals(deliveryStatus)
        && !hasCancellation
        && !hasReturn;
  }

  public static boolean canRequestReturn(
      String deliveryStatus,
      Instant deliveredAt,
      Instant now,
      int returnRequestDays,
      boolean hasReturn,
      boolean hasCancellation) {
    if (!"DELIVERED".equals(deliveryStatus) || deliveredAt == null || hasReturn || hasCancellation) {
      return false;
    }
    return !deliveredAt.plus(returnRequestDays, ChronoUnit.DAYS).isBefore(now);
  }

  public static List<String> availableActions(
      String orderStatus,
      String deliveryStatus,
      Instant deliveredAt,
      Instant now,
      int returnRequestDays,
      boolean hasCancellation,
      boolean hasReturn) {
    List<String> actions = new ArrayList<>();
    if (canRequestCancellation(orderStatus, deliveryStatus, hasCancellation, hasReturn)) {
      actions.add("REQUEST_CANCELLATION");
    }
    if (canRequestReturn(
        deliveryStatus, deliveredAt, now, returnRequestDays, hasReturn, hasCancellation)) {
      actions.add("REQUEST_RETURN");
    }
    return actions;
  }
}
