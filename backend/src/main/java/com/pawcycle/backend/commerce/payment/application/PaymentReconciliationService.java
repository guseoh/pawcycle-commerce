package com.pawcycle.backend.commerce.payment.application;

import com.pawcycle.backend.common.logging.BusinessEvent;
import com.pawcycle.backend.common.external.ExternalCall;
import com.pawcycle.backend.common.external.ExternalCallFailures;
import com.pawcycle.backend.commerce.audit.application.AdminAuditService;
import com.pawcycle.backend.commerce.billing.application.SubscriptionBillingService;
import com.pawcycle.backend.commerce.billing.application.TossBillingAdapter;
import com.pawcycle.backend.commerce.common.error.CommerceException;
import com.pawcycle.backend.commerce.delivery.application.DeliveryService;
import com.pawcycle.backend.commerce.inventory.application.InventoryService;
import com.pawcycle.backend.commerce.membership.application.MembershipReevaluationService;
import com.pawcycle.backend.commerce.notification.application.NotificationService;
import com.pawcycle.backend.commerce.payment.application.TossPaymentAdapter;

import com.pawcycle.backend.commerce.payment.persistence.PaymentReconciliationPersistenceAdapter;
import java.sql.Timestamp;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

@Service
public class PaymentReconciliationService {
  private final PaymentReconciliationPersistenceAdapter payments;
  private final TransactionTemplate transaction;
  private final TossPaymentAdapter paymentProvider;
  private final TossBillingAdapter billingProvider;
  private final NotificationService notifications;
  private final MembershipReevaluationService membershipReevaluation;
  private final InventoryService inventory;
  private final AdminAuditService audits;
  private final SubscriptionBillingService billingFailures;
  private final DeliveryService deliveries;
  private final Clock clock;
  private final ExternalCallFailures failures;

  public PaymentReconciliationService(
      PaymentReconciliationPersistenceAdapter payments,
      org.springframework.transaction.PlatformTransactionManager transactionManager,
      TossPaymentAdapter paymentProvider,
      TossBillingAdapter billingProvider,
      NotificationService notifications,
      MembershipReevaluationService membershipReevaluation,
      InventoryService inventory,
      AdminAuditService audits,
      SubscriptionBillingService billingFailures,
      DeliveryService deliveries,
      Clock clock,
      ExternalCallFailures failures) {
    this.payments = payments;
    this.transaction = new TransactionTemplate(transactionManager);
    this.paymentProvider = paymentProvider;
    this.billingProvider = billingProvider;
    this.notifications = notifications;
    this.membershipReevaluation = membershipReevaluation;
    this.inventory = inventory;
    this.audits = audits;
    this.billingFailures = billingFailures;
    this.deliveries = deliveries;
    this.clock = clock;
    this.failures = failures;
  }

  // Suspend callers so Provider I/O stays outside the separate start/completion transactions.
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public PaymentReconciliationResult reconcile(long id) {
    return reconcile(id, null);
  }

  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public PaymentReconciliationResult reconcile(long id, Long adminId) {
    PaymentReconciliationPersistenceAdapter.ReconciliationWork work =
        transaction.execute(
            status -> {
              PaymentReconciliationPersistenceAdapter.ReconciliationWork row = payments.findForStart(id);
              if (row == null) throw notFound();
              boolean billingProcessing = "BILLING".equals(row.type()) && "PROCESSING".equals(row.status());
              if (!billingProcessing && !"UNKNOWN".equals(row.status())) {
                throw new CommerceException(409, "PAYMENT_RECONCILIATION_NOT_ALLOWED", "UNKNOWN 결제 또는 처리 중 Billing만 대사할 수 있습니다.");
              }
              boolean configured = "BILLING".equals(row.type()) ? billingProvider.isConfigured() : paymentProvider.isConfigured();
              if (!configured) throw new CommerceException(503, "PAYMENT_PROVIDER_UNAVAILABLE", "Toss 결제 Provider가 현재 환경에 구성되지 않았습니다.");
              if (row.attempts() >= 10) throw new CommerceException(409, "PAYMENT_RECONCILIATION_EXHAUSTED", "결제 대사 횟수를 초과했습니다.");
              payments.incrementAttempts(id, row.attempts() + 1);
              return row;
            });

    ProviderResult observed;
    if ("BILLING".equals(work.type())) {
      try {
        TossBillingAdapter.ChargeResult result = billingProvider.queryCharge(work.providerOrderId());
        observed = new ProviderResult(result.status(), result.providerStatus());
      } catch (RuntimeException exception) {
        failures.record(ExternalCall.TOSS_BILLING_QUERY, exception, "paymentId=" + id);
        observed = new ProviderResult("UNKNOWN", "NO_RESPONSE");
      }
    } else {
      try {
        ProviderObservation result = queryOnly(id);
        observed = new ProviderResult(result.status(), result.providerStatus());
      } catch (RuntimeException exception) {
        // queryOnly records provider failures itself; this only sees failures around the call.
        failures.record(ExternalCall.TOSS_PAYMENT_QUERY, exception, "paymentId=" + id);
        observed = new ProviderResult("UNKNOWN", "NO_RESPONSE");
      }
    }

    ProviderResult observation = observed;
    boolean billingFailure = transaction.execute(status -> complete(id, adminId, observation));
    // Recorded once the reconciliation result is committed, before the retry preparation below:
    // after the last billing attempt that preparation refuses with an exception.
    PaymentReconciliationResult committed = response(payments.find(id));
    BusinessEvent.of(BusinessEvent.Name.PAYMENT_RECONCILED)
        .with(BusinessEvent.Field.PAYMENT_ID, committed.paymentId())
        .with(BusinessEvent.Field.ORDER_ID, committed.orderId())
        .with(BusinessEvent.Field.PROVIDER_STATUS, observation.providerStatus())
        .with(BusinessEvent.Field.OUTCOME, committed.status())
        .log();
    if (billingFailure) {
      billingFailures.recordExplicitFailure(id, "RECONCILED_FAILED", observation.providerStatus());
      billingFailures.prepareNextAttempt(id);
    }
    return response(payments.find(id));
  }

