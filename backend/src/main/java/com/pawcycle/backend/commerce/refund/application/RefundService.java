package com.pawcycle.backend.commerce.refund.application;

import com.pawcycle.backend.common.logging.BusinessEvent;
import com.pawcycle.backend.common.external.ExternalCall;
import com.pawcycle.backend.common.external.ExternalCallFailures;
import com.pawcycle.backend.commerce.audit.application.AdminAuditService;
import com.pawcycle.backend.commerce.common.error.CommerceException;
import com.pawcycle.backend.commerce.membership.application.MembershipReevaluationService;
import com.pawcycle.backend.commerce.metrics.application.CommerceMetrics;
import com.pawcycle.backend.commerce.notification.application.NotificationService;

import com.pawcycle.backend.commerce.refund.persistence.RefundPersistenceAdapter;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Two-transaction refund executor: provider I/O is always outside the database transaction. */
@Service
public class RefundService {
  private final RefundPersistenceAdapter refunds;
  private final TransactionTemplate transaction;
  private final TossRefundAdapter provider;
  private final NotificationService notifications;
  private final MembershipReevaluationService membershipReevaluation;
  private final AdminAuditService audits;
  private final CommerceMetrics metrics;
  private final ExternalCallFailures failures;

  public RefundService(
      RefundPersistenceAdapter refunds,
      org.springframework.transaction.PlatformTransactionManager transactionManager,
      TossRefundAdapter provider,
      NotificationService notifications,
      MembershipReevaluationService membershipReevaluation,
      AdminAuditService audits,
      CommerceMetrics metrics,
      ExternalCallFailures failures) {
    this.refunds = refunds;
    this.transaction = new TransactionTemplate(transactionManager);
    this.provider = provider;
    this.notifications = notifications;
    this.membershipReevaluation = membershipReevaluation;
    this.audits = audits;
    this.metrics = metrics;
    this.failures = failures;
  }

  public RefundResult process(long id) {
    return process(id, null);
  }

  public RefundResult process(long id, Long adminId) {
    RefundPersistenceAdapter.RefundWork work =
        transaction.execute(
            status -> {
              RefundPersistenceAdapter.RefundWork row = refunds.findReadyForUpdate(id);
              if (row == null) throw notFound();
              if (!"READY".equals(row.status())) {
                throw new CommerceException(409, "REFUND_STATE_CONFLICT", "준비된 환불만 처리할 수 있습니다.");
              }
              if (row.amount().signum() != 0 && !provider.isConfigured()) {
                throw unavailable();
              }
              refunds.markProcessing(id);
              return row;
            });
    TossRefundAdapter.RefundResult result;
    if (work.amount().signum() == 0) {
      result = new TossRefundAdapter.RefundResult("SUCCEEDED", "ZERO_AMOUNT");
    } else {
      Timer.Sample sample = metrics.timer();
      try {
        result = provider.refund(work.idempotencyKey(), work.amount());
      } catch (RuntimeException exception) {
        failures.record(ExternalCall.TOSS_REFUND, exception, "refundId=" + id);
        result = new TossRefundAdapter.RefundResult("UNKNOWN", "NO_RESPONSE");
      } finally {
        metrics.stop(sample, "refund.provider");
      }
    }
    return complete(id, result, adminId, "REFUND_PROCESS", false);
  }

  public RefundResult retry(long id) {
    return retry(id, null);
  }

  public RefundResult retry(long id, Long adminId) {
    return transaction.execute(
        status -> {
          RefundPersistenceAdapter.RetryTarget row = refunds.findRetryTarget(id);
          if (row == null) throw notFound();
          int attempt = row.attemptNo() + 1;
          if (!"FAILED".equals(row.status()) || attempt > 3 || row.sourceId() == null) {
            throw new CommerceException(409, "REFUND_RETRY_NOT_ALLOWED", "환불 재시도를 만들 수 없습니다.");
          }
          RefundPersistenceAdapter.RetryView existing =
              refunds.findRetry(row.sourceId(), row.source(), attempt);
          if (existing != null) return response(existing, row.orderId());
          RefundPersistenceAdapter.RetryView created = refunds.createRetry(id, attempt);
          if (adminId != null) audits.append(adminId, "REFUND_RETRY", "REFUND", created.refundId());
          return response(created, row.orderId());
        });
  }

  public RefundResult reconcile(long id) {
    return reconcile(id, null);
  }

