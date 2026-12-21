package com.pawcycle.backend.commerce.billing.application;

import com.pawcycle.backend.common.logging.BusinessEvent;
import com.pawcycle.backend.common.external.ExternalCall;
import com.pawcycle.backend.common.external.ExternalCallFailures;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.pawcycle.backend.commerce.common.error.CommerceException;
import com.pawcycle.backend.commerce.delivery.application.DeliveryService;
import com.pawcycle.backend.commerce.inventory.application.InventoryService;
import com.pawcycle.backend.commerce.membership.application.MembershipReevaluationService;
import com.pawcycle.backend.commerce.notification.application.NotificationService;
import com.pawcycle.backend.commerce.payment.application.OrderPaymentSettlementService;
import com.pawcycle.backend.commerce.payment.application.PaymentReconciliationService;

import com.pawcycle.backend.subscription.persistence.SubscriptionBillingPersistence;
import java.sql.Timestamp;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Executes at most the READY attempt selected at the start of a processor cycle. */
@Service
public class SubscriptionBillingProcessor {
  private static final Logger log = LoggerFactory.getLogger(SubscriptionBillingProcessor.class);
  private final SubscriptionBillingPersistence persistence;
  private final TransactionTemplate tx;
  private final TossBillingAdapter provider;
  private final SubscriptionBillingService retries;
  private final PaymentReconciliationService reconciliation;
  private final DeliveryService deliveries;
  private final NotificationService notifications;
  private final MembershipReevaluationService membershipReevaluation;
  private final InventoryService inventory;
  private final Clock clock;
  private final ExternalCallFailures failures;

  public SubscriptionBillingProcessor(
      SubscriptionBillingPersistence persistence,
      org.springframework.transaction.PlatformTransactionManager manager,
      TossBillingAdapter provider,
      SubscriptionBillingService retries,
      PaymentReconciliationService reconciliation,
      DeliveryService deliveries,
      NotificationService notifications,
      MembershipReevaluationService membershipReevaluation,
      InventoryService inventory,
      Clock clock,
      ExternalCallFailures failures) {
    this.persistence = persistence;
    this.tx = new TransactionTemplate(manager);
    this.provider = provider;
    this.retries = retries;
    this.reconciliation = reconciliation;
    this.deliveries = deliveries;
    this.notifications = notifications;
    this.membershipReevaluation = membershipReevaluation;
    this.inventory = inventory;
    this.clock = clock;
    this.failures = failures;
  }

  public int processReadyPayments() {
    if (!provider.isConfigured())
      throw new CommerceException(
          503, "PAYMENT_PROVIDER_UNAVAILABLE", "Toss Billing Provider가 현재 환경에 구성되지 않았습니다.");
    var candidates = persistence.findCandidates();
    for (var candidate : candidates) {
      long id = candidate.id();
      try {
        if ("PROCESSING".equals(candidate.status())) reconciliation.reconcile(id);
        else process(id);
      } catch (CommerceException skipped) {
        // Isolate one payment so later READY attempts can continue, but keep the reason visible.
        log.warn(
            "Subscription billing candidate skipped; paymentId={}, status={}, code={}",
            id,
            candidate.status(),
            skipped.code());
      }
    }
    return candidates.size();
  }

  public void process(long paymentId) {
    if (!provider.isConfigured())
      throw new CommerceException(
          503, "PAYMENT_PROVIDER_UNAVAILABLE", "Toss Billing Provider가 현재 환경에 구성되지 않았습니다.");
    var work =
        tx.execute(
            status -> {
              var row = persistence.lockWork(paymentId);
              if (row == null)
                throw new CommerceException(404, "PAYMENT_NOT_FOUND", "결제를 찾을 수 없습니다.");
              if (!"READY".equals(row.status())) return null;
              if (row.billingKey() == null) {
                persistence.holdMissingMethod(row.scheduleId());
                notifications.create(
                    row.memberId(), "SUBSCRIPTION_HELD", "SUBSCRIPTION", row.subscriptionId());
                return null;
              }
              persistence.markProcessing(paymentId);
              return row;
            });
    if (work == null) return;

    TossBillingAdapter.ChargeResult result;
    try {
      result = provider.charge(work.billingKey(), work.providerOrderId(), work.amount());
    } catch (RuntimeException exception) {
      failures.record(ExternalCall.TOSS_BILLING_CHARGE, exception, "paymentId=" + paymentId);
      result = new TossBillingAdapter.ChargeResult("UNKNOWN", "NO_RESPONSE");
    }
    if ("SUCCEEDED".equals(result.status())) {
      completeSuccess(paymentId, result.providerStatus());
      chargeFinished(paymentId, result);
    } else if ("FAILED".equals(result.status())) {
      retries.recordExplicitFailure(paymentId, "TOSS_REJECTED");
      // Recorded before the next attempt is prepared: after the last attempt that step throws.
      chargeFinished(paymentId, result);
      retries.prepareNextAttempt(paymentId);
    } else {
      markUnknown(paymentId, result.providerStatus());
      chargeFinished(paymentId, result);
    }
  }

  private static void chargeFinished(long paymentId, TossBillingAdapter.ChargeResult result) {
    BusinessEvent.of(BusinessEvent.Name.BILLING_CHARGE_FINISHED)
        .with(BusinessEvent.Field.PAYMENT_ID, paymentId)
        .with(BusinessEvent.Field.PROVIDER_STATUS, result.providerStatus())
        .with(BusinessEvent.Field.OUTCOME, result.status())
        .log();
  }

  void completeSuccess(long paymentId, String providerStatus) {
    tx.executeWithoutResult(
        status -> {
          var payment = persistence.lockProcessingPayment(paymentId);
          if (payment == null) return;
          long orderId = payment.orderId();
          OrderPaymentSettlementService settlement =
              new OrderPaymentSettlementService(inventory, deliveries, membershipReevaluation, notifications);
          settlement.deductInventory(
              persistence.findOrderedItems(orderId).stream()
                  .map(item -> new OrderPaymentSettlementService.SettledItem(item.skuId(), item.quantity()))
                  .toList(),
              paymentId);
          Timestamp now = Timestamp.from(clock.instant());
          persistence.markSucceeded(providerStatus, now, paymentId);
          persistence.markOrderPaid(now, orderId);
          persistence.releaseMissingMethodHold(payment.scheduleId());
          settlement.finalizeOrderPaidSideEffects(orderId, payment.memberId());
        });
  }

  private void markUnknown(long paymentId, String providerStatus) {
    tx.executeWithoutResult(status -> persistence.markUnknown(providerStatus, paymentId));
  }
}