  /** Internal query-only boundary; no public HTTP recovery command or local finalization. */
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public ProviderObservation queryOnly(long paymentId) {
    var target = payments.findQueryTarget(paymentId);
    if (target == null) throw notFound();
    if (!"NORMAL".equals(target.type()))
      throw new CommerceException(409, "PAYMENT_RECONCILIATION_NOT_ALLOWED", "NORMAL 결제 조회만 지원합니다.");
    if (!paymentProvider.isConfigured())
      throw new CommerceException(503, "PAYMENT_PROVIDER_UNAVAILABLE", "Toss 결제 Provider가 현재 환경에 구성되지 않았습니다.");
    if (target.providerOrderId() == null || target.providerOrderId().isBlank()
        || target.paymentKey() == null || target.paymentKey().isBlank() || target.amount() == null)
      return new ProviderObservation("UNKNOWN", "IDENTITY_MISSING");
    try {
      var result = paymentProvider.queryPayment(target.providerOrderId(), target.paymentKey(), target.amount());
      return new ProviderObservation(result.status(), result.providerStatus());
    } catch (RuntimeException exception) {
      failures.record(ExternalCall.TOSS_PAYMENT_QUERY, exception, "paymentId=" + paymentId);
      return new ProviderObservation("UNKNOWN", "NO_RESPONSE");
    }
  }

  public record ProviderObservation(String status, String providerStatus) {}

  private boolean complete(long paymentId, Long adminId, ProviderResult observed) {
    if ("SUCCEEDED".equals(observed.status())) {
      payments.lockOneTimeMemberForCompletion(paymentId);
    }
    PaymentReconciliationPersistenceAdapter.ReconciliationTarget payment = payments.findForCompletion(paymentId);
    if (payment == null) throw notFound();
    boolean billingProcessing = "BILLING".equals(payment.type()) && "PROCESSING".equals(payment.status());
    if (!billingProcessing && !"UNKNOWN".equals(payment.status())) return false;
    if ("SUCCEEDED".equals(observed.status())) {
      Timestamp paidAt = Timestamp.from(clock.instant());
      OrderPaymentSettlementService settlement =
          new OrderPaymentSettlementService(inventory, deliveries, membershipReevaluation, notifications);
      settlement.deductInventory(
          payments.findOrderItems(payment.orderId()).stream()
              .map(item -> new OrderPaymentSettlementService.SettledItem(item.skuId(), item.quantity()))
              .toList(),
          paymentId);
      payments.markSucceeded(paymentId, observed.providerStatus(), paidAt);
      payments.markOrderPaid(payment.orderId(), paidAt);
      payments.useReservedCoupon(payment.orderId(), paidAt);
      if ("ONE_TIME".equals(payment.source())) payments.consumeCart(payment.memberId(), payment.orderId());
      settlement.finalizeOrderPaidSideEffects(payment.orderId(), payment.memberId());
    } else if ("FAILED".equals(observed.status())) {
      if ("BILLING".equals(payment.type())) {
        if (adminId != null) audits.append(adminId, "PAYMENT_RECONCILE", "PAYMENT", paymentId);
        return true;
      }
      for (PaymentReconciliationPersistenceAdapter.OrderItem item : payments.findOrderItems(payment.orderId())) {
        inventory.release(item.skuId(), item.quantity(), paymentId);
      }
      payments.markFailed(paymentId, observed.providerStatus());
      payments.markOrderPaymentFailed(payment.orderId());
      payments.releaseReservedCoupon(payment.orderId());
    } else if (payment.attempts() >= 10) {
      payments.markOrderActionRequired(payment.orderId());
      notifications.create(payment.memberId(), "PAYMENT_ACTION_REQUIRED", "PAYMENT", paymentId);
    }
    if (adminId != null) audits.append(adminId, "PAYMENT_RECONCILE", "PAYMENT", paymentId);
    return false;
  }

  private static PaymentReconciliationResult response(PaymentReconciliationPersistenceAdapter.PaymentReconciliationView view) {
    if (view == null) throw notFound();
    return new PaymentReconciliationResult(view.paymentId(), view.orderId(), view.status(), view.attempts(), view.lastReconciledAt());
  }

  private static CommerceException notFound() {
    return new CommerceException(404, "PAYMENT_NOT_FOUND", "요청한 리소스를 찾을 수 없습니다.");
  }

  private record ProviderResult(String status, String providerStatus) {}

}