  public RefundResult reconcile(long id, Long adminId) {
    if (!provider.isConfigured()) throw unavailable();
    RefundPersistenceAdapter.ReconciliationWork work =
        transaction.execute(
            status -> {
              RefundPersistenceAdapter.ReconciliationWork row = refunds.findForReconciliation(id);
              if (row == null) throw notFound();
              if (!"UNKNOWN".equals(row.status()) && !"PROCESSING".equals(row.status())) {
                throw new CommerceException(409, "REFUND_RECONCILIATION_NOT_ALLOWED", "UNKNOWN 또는 처리 중 환불만 대사할 수 있습니다.");
              }
              if (row.attempts() >= 10) {
                throw new CommerceException(409, "REFUND_RECONCILIATION_EXHAUSTED", "환불 대사 횟수를 초과했습니다.");
              }
              refunds.incrementReconciliationAttempts(id, row.attempts() + 1);
              return row;
            });
    TossRefundAdapter.RefundResult result;
    Timer.Sample sample = metrics.timer();
    try {
      result = provider.reconcile(work.idempotencyKey());
    } catch (RuntimeException exception) {
      failures.record(ExternalCall.TOSS_REFUND_QUERY, exception, "refundId=" + id);
      result = new TossRefundAdapter.RefundResult("UNKNOWN", "NO_RESPONSE");
    } finally {
      metrics.stop(sample, "refund.provider");
    }
    return complete(id, result, adminId, "REFUND_RECONCILE", true);
  }

  private RefundResult complete(
      long id,
      TossRefundAdapter.RefundResult result,
      Long adminId,
      String auditAction,
      boolean keepExistingStateOnUnknown) {
    RefundResult completed = transaction.execute(
        status -> {
          RefundPersistenceAdapter.CompletionTarget row = refunds.findForCompletion(id);
          if (row == null) throw notFound();
          if (!"PROCESSING".equals(row.status()) && !"UNKNOWN".equals(row.status())) {
            return response(refunds.find(id));
          }
          String state = result.status();
          if (!"SUCCEEDED".equals(state) && !"FAILED".equals(state) && !"UNKNOWN".equals(state)) {
            state = "UNKNOWN";
          }
          if ("UNKNOWN".equals(state) && keepExistingStateOnUnknown) state = row.status();
          refunds.complete(id, state, result.providerStatus(), "FAILED".equals(state) ? "TOSS_REJECTED" : null);
          if ("SUCCEEDED".equals(state)) {
            refunds.releaseCoupon(row.orderId());
            if ("CANCELLATION".equals(row.source()) && row.cancellationId() != null) {
              refunds.completeCancellation(row.cancellationId());
            } else if (row.returnId() != null) {
              refunds.completeReturn(row.returnId());
            }
            membershipReevaluation.request(row.memberId());
            notifications.create(
                row.memberId(),
                "CANCELLATION".equals(row.source()) ? "CANCELLATION_COMPLETED" : "RETURN_COMPLETED",
                "REFUND",
                id);
          } else if ("UNKNOWN".equals(state)) {
            notifications.create(row.memberId(), "REFUND_ACTION_REQUIRED", "REFUND", id);
          }
          metrics.count("refund", state);
          if (adminId != null) audits.append(adminId, auditAction, "REFUND", id);
          return response(refunds.find(id));
        });
    BusinessEvent.of(BusinessEvent.Name.REFUND_FINISHED)
        .with(BusinessEvent.Field.REFUND_ID, completed.refundId())
        .with(BusinessEvent.Field.ORDER_ID, completed.orderId())
        .with(BusinessEvent.Field.PROVIDER_STATUS, result.providerStatus())
        .with(BusinessEvent.Field.OUTCOME, completed.status())
        .log();
    return completed;
  }

  private static RefundResult response(RefundPersistenceAdapter.RefundView view) {
    return new RefundResult(
        view.refundId(),
        view.orderId(),
        view.source(),
        view.status(),
        view.amount(),
        view.attemptNo(),
        view.reconciliationAttempts(),
        view.providerStatus(),
        view.failureCode(),
        view.requestedAt(),
        view.processedAt(),
        view.completedAt());
  }

  private static RefundResult response(RefundPersistenceAdapter.RetryView view, long orderId) {
    return new RefundResult(view.refundId(), orderId, null, view.status(), null, view.attemptNo(), 0, null, null, null, null, null);
  }

  private static CommerceException unavailable() {
    return new CommerceException(503, "REFUND_PROVIDER_UNAVAILABLE", "Toss 환불 Provider가 현재 환경에 구성되지 않았습니다.");
  }

  private static CommerceException notFound() {
    return new CommerceException(404, "REFUND_NOT_FOUND", "요청한 리소스를 찾을 수 없습니다.");
  }
}
