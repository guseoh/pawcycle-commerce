package com.pawcycle.backend.commerce.payment.application;

import com.pawcycle.backend.commerce.delivery.application.DeliveryService;
import com.pawcycle.backend.commerce.inventory.application.InventoryService;
import com.pawcycle.backend.commerce.membership.application.MembershipReevaluationService;
import com.pawcycle.backend.commerce.notification.application.NotificationService;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Single authoritative settlement helper for shared post-payment success side effects across
 * normal confirmation, admin reconciliation, and recurring billing charges.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class OrderPaymentSettlementService {
  private final InventoryService inventoryService;
  private final DeliveryService deliveryService;
  private final MembershipReevaluationService membershipReevaluation;
  private final NotificationService notificationService;

  public OrderPaymentSettlementService(
      InventoryService inventoryService,
      DeliveryService deliveryService,
      MembershipReevaluationService membershipReevaluation,
      NotificationService notificationService) {
    this.inventoryService = inventoryService;
    this.deliveryService = deliveryService;
    this.membershipReevaluation = membershipReevaluation;
    this.notificationService = notificationService;
  }

  public record SettledItem(long skuId, int quantity) {}

  public void deductInventory(List<SettledItem> items, long paymentId) {
    for (SettledItem item : items) {
      inventoryService.deduct(item.skuId(), item.quantity(), paymentId);
    }
  }

  public void finalizeOrderPaidSideEffects(long orderId, long memberId) {
    deliveryService.createPreparing(orderId);
    notificationService.create(memberId, "ORDER_PAID", "ORDER", orderId);
    // Deferred re-evaluation avoids first-row membership deadlocks inside the payment TX (PAYMENT-MEMBERSHIP-001).
    membershipReevaluation.request(memberId);
  }
}
