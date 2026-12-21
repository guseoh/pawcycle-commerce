package com.pawcycle.backend.commerce.order.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Pure domain policy determining which post-order customer actions are eligible. */
public final class OrderActionPolicy {
  private OrderActionPolicy() {}

  public static boolean canRequestCancellation(
      String orderStatus, String deliveryStatus, boolean hasCancellation) {
    return "PAID".equals(orderStatus)
        && "PREPARING".equals(deliveryStatus)
        && !hasCancellation;
  }

  public static boolean canRequestReturn(
      String deliveryStatus,
      Instant deliveredAt,
      Supplier<Instant> nowSupplier,
      int returnRequestDays,
      boolean hasReturn) {
    if (deliveredAt == null) {
      return false;
    }
    boolean returnWindowOpen =
        !deliveredAt.plus(returnRequestDays, ChronoUnit.DAYS).isBefore(nowSupplier.get());
    return "DELIVERED".equals(deliveryStatus) && returnWindowOpen && !hasReturn;
  }

  public static List<String> availableActions(
      String orderStatus,
      String deliveryStatus,
      Instant deliveredAt,
      Supplier<Instant> nowSupplier,
      int returnRequestDays,
      boolean hasCancellation,
      boolean hasReturn) {
    List<String> actions = new ArrayList<>();
    if (canRequestCancellation(orderStatus, deliveryStatus, hasCancellation)) {
      actions.add("REQUEST_CANCELLATION");
    }
    if (canRequestReturn(
        deliveryStatus, deliveredAt, nowSupplier, returnRequestDays, hasReturn)) {
      actions.add("REQUEST_RETURN");
    }
    return actions;
  }
}
