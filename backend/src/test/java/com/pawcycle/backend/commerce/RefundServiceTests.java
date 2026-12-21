package com.pawcycle.backend.commerce;

import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.junit.jupiter.api.extension.ExtendWith;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.pawcycle.backend.common.external.ExternalCallFailures;
import com.pawcycle.backend.commerce.audit.application.AdminAuditService;
import com.pawcycle.backend.commerce.membership.application.MembershipReevaluationService;
import com.pawcycle.backend.commerce.metrics.application.CommerceMetrics;
import com.pawcycle.backend.commerce.notification.application.NotificationService;
import com.pawcycle.backend.commerce.refund.application.RefundService;
import com.pawcycle.backend.commerce.refund.application.TossRefundAdapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.pawcycle.backend.commerce.common.error.CommerceException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.Timer;
import java.math.BigDecimal;
import com.pawcycle.backend.commerce.refund.persistence.RefundPersistenceAdapter;
import com.pawcycle.backend.commerce.refund.application.RefundResult;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

@ExtendWith(OutputCaptureExtension.class)
class RefundServiceTests {
  @Test
  void zeroAmountRefundCompletesLocallyWithoutProviderWrite() {
    RefundPersistenceAdapter adapter = mock(RefundPersistenceAdapter.class);
    PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    TransactionStatus transactionStatus = mock(TransactionStatus.class);
    TossRefundAdapter provider = mock(TossRefundAdapter.class);
    when(manager.getTransaction(any(TransactionDefinition.class))).thenReturn(transactionStatus);
    doNothing().when(manager).commit(transactionStatus);
    when(adapter.findReadyForUpdate(7L))
        .thenReturn(new RefundPersistenceAdapter.RefundWork(7L, "READY", "zero-key", BigDecimal.ZERO));
    when(adapter.findForCompletion(7L))
        .thenReturn(new RefundPersistenceAdapter.CompletionTarget(7L, 11L, "CANCELLATION", 3L, null, "PROCESSING", 4L));
    when(adapter.find(7L))
        .thenReturn(new RefundPersistenceAdapter.RefundView(7L, 11L, "CANCELLATION", "SUCCEEDED", BigDecimal.ZERO, 1, 0, null, null, null, null, null));

    RefundService service =
        new RefundService(
            adapter,
            manager,
            provider,
            mock(NotificationService.class),
            mock(MembershipReevaluationService.class),
            mock(AdminAuditService.class),
            mock(CommerceMetrics.class),
            new ExternalCallFailures(new SimpleMeterRegistry()));

    assertThat(service.process(7L).status()).isEqualTo("SUCCEEDED");
    verify(provider, never()).refund(anyString(), any());
  }

  @Test
  void processingReconcileQueriesProviderWithoutIssuingAnotherRefund(CapturedOutput output) {
    RefundPersistenceAdapter adapter = mock(RefundPersistenceAdapter.class);
    PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    TransactionStatus transactionStatus = mock(TransactionStatus.class);
    TossRefundAdapter provider = mock(TossRefundAdapter.class);
    CommerceMetrics metrics = mock(CommerceMetrics.class);
    Timer.Sample sample = mock(Timer.Sample.class);
    when(manager.getTransaction(any(TransactionDefinition.class))).thenReturn(transactionStatus);
    doNothing().when(manager).commit(transactionStatus);
    when(provider.isConfigured()).thenReturn(true);
    when(provider.reconcile("refund-key"))
        .thenReturn(new TossRefundAdapter.RefundResult("UNKNOWN", "NO_RESPONSE"));
    when(metrics.timer()).thenReturn(sample);

    when(adapter.findForReconciliation(91L))
        .thenReturn(new RefundPersistenceAdapter.ReconciliationWork(91L, "PROCESSING", "refund-key", 0));
    when(adapter.findForCompletion(91L))
        .thenReturn(new RefundPersistenceAdapter.CompletionTarget(91L, 11L, "RETURN", null, 12L, "PROCESSING", 4L));
    when(adapter.find(91L))
        .thenReturn(new RefundPersistenceAdapter.RefundView(91L, 11L, "RETURN", "PROCESSING", BigDecimal.ONE, 1, 1, "NO_RESPONSE", null, null, null, null));

    RefundService service =
        new RefundService(
            adapter,
            manager,
            provider,
            mock(NotificationService.class),
            mock(MembershipReevaluationService.class),
            mock(AdminAuditService.class),
            metrics,
            new ExternalCallFailures(new SimpleMeterRegistry()));

    RefundResult result = service.reconcile(91L);

    assertThat(result).isNotNull();
    verify(provider).reconcile("refund-key");
    verify(provider, never()).refund(anyString(), any());
    assertThat(output.getOut())
        .contains("event=refund.finished refundId=91 orderId=11 providerStatus=NO_RESPONSE outcome=PROCESSING");
  }

