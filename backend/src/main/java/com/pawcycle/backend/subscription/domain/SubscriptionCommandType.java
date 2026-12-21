package com.pawcycle.backend.subscription.domain;

import java.util.Locale;

public enum SubscriptionCommandType {
  CHANGE_PLAN(true),
  CHANGE_DELIVERY_CYCLE(true),
  RESCHEDULE_NEXT(true),
  SKIP_NEXT(true),
  PAUSE(true),
  RESUME(false),
  CANCEL(false),
  SET_NEXT_DELIVERY_ADDON(true),
  REMOVE_NEXT_DELIVERY_ADDON(false);

  private final boolean blockedWhenScheduleHeld;

  SubscriptionCommandType(boolean blockedWhenScheduleHeld) {
    this.blockedWhenScheduleHeld = blockedWhenScheduleHeld;
  }

  public boolean isBlockedWhenScheduleHeld() {
    return blockedWhenScheduleHeld;
  }

  public static SubscriptionCommandType fromExternalValue(String command) {
    String normalized = command.toUpperCase(Locale.ROOT).replace('-', '_');
    try {
      return valueOf(normalized);
    } catch (IllegalArgumentException exception) {
      throw new SubscriptionFailure(SubscriptionFailure.Kind.NOT_FOUND,
          "SUBSCRIPTION_NOT_FOUND", "Subscription을 찾을 수 없습니다.");
    }
  }
}
