package com.pawcycle.backend.commerce.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pawcycle.backend.commerce.delivery.domain.DeliveryEntity;
import com.pawcycle.backend.commerce.inventory.persistence.InventoryEntity;
import com.pawcycle.backend.commerce.payment.domain.PaymentEntity;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;

class OrderAndDeliveryDomainTests {

  @Test
  void orderEntityRejectsInvalidStateTransitions() {
    LocalDateTime now = LocalDateTime.of(2026, 12, 21, 5, 0);
    CommerceOrderEntity order =
        new CommerceOrderEntity(
            "O-1",
            1L,
            BigDecimal.valueOf(10000),
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            BigDecimal.valueOf(10000),
            "홍길동",
            "010-1234-5678",
            "06236",
            "서울시 강남구",
            "101호",
            now);

    order.markExpired();
    assertThat(order.getStatus()).isEqualTo("EXPIRED");
    assertThatThrownBy(() -> order.markPaid(now))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("EXPIRED")
        .hasMessageContaining("PAID");
  }

  @Test
  void deliveryEntityEnforcesExpectedFromStatusOnTransition() {
    LocalDateTime now = LocalDateTime.of(2026, 12, 21, 5, 0);
    DeliveryEntity delivery = new DeliveryEntity(1L, now);

    assertThatThrownBy(() -> delivery.transition("SHIPPED", "DELIVERED", null, now))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("PREPARING")
        .hasMessageContaining("SHIPPED");

    delivery.ship("CJ", "123456", now);
    delivery.transition("SHIPPED", "DELIVERED", null, now);
    assertThat(delivery.getStatus()).isEqualTo("DELIVERED");
    assertThat(delivery.getDeliveredAt()).isEqualTo(now);
  }

  @Test
  void orderActionPolicyEnforcesCancellationAndReturnWindowLazily() {
    Instant deliveredAt = Instant.parse("2026-12-15T00:00:00Z");
    Instant withinWindow = deliveredAt.plus(7, ChronoUnit.DAYS);
    Instant afterWindow = deliveredAt.plus(8, ChronoUnit.DAYS);

    assertThat(
            OrderActionPolicy.availableActions(
                "PAID", "PREPARING", null, () -> { throw new AssertionError("clock should not be sampled"); }, 7, false, false))
        .containsExactly("REQUEST_CANCELLATION");
    assertThat(
            OrderActionPolicy.availableActions("PAID", "PREPARING", null, () -> withinWindow, 7, true, false))
        .isEmpty();
    assertThat(
            OrderActionPolicy.availableActions("PAID", "DELIVERED", deliveredAt, () -> withinWindow, 7, false, false))
        .containsExactly("REQUEST_RETURN");
    assertThat(
            OrderActionPolicy.availableActions("PAID", "DELIVERED", deliveredAt, () -> afterWindow, 7, false, false))
        .isEmpty();
    assertThat(
            OrderActionPolicy.availableActions("PAID", "DELIVERED", deliveredAt, () -> withinWindow, 7, false, true))
        .isEmpty();
  }

  @Test
  void paymentEntityRejectsInvalidStateTransitions() {
    LocalDateTime now = LocalDateTime.of(2026, 12, 21, 5, 0);
    PaymentEntity payment =
        new PaymentEntity(1L, BigDecimal.valueOf(10000), "TOSS-1", "READY", now, now.plusMinutes(30));

    assertThatThrownBy(() -> payment.markSucceeded("pk-1", now))
        .isInstanceOf(IllegalStateException.class);
    payment.markProcessing("pk-1");
    payment.markSucceeded("pk-1", now);
    assertThatThrownBy(() -> payment.markFailed(now))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void inventoryEntityGuardsAgainstNonPositiveOrNegativeStock() {
    InventoryEntity inventory = new InventoryEntity(10L);
    inventory.adjust(5);

    assertThatThrownBy(() -> inventory.deduct(0)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> inventory.deduct(1)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> inventory.adjust(-6)).isInstanceOf(IllegalStateException.class);
    inventory.adjust(-5);
    assertThat(inventory.availableQuantity()).isZero();
  }
}