  @Test
  void defectInProviderCallKeepsUnknownOutcomeAndIsCountedAsInternal() {
    RefundPersistenceAdapter adapter = mock(RefundPersistenceAdapter.class);
    PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    TransactionStatus transactionStatus = mock(TransactionStatus.class);
    TossRefundAdapter provider = mock(TossRefundAdapter.class);
    CommerceMetrics metrics = mock(CommerceMetrics.class);
    when(manager.getTransaction(any(TransactionDefinition.class))).thenReturn(transactionStatus);
    when(provider.isConfigured()).thenReturn(true);
    when(provider.reconcile("refund-key")).thenThrow(new NullPointerException("adapter bug"));
    when(metrics.timer()).thenReturn(mock(Timer.Sample.class));
    when(adapter.findForReconciliation(91L))
        .thenReturn(new RefundPersistenceAdapter.ReconciliationWork(91L, "PROCESSING", "refund-key", 0));
    when(adapter.findForCompletion(91L))
        .thenReturn(new RefundPersistenceAdapter.CompletionTarget(91L, 11L, "RETURN", null, 12L, "PROCESSING", 4L));
    when(adapter.find(91L))
        .thenReturn(new RefundPersistenceAdapter.RefundView(91L, 11L, "RETURN", "PROCESSING", BigDecimal.ONE, 1, 1, "NO_RESPONSE", null, null, null, null));
    SimpleMeterRegistry registry = new SimpleMeterRegistry();

    RefundResult result =
        new RefundService(
                adapter,
                manager,
                provider,
                mock(NotificationService.class),
                mock(MembershipReevaluationService.class),
                mock(AdminAuditService.class),
                metrics,
                new ExternalCallFailures(registry))
            .reconcile(91L);

    // The outcome path is the same as an UNKNOWN provider answer; only the classification is new.
    assertThat(result).isNotNull();
    verify(adapter).findForCompletion(91L);
    assertThat(registry.get("pawcycle.external.call.failures")
            .tags("operation", "refund.query", "failure_class", "internal").counter().count())
        .isEqualTo(1.0);
  }

  @Test
  void unconfiguredProviderRejectsNonZeroRefundBeforeMarkingProcessing() {
    RefundPersistenceAdapter adapter = mock(RefundPersistenceAdapter.class);
    PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    TransactionStatus transactionStatus = mock(TransactionStatus.class);
    TossRefundAdapter provider = mock(TossRefundAdapter.class);
    when(manager.getTransaction(any(TransactionDefinition.class))).thenReturn(transactionStatus);
    when(provider.isConfigured()).thenReturn(false);
    when(adapter.findReadyForUpdate(12L))
        .thenReturn(new RefundPersistenceAdapter.RefundWork(12L, "READY", "refund-key", BigDecimal.valueOf(10000)));

    RefundService service =
        new RefundService(
            adapter,
            manager,
            provider,
            mock(NotificationService.class),
            mock(MembershipReevaluationService.class),
            mock(AdminAuditService.class),
            mock(CommerceMetrics.class),
            new ExternalCallFailures(new SimpleMeterRegistry()));

    assertThatThrownBy(() -> service.process(12L))
        .isInstanceOf(CommerceException.class)
        .satisfies(error -> {
          CommerceException commerce = (CommerceException) error;
          assertThat(commerce.status()).isEqualTo(503);
          assertThat(commerce.code()).isEqualTo("REFUND_PROVIDER_UNAVAILABLE");
        });
    verify(adapter, never()).markProcessing(12L);
    verify(provider, never()).refund(anyString(), any());
  }

  @Test
  void providerFailureDuringProcessTransitionsToUnknownAndNotifiesMember() {
    RefundPersistenceAdapter adapter = mock(RefundPersistenceAdapter.class);
    PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    TransactionStatus transactionStatus = mock(TransactionStatus.class);
    TossRefundAdapter provider = mock(TossRefundAdapter.class);
    NotificationService notifications = mock(NotificationService.class);
    CommerceMetrics metrics = mock(CommerceMetrics.class);
    when(manager.getTransaction(any(TransactionDefinition.class))).thenReturn(transactionStatus);
    doNothing().when(manager).commit(transactionStatus);
    when(provider.isConfigured()).thenReturn(true);
    when(provider.refund("refund-key", BigDecimal.valueOf(10000)))
        .thenThrow(new RuntimeException("gateway timeout"));
    when(metrics.timer()).thenReturn(mock(Timer.Sample.class));
    when(adapter.findReadyForUpdate(15L))
        .thenReturn(new RefundPersistenceAdapter.RefundWork(15L, "READY", "refund-key", BigDecimal.valueOf(10000)));
    when(adapter.findForCompletion(15L))
        .thenReturn(new RefundPersistenceAdapter.CompletionTarget(15L, 21L, "CANCELLATION", 3L, null, "PROCESSING", 4L));
    when(adapter.find(15L))
        .thenReturn(new RefundPersistenceAdapter.RefundView(15L, 21L, "CANCELLATION", "UNKNOWN", BigDecimal.valueOf(10000), 1, 0, "NO_RESPONSE", null, null, null, null));

    RefundResult result =
        new RefundService(
                adapter,
                manager,
                provider,
                notifications,
                mock(MembershipReevaluationService.class),
                mock(AdminAuditService.class),
                metrics,
                new ExternalCallFailures(new SimpleMeterRegistry()))
            .process(15L);

    assertThat(result.status()).isEqualTo("UNKNOWN");
    verify(adapter).markProcessing(15L);
    verify(adapter).complete(15L, "UNKNOWN", "NO_RESPONSE", null);
    verify(notifications).create(4L, "REFUND_ACTION_REQUIRED", "REFUND", 15L);
  }
}
