package com.pawcycle.backend.commerce.payment.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.never;

import com.pawcycle.backend.catalog.sku.domain.SkuStatus;
import com.pawcycle.backend.catalog.product.domain.Product;
import com.pawcycle.backend.commerce.checkout.application.CheckoutApplicationService;
import com.pawcycle.backend.member.address.application.MemberAddressApplicationService;
import com.pawcycle.backend.member.address.application.MemberAddressCommand;
import com.pawcycle.backend.commerce.payment.application.PaymentReconciliationService;
import com.pawcycle.backend.commerce.payment.application.TossPaymentAdapter;
import com.pawcycle.backend.commerce.billing.application.TossBillingAdapter;
import com.pawcycle.backend.commerce.common.error.CommerceException;
import com.pawcycle.backend.commerce.notification.application.NotificationService;
import com.pawcycle.backend.commerce.order.application.OrderApplicationService;
import com.pawcycle.backend.support.SecondaryReadFixtures;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Real MySQL transactions; only external provider I/O is replaced. No outer test transaction. */
@SpringBootTest
@ActiveProfiles({"test", "local-integration"})
class PaymentReconciliationIntegrationTests {
  @Autowired private PaymentReconciliationService service;
  @Autowired private com.pawcycle.backend.commerce.membership.application.MembershipReevaluationService reevaluation;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private EntityManager entities;
  @Autowired private PlatformTransactionManager manager;
  @Autowired private CheckoutApplicationService checkout;
  @Autowired private OrderApplicationService orders;
  @Autowired private MemberAddressApplicationService addresses;
  @Autowired private com.pawcycle.backend.commerce.billing.application.SubscriptionBillingProcessor processor;
  @Autowired private com.pawcycle.backend.commerce.billing.application.SubscriptionBillingService retries;
  @MockitoBean private TossPaymentAdapter provider;
  @MockitoBean private TossBillingAdapter billingProvider;
  @MockitoSpyBean private NotificationService notifications;
  private final List<Long> committedSubscriptions = new ArrayList<>();

  @AfterEach
  void reconciliationNeverConfirmsNormalPayment() {
    verify(provider, never()).confirm(anyString(), anyString(), any());
  }

  /** Legacy migration preflight scans every subscription, so committed fixtures must not outlive a test. */
  @AfterEach
  void removeCommittedSubscriptions() {
    for (long subscription : committedSubscriptions) {
      jdbc.update("DELETE FROM subscription_order_context WHERE subscription_id=?", subscription);
      jdbc.update("DELETE FROM subscription_schedules WHERE subscription_id=?", subscription);
      jdbc.update("DELETE FROM subscriptions WHERE id=?", subscription);
    }
  }

  @Test
  void billingChargeObservesCommittedClaimAndConcurrentProcessorCannotChargeTwice() throws Exception {
    Fixture f = billingFixture();
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(billingProvider.isConfigured()).thenReturn(true);
    when(billingProvider.charge(anyString(), anyString(), any())).thenAnswer(invocation -> {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
      assertThat(jdbc.queryForObject("SELECT status FROM payments WHERE id=?", String.class, f.payment())).isEqualTo("PROCESSING");
      assertThat(integer("SELECT COUNT(*) FROM deliveries WHERE order_id=?", f.order())).isZero();
      entered.countDown();
      assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
      return new TossBillingAdapter.ChargeResult("SUCCEEDED", "DYNAMIC_DONE");
    });
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> processor.process(f.payment()));
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
      executor.submit(() -> processor.process(f.payment())).get(10, TimeUnit.SECONDS);
      release.countDown();
      first.get(10, TimeUnit.SECONDS);
    } finally { release.countDown(); }
    processor.process(f.payment());
    verify(billingProvider, times(1)).charge(anyString(), anyString(), any());
    verify(billingProvider, never()).queryCharge(anyString());
    assertThat(integer("SELECT COUNT(*) FROM inventory_movements WHERE payment_id=? AND type='DEDUCT'", f.payment())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM deliveries WHERE order_id=?", f.order())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM notifications WHERE reference_id=? AND type='ORDER_PAID'", f.order())).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT provider_status FROM payments WHERE id=?", String.class, f.payment())).isEqualTo("DYNAMIC_DONE");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void billingUnknownOrTimeoutNeverCreatesReadyRetryOrRecharges(boolean timeout) {
    Fixture f = billingFixture();
    when(billingProvider.isConfigured()).thenReturn(true);
    if (timeout) when(billingProvider.charge(anyString(), anyString(), any())).thenThrow(new IllegalStateException("fixture timeout"));
    else when(billingProvider.charge(anyString(), anyString(), any())).thenReturn(new TossBillingAdapter.ChargeResult("UNKNOWN", "PENDING"));
    processor.process(f.payment());
    processor.process(f.payment());
    when(billingProvider.queryCharge(anyString())).thenAnswer(invocation -> {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
      assertThat(integer("SELECT reconciliation_attempts FROM payments WHERE id=?", f.payment())).isEqualTo(10);
      return new TossBillingAdapter.ChargeResult("UNKNOWN", "PENDING");
    });
    jdbc.update("UPDATE payments SET reconciliation_attempts=9 WHERE id=?", f.payment());
    assertThat(service.reconcile(f.payment()).status()).isEqualTo("UNKNOWN");
    assertThat(retries.recordUnknownReconciliationAttempt(f.payment())).isFalse();
    assertThatThrownBy(() -> retries.prepareNextAttempt(f.payment())).isInstanceOf(CommerceException.class);
    assertThat(integer("SELECT COUNT(*) FROM payments WHERE order_id=?", f.order())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM inventory_movements WHERE payment_id=?", f.payment())).isZero();
    assertThat(integer("SELECT reserved_quantity FROM inventories WHERE sku_id=?", f.sku())).isEqualTo(2);
    assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, f.order())).isEqualTo("PAYMENT_ACTION_REQUIRED");
    verify(billingProvider, times(1)).charge(anyString(), anyString(), any());
    verify(billingProvider, times(1)).queryCharge(anyString());
    verifyNoInteractions(provider);
  }

  @Test
  void explicitFailuresReleaseAndReserveAttemptsOneTwoThreeThenHold() {
    Fixture f = billingFixture();
    when(billingProvider.isConfigured()).thenReturn(true);
    when(billingProvider.charge(anyString(), anyString(), any())).thenAnswer(invocation -> {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
      assertThat(integer("SELECT COUNT(*) FROM payments WHERE order_id=? AND status='PROCESSING'", f.order())).isEqualTo(1);
      return new TossBillingAdapter.ChargeResult("FAILED", "DECLINED");
    });
    processor.process(f.payment());
    long second = jdbc.queryForObject("SELECT id FROM payments WHERE order_id=? AND attempt_no=2", Long.class, f.order());
    assertThat(retries.prepareNextAttempt(f.payment())).isEqualTo(second);
    processor.process(second);
    long third = jdbc.queryForObject("SELECT id FROM payments WHERE order_id=? AND attempt_no=3", Long.class, f.order());
    assertThatThrownBy(() -> processor.process(third)).isInstanceOf(CommerceException.class);
    assertThat(integer("SELECT COUNT(*) FROM payments WHERE order_id=? AND status='FAILED'", f.order())).isEqualTo(3);
    assertThat(integer("SELECT COUNT(*) FROM inventory_movements WHERE payment_id IN (SELECT id FROM payments WHERE order_id=?) AND type='RELEASE'", f.order())).isEqualTo(3);
    assertThat(integer("SELECT COUNT(*) FROM inventory_movements WHERE payment_id IN (SELECT id FROM payments WHERE order_id=?) AND type='RESERVE'", f.order())).isEqualTo(2);
    assertThat(integer("SELECT reserved_quantity FROM inventories WHERE sku_id=?", f.sku())).isZero();
    assertThat(jdbc.queryForObject("SELECT hold_reason FROM subscription_schedules WHERE id=(SELECT schedule_id FROM subscription_order_context WHERE order_id=?)", String.class, f.order())).isEqualTo("PAYMENT_RETRY_EXHAUSTED");
    assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, f.order())).isEqualTo("PAYMENT_ACTION_REQUIRED");
    verify(billingProvider, times(3)).charge(anyString(), anyString(), any());
    verify(billingProvider, never()).queryCharge(anyString());
  }

  @Test
  void stockHoldCreatesNoAttemptThenConcurrentRetriesReuseOneGeneratedIdentity() throws Exception {
    Fixture f = billingFixture();
    jdbc.update("UPDATE payments SET status='PROCESSING' WHERE id=?", f.payment());
    retries.recordExplicitFailure(f.payment(), "FIXTURE_FAILED");
    jdbc.update("UPDATE inventories SET available_quantity=0 WHERE sku_id=?", f.sku());
    assertThat(retries.prepareNextAttempt(f.payment())).isZero();
    assertThat(integer("SELECT COUNT(*) FROM payments WHERE order_id=?", f.order())).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT hold_reason FROM subscription_schedules WHERE id=(SELECT schedule_id FROM subscription_order_context WHERE order_id=?)", String.class, f.order())).isEqualTo("PAYMENT_RETRY_STOCK_UNAVAILABLE");
    jdbc.update("UPDATE inventories SET available_quantity=10 WHERE sku_id=?", f.sku());
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> retries.prepareNextAttempt(f.payment()));
      var second = executor.submit(() -> retries.prepareNextAttempt(f.payment()));
      assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(second.get(10, TimeUnit.SECONDS));
    }
    assertThat(integer("SELECT COUNT(*) FROM payments WHERE order_id=? AND attempt_no=2", f.order())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM inventory_movements WHERE payment_id IN (SELECT id FROM payments WHERE order_id=?) AND type='RESERVE'", f.order())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM subscription_schedules WHERE id=(SELECT schedule_id FROM subscription_order_context WHERE order_id=?) AND status='SCHEDULED' AND hold_reason IS NULL", f.order())).isEqualTo(1);
    verifyNoInteractions(provider, billingProvider);
  }

  @Test
  void billingReconciliationFailureQueriesOnlyAndCreatesNextAttemptAfterExplicitRelease() {
    Fixture f = billingFixture();
    jdbc.update("UPDATE payments SET status='PROCESSING' WHERE id=?", f.payment());
    when(billingProvider.isConfigured()).thenReturn(true);
    when(billingProvider.queryCharge(anyString())).thenAnswer(invocation -> {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
      assertThat(integer("SELECT reconciliation_attempts FROM payments WHERE id=?", f.payment())).isEqualTo(1);
      return new TossBillingAdapter.ChargeResult("FAILED", "CUSTOM_DECLINED");
    });
    assertThat(service.reconcile(f.payment()).status()).isEqualTo("FAILED");
    assertThat(integer("SELECT COUNT(*) FROM payments WHERE order_id=? AND attempt_no=2 AND status='READY'", f.order())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM inventory_movements WHERE payment_id=? AND type='RELEASE'", f.payment())).isEqualTo(1);
    verify(billingProvider, times(1)).queryCharge(anyString());
    verify(billingProvider, never()).charge(anyString(), anyString(), any());
    verifyNoInteractions(provider);
  }

  private Fixture billingFixture() {
    Fixture f = fixture(5);
    new TransactionTemplate(manager).executeWithoutResult(status -> {
      jdbc.update("UPDATE orders SET source='SUBSCRIPTION' WHERE id=?", f.order());
      jdbc.update("UPDATE payments SET type='BILLING',status='READY' WHERE id=?", f.payment());
      jdbc.update("INSERT INTO subscriptions(member_id,sku_id,quantity,delivery_cycle_weeks,created_date,next_order_date,status,version) VALUES (?,?,1,2,'2026-09-01','2026-09-18','ACTIVE',0)", f.member(), f.sku());
      long subscription = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
      jdbc.update("INSERT INTO subscription_schedules(subscription_id,scheduled_date,status) VALUES (?,'2026-09-18','SCHEDULED')", subscription);
      long schedule = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
      jdbc.update("INSERT INTO subscription_order_context(order_id,subscription_id,schedule_id,scheduled_date) VALUES (?,?,?,'2026-09-18')", f.order(), subscription, schedule);
      committedSubscriptions.add(subscription);
      jdbc.update("INSERT INTO billing_payment_methods(member_id,provider,customer_key,billing_key,status,created_at) VALUES (?,'TOSS',?,?,'ACTIVE',?)", f.member(), "fixture-" + f.member(), "fixture-" + f.member(), SecondaryReadFixtures.stamp());
    });
    return f;
  }

  @Test
  void successConsumesExistingCartQuantityAfterProviderQueryOutsideTransaction() {
    Fixture f = fixture(5);
    when(provider.isConfigured()).thenReturn(true);
    when(provider.queryPayment(anyString(), any(), any())).thenAnswer(invocation -> {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
      assertThat(integer("SELECT reconciliation_attempts FROM payments WHERE id=?", f.payment())).isEqualTo(1);
      return new TossPaymentAdapter.ConfirmResult("SUCCEEDED", "DONE");
    });

    assertThat(service.reconcile(f.payment()).status()).isEqualTo("SUCCEEDED");
    assertThat(integer("SELECT quantity FROM cart_items WHERE cart_id=? AND sku_id=?", f.cart(), f.sku())).isEqualTo(3);
    assertThat(integer("SELECT reserved_quantity FROM inventories WHERE sku_id=?", f.sku())).isZero();
    assertThat(integer("SELECT COUNT(*) FROM inventory_movements WHERE payment_id=? AND type='DEDUCT'", f.payment())).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, f.order())).isEqualTo("PAID");
    assertThat(jdbc.queryForObject("SELECT provider_status FROM payments WHERE id=?", String.class, f.payment())).isEqualTo("DONE");
    assertThat(integer("SELECT COUNT(*) FROM deliveries WHERE order_id=? AND status='PREPARING'", f.order())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM membership_reevaluation_requests WHERE member_id=?", f.member())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM member_memberships WHERE member_id=?", f.member())).isZero();
    reevaluation.processDue(1000);
    assertThat(integer("SELECT COUNT(*) FROM member_memberships WHERE member_id=?", f.member())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM notifications WHERE member_id=? AND type='ORDER_PAID' AND reference_id=?", f.member(), f.order())).isEqualTo(1);
    assertThat(integer("SELECT version FROM carts WHERE id=?", f.cart())).isEqualTo(8);
    assertThat(jdbc.queryForObject("SELECT status FROM member_coupons WHERE id=?", String.class, f.coupon())).isEqualTo("USED");
    assertThat(jdbc.queryForObject("SELECT updated_at FROM carts WHERE id=?", java.sql.Timestamp.class, f.cart())).isAfter(SecondaryReadFixtures.stamp());
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2})
  void successDeletesCartItemWhenQuantityIsLessThanOrEqualToOrder(int quantity) {
    Fixture f = fixture(quantity);
    succeed();
    assertThat(service.reconcile(f.payment()).status()).isEqualTo("SUCCEEDED");
    assertThat(integer("SELECT COUNT(*) FROM cart_items WHERE cart_id=?", f.cart())).isZero();
    assertThat(integer("SELECT version FROM carts WHERE id=?", f.cart())).isEqualTo(8);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void successToleratesAbsentCartItemOrCartWithoutCreatingOne(boolean noCart) {
    Fixture f = fixture(null);
    if (noCart) jdbc.update("DELETE FROM carts WHERE id=?", f.cart());
    succeed();
    assertThat(service.reconcile(f.payment()).status()).isEqualTo("SUCCEEDED");
    assertThat(integer("SELECT COUNT(*) FROM carts WHERE member_id=?", f.member())).isEqualTo(noCart ? 0 : 1);
    assertThat(integer("SELECT COUNT(*) FROM cart_items WHERE cart_id=?", f.cart())).isZero();
    if (!noCart) {
      assertThat(integer("SELECT version FROM carts WHERE id=?", f.cart())).isEqualTo(7);
    }
  }

  @Test
  void multipleChangedItemsIncrementCartVersionOnlyOnce() {
    Fixture f = fixture(5);
    long secondSku = new TransactionTemplate(manager).execute(status -> {
      var fixtures = new SecondaryReadFixtures(jdbc, entities);
      long productId = jdbc.queryForObject("SELECT product_id FROM skus WHERE id=?", Long.class, f.sku());
      var sku = fixtures.sku(entities.find(Product.class, productId), SkuStatus.ACTIVE, 10);
      fixtures.item(f.order(), sku);
      jdbc.update("UPDATE inventories SET reserved_quantity=1 WHERE sku_id=?", sku.getId());
      jdbc.update("INSERT INTO cart_items(cart_id,sku_id,quantity) VALUES (?,?,1)", f.cart(), sku.getId());
      return sku.getId();
    });
    succeed();
    assertThat(service.reconcile(f.payment()).status()).isEqualTo("SUCCEEDED");
    assertThat(quantity(f)).isEqualTo(3);
    assertThat(integer("SELECT COUNT(*) FROM cart_items WHERE cart_id=? AND sku_id=?", f.cart(), secondSku)).isZero();
    assertThat(integer("SELECT version FROM carts WHERE id=?", f.cart())).isEqualTo(8);
    assertThat(integer("SELECT COUNT(*) FROM inventory_movements WHERE payment_id=? AND type='DEDUCT'", f.payment())).isEqualTo(2);
  }

  @Test
  void reconciledCartRejectsFreshStaleCheckoutButReplaysOriginalIdentityFirst() {
    Fixture f = fixture(5);
    jdbc.update("UPDATE categories SET active=true WHERE id=(SELECT category_id FROM products WHERE id=(SELECT product_id FROM skus WHERE id=?))", f.sku());
    long address = addresses.create(f.member(), new MemberAddressCommand(
        "Fixture", "Fixture recipient", "010-0000-0000", "06236", "Fixture address", null));
    String key = "reconcile-replay-" + f.payment();
    var original = checkout.checkout(f.member(), key, address, null, 7L);
    String fingerprint = jdbc.queryForObject("SELECT request_fingerprint FROM checkout_idempotency_results WHERE member_id=? AND idempotency_key=?",
        String.class, f.member(), key);
    // A real NORMAL/UNKNOWN confirmation has already recorded its payment key in PROCESSING.
    jdbc.update("UPDATE payments SET status='UNKNOWN',payment_key=? WHERE id=?", "fixture-key-" + original.paymentId(), original.paymentId());
    succeed();
    assertThat(service.reconcile(original.paymentId()).status()).isEqualTo("SUCCEEDED");
    assertThat(integer("SELECT version FROM carts WHERE id=?", f.cart())).isEqualTo(8);

    assertThatThrownBy(() -> checkout.checkout(f.member(), key + "-fresh", address, null, 7L))
        .isInstanceOfSatisfying(CommerceException.class, e -> {
          assertThat(e.status()).isEqualTo(409);
          assertThat(e.code()).isEqualTo("CART_CHANGED");
        });
    assertThat(checkout.checkout(f.member(), key, address, null, 7L)).usingRecursiveComparison()
        .withComparatorForType(BigDecimal::compareTo, BigDecimal.class).isEqualTo(original);
    assertThat(checkout.checkout(f.member(), key, address, null, null)).usingRecursiveComparison()
        .withComparatorForType(BigDecimal::compareTo, BigDecimal.class).isEqualTo(original);
    assertThatThrownBy(() -> checkout.checkout(f.member(), key, address, null, 8L))
        .isInstanceOfSatisfying(CommerceException.class, e -> assertThat(e.code()).isEqualTo("IDEMPOTENCY_KEY_CONFLICT"));
    assertThatThrownBy(() -> checkout.checkout(f.member(), key, address + 1, null, 7L))
        .isInstanceOfSatisfying(CommerceException.class, e -> assertThat(e.code()).isEqualTo("IDEMPOTENCY_KEY_CONFLICT"));
    assertThatThrownBy(() -> checkout.checkout(f.member(), key, address, f.coupon(), 7L))
        .isInstanceOfSatisfying(CommerceException.class, e -> assertThat(e.code()).isEqualTo("IDEMPOTENCY_KEY_CONFLICT"));
    assertThat(integer("SELECT COUNT(*) FROM orders WHERE member_id=?", f.member())).isEqualTo(2);
    assertThat(integer("SELECT COUNT(*) FROM payments WHERE order_id IN (SELECT id FROM orders WHERE member_id=?)", f.member())).isEqualTo(2);
    assertThat(integer("SELECT COUNT(*) FROM inventory_movements WHERE payment_id=?", original.paymentId())).isEqualTo(2);
    assertThat(integer("SELECT reserved_quantity FROM inventories WHERE sku_id=?", f.sku())).isEqualTo(2);
    assertThat(jdbc.queryForObject("SELECT request_fingerprint FROM checkout_idempotency_results WHERE member_id=? AND idempotency_key=?",
        String.class, f.member(), key)).isEqualTo(fingerprint);
    assertThat(integer("SELECT request_cart_version FROM checkout_idempotency_results WHERE member_id=? AND idempotency_key=?", f.member(), key)).isEqualTo(7);
  }

  @ParameterizedTest
  @CsvSource({"NORMAL,READY", "NORMAL,PROCESSING", "NORMAL,SUCCEEDED", "NORMAL,FAILED", "BILLING,READY", "BILLING,SUCCEEDED", "BILLING,FAILED"})
  void rejectsStatusesOutsideRecoveryGateBeforeProviderIo(String type, String status) {
    Fixture f = fixture(5);
    jdbc.update("UPDATE payments SET type=?,status=? WHERE id=?", type, status, f.payment());
    assertError(f, 409, "PAYMENT_RECONCILIATION_NOT_ALLOWED");
    assertThat(integer("SELECT reconciliation_attempts FROM payments WHERE id=?", f.payment())).isZero();
    verifyNoInteractions(provider, billingProvider);
  }

  @Test
  void providerUnavailableAndAttemptCapLeaveAllStateUnchanged() {
    Fixture f = fixture(5);
    assertError(f, 503, "PAYMENT_PROVIDER_UNAVAILABLE");
    assertThat(integer("SELECT reconciliation_attempts FROM payments WHERE id=?", f.payment())).isZero();
    when(provider.isConfigured()).thenReturn(true);
    jdbc.update("UPDATE payments SET reconciliation_attempts=10 WHERE id=?", f.payment());
    assertError(f, 409, "PAYMENT_RECONCILIATION_EXHAUSTED");
    assertThat(quantity(f)).isEqualTo(5);
    assertThat(integer("SELECT COUNT(*) FROM inventory_movements WHERE payment_id=?", f.payment())).isZero();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void unknownOrTimeoutAtAttemptTenRequiresActionWithoutConsumingState(boolean timeout) {
    Fixture f = fixture(5);
    jdbc.update("UPDATE payments SET reconciliation_attempts=9 WHERE id=?", f.payment());
    jdbc.update("UPDATE members SET role='ADMIN' WHERE id=?", f.member());
    when(provider.isConfigured()).thenReturn(true);
    if (timeout) when(provider.queryPayment(anyString(), any(), any())).thenThrow(new IllegalStateException("fixture timeout"));
    else when(provider.queryPayment(anyString(), any(), any())).thenReturn(new TossPaymentAdapter.ConfirmResult("UNKNOWN", "IN_PROGRESS"));
    assertThat(service.reconcile(f.payment(), f.member()).status()).isEqualTo("UNKNOWN");
    assertThat(integer("SELECT reconciliation_attempts FROM payments WHERE id=?", f.payment())).isEqualTo(10);
    assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, f.order())).isEqualTo("PAYMENT_ACTION_REQUIRED");
    assertThat(quantity(f)).isEqualTo(5);
    assertThat(integer("SELECT reserved_quantity FROM inventories WHERE sku_id=?", f.sku())).isEqualTo(2);
    assertThat(integer("SELECT COUNT(*) FROM notifications WHERE member_id=? AND type='PAYMENT_ACTION_REQUIRED' AND reference_id=?", f.member(), f.payment())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM admin_audit_logs WHERE admin_id=? AND target_id=? AND action='PAYMENT_RECONCILE'", f.member(), f.payment())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM deliveries WHERE order_id=?", f.order())).isZero();
  }

  @Test
  void normalFailureReleasesReservationAndCouponAndPreservesProviderFailureStatus() {
    Fixture f = fixture(5);
    when(provider.isConfigured()).thenReturn(true);
    when(provider.queryPayment(anyString(), any(), any())).thenReturn(new TossPaymentAdapter.ConfirmResult("FAILED", "DECLINED_DYNAMIC"));
    assertThat(service.reconcile(f.payment()).status()).isEqualTo("FAILED");
    assertThat(jdbc.queryForObject("SELECT failure_code FROM payments WHERE id=?", String.class, f.payment())).isEqualTo("RECONCILED_FAILED");
    assertThat(jdbc.queryForObject("SELECT provider_status FROM payments WHERE id=?", String.class, f.payment())).isEqualTo("DECLINED_DYNAMIC");
    assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, f.order())).isEqualTo("PAYMENT_FAILED");
    assertThat(integer("SELECT available_quantity FROM inventories WHERE sku_id=?", f.sku())).isEqualTo(12);
    assertThat(integer("SELECT reserved_quantity FROM inventories WHERE sku_id=?", f.sku())).isZero();
    assertThat(integer("SELECT COUNT(*) FROM inventory_movements WHERE payment_id=? AND type='RELEASE'", f.payment())).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT status FROM member_coupons WHERE id=?", String.class, f.coupon())).isEqualTo("AVAILABLE");
    assertThat(jdbc.queryForObject("SELECT reserved_order_id FROM member_coupons WHERE id=?", Long.class, f.coupon())).isNull();
    assertThat(quantity(f)).isEqualTo(5);
    assertThat(integer("SELECT COUNT(*) FROM deliveries WHERE order_id=?", f.order())).isZero();
    assertThat(integer("SELECT COUNT(*) FROM member_memberships WHERE member_id=?", f.member())).isZero();
  }

  @Test
  void processingBillingSuccessQueriesBillingOutsideTransactionAndKeepsOneTimeCart() {
    Fixture f = fixture(5);
    jdbc.update("UPDATE payments SET type='BILLING',status='PROCESSING' WHERE id=?", f.payment());
    jdbc.update("UPDATE orders SET source='SUBSCRIPTION' WHERE id=?", f.order());
    when(billingProvider.isConfigured()).thenReturn(true);
    when(billingProvider.queryCharge(anyString())).thenAnswer(invocation -> {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
      return new TossBillingAdapter.ChargeResult("SUCCEEDED", "BILLING_DONE");
    });
    new TransactionTemplate(manager).executeWithoutResult(tx -> {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
      assertThat(service.reconcile(f.payment()).status()).isEqualTo("SUCCEEDED");
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
      tx.setRollbackOnly();
    });
    assertThat(jdbc.queryForObject("SELECT status FROM payments WHERE id=?", String.class, f.payment())).isEqualTo("SUCCEEDED");
    assertThat(integer("SELECT reconciliation_attempts FROM payments WHERE id=?", f.payment())).isEqualTo(1);
    assertThat(quantity(f)).isEqualTo(5);
    assertThat(jdbc.queryForObject("SELECT provider_status FROM payments WHERE id=?", String.class, f.payment())).isEqualTo("BILLING_DONE");
    verifyNoInteractions(provider);
  }

  @Test
  void failureAfterCartMutationRollsBackEntireCompletionButKeepsCommittedStartAttempt() {
    Fixture f = fixture(5);
    succeed();
    doThrow(new IllegalStateException("after cart mutation"))
        .when(notifications).create(f.member(), "ORDER_PAID", "ORDER", f.order());
    assertThatThrownBy(() -> service.reconcile(f.payment())).isInstanceOf(IllegalStateException.class);
    assertThat(jdbc.queryForObject("SELECT status FROM payments WHERE id=?", String.class, f.payment())).isEqualTo("UNKNOWN");
    assertThat(integer("SELECT reconciliation_attempts FROM payments WHERE id=?", f.payment())).isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, f.order())).isEqualTo("PAYMENT_PENDING");
    assertThat(quantity(f)).isEqualTo(5);
    assertThat(integer("SELECT version FROM carts WHERE id=?", f.cart())).isEqualTo(7);
    assertThat(jdbc.queryForObject("SELECT updated_at FROM carts WHERE id=?", java.sql.Timestamp.class, f.cart())).isEqualTo(SecondaryReadFixtures.stamp());
    assertThat(integer("SELECT reserved_quantity FROM inventories WHERE sku_id=?", f.sku())).isEqualTo(2);
    assertThat(integer("SELECT COUNT(*) FROM inventory_movements WHERE payment_id=?", f.payment())).isZero();
    assertThat(integer("SELECT COUNT(*) FROM deliveries WHERE order_id=?", f.order())).isZero();
    assertThat(integer("SELECT COUNT(*) FROM member_memberships WHERE member_id=?", f.member())).isZero();
    assertThat(jdbc.queryForObject("SELECT status FROM member_coupons WHERE id=?", String.class, f.coupon())).isEqualTo("RESERVED");
  }

  @Test
  void overlappingProviderCallbacksCompleteOnceWithoutDuplicateEffects() throws Exception {
    Fixture f = fixture(5);
    CountDownLatch queried = new CountDownLatch(2);
    when(provider.isConfigured()).thenReturn(true);
    when(provider.queryPayment(anyString(), any(), any())).thenAnswer(invocation -> {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
      queried.countDown();
      assertThat(queried.await(10, TimeUnit.SECONDS)).isTrue();
      return new TossPaymentAdapter.ConfirmResult("SUCCEEDED", "DONE");
    });
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> service.reconcile(f.payment()));
      var second = executor.submit(() -> service.reconcile(f.payment()));
      assertThat(first.get(15, TimeUnit.SECONDS).status()).isEqualTo("SUCCEEDED");
      assertThat(second.get(15, TimeUnit.SECONDS).status()).isEqualTo("SUCCEEDED");
    }
    assertThat(quantity(f)).isEqualTo(3);
    assertThat(integer("SELECT version FROM carts WHERE id=?", f.cart())).isEqualTo(8);
    assertThat(jdbc.queryForObject("SELECT status FROM member_coupons WHERE id=?", String.class, f.coupon())).isEqualTo("USED");
    assertThat(integer("SELECT COUNT(*) FROM membership_reevaluation_requests WHERE member_id=?", f.member())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM member_memberships WHERE member_id=?", f.member())).isZero();
    reevaluation.processDue(1000);
    assertThat(integer("SELECT COUNT(*) FROM member_memberships WHERE member_id=?", f.member())).isEqualTo(1);
    assertThat(integer("SELECT reconciliation_attempts FROM payments WHERE id=?", f.payment())).isEqualTo(2);
    assertThat(integer("SELECT COUNT(*) FROM inventory_movements WHERE payment_id=?", f.payment())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM deliveries WHERE order_id=?", f.order())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM notifications WHERE member_id=? AND reference_id=? AND type='ORDER_PAID'", f.member(), f.order())).isEqualTo(1);
    assertError(f, 409, "PAYMENT_RECONCILIATION_NOT_ALLOWED");
    assertThat(integer("SELECT version FROM carts WHERE id=?", f.cart())).isEqualTo(8);
    assertThat(integer("SELECT reconciliation_attempts FROM payments WHERE id=?", f.payment())).isEqualTo(2);
  }

  @Test
  void successfulReconciliationWaitsForMemberBeforeQuickReorderNeedsItsCart() throws Exception {
    Fixture f = fixture(5);
    jdbc.update("""
        UPDATE categories category JOIN products product ON product.category_id=category.id
        JOIN skus sku ON sku.product_id=product.id SET category.active=true WHERE sku.id=?
        """, f.sku());
    succeed();

    try (var executor = Executors.newSingleThreadExecutor()) {
      var result = new TransactionTemplate(manager).execute(status -> {
        assertThat(jdbc.queryForObject("SELECT id FROM members WHERE id=? FOR UPDATE",
            Long.class, f.member())).isEqualTo(f.member());
        var reconciliation = executor.submit(() -> service.reconcile(f.payment()));
        awaitMemberLockWait(f.member());
        assertThat(orders.reorder(f.member(), f.order(), "concurrent-reconciliation").cartVersion())
            .isEqualTo(8);
        return reconciliation;
      });
      assertThat(result.get(15, TimeUnit.SECONDS).status()).isEqualTo("SUCCEEDED");
    }

    assertThat(quantity(f)).isEqualTo(5);
    assertThat(integer("SELECT version FROM carts WHERE id=?", f.cart())).isEqualTo(9);
    assertThat(integer("SELECT COUNT(*) FROM membership_reevaluation_requests WHERE member_id=?",
        f.member())).isEqualTo(1);
    assertThat(integer("SELECT COUNT(*) FROM inventory_movements WHERE payment_id=? AND type='DEDUCT'",
        f.payment())).isEqualTo(1);
  }

  private void awaitMemberLockWait(long memberId) {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    int waiting;
    do {
      waiting = integer("""
          SELECT COUNT(*) FROM performance_schema.data_lock_waits waiters
          JOIN performance_schema.data_locks held
            ON held.ENGINE_LOCK_ID=waiters.BLOCKING_ENGINE_LOCK_ID AND held.ENGINE=waiters.ENGINE
          JOIN performance_schema.threads holder ON holder.THREAD_ID=held.THREAD_ID
          WHERE holder.PROCESSLIST_ID=CONNECTION_ID() AND held.OBJECT_SCHEMA=DATABASE()
            AND held.OBJECT_NAME='members' AND held.INDEX_NAME='PRIMARY' AND held.LOCK_DATA=?
          """, Long.toString(memberId));
      if (waiting > 0) return;
      LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
    } while (System.nanoTime() < deadline);
    assertThat(waiting).as("reconciliation observed waiting for the quick reorder member lock")
        .isPositive();
  }

  private void succeed() {
    when(provider.isConfigured()).thenReturn(true);
    when(provider.queryPayment(anyString(), any(), any())).thenReturn(new TossPaymentAdapter.ConfirmResult("SUCCEEDED", "DONE"));
  }

  private int quantity(Fixture f) { return integer("SELECT quantity FROM cart_items WHERE cart_id=? AND sku_id=?", f.cart(), f.sku()); }

  private void assertError(Fixture f, int status, String code) {
    assertThatThrownBy(() -> service.reconcile(f.payment())).isInstanceOfSatisfying(CommerceException.class, e -> {
      assertThat(e.status()).isEqualTo(status);
      assertThat(e.code()).isEqualTo(code);
    });
  }

  private Fixture fixture(Integer cartQuantity) {
    return new TransactionTemplate(manager).execute(status -> {
      var fixtures = new SecondaryReadFixtures(jdbc, entities);
      long member = fixtures.member();
      var category = fixtures.category(false);
      var product = fixtures.product(category, fixtures.brand(true), "DOG", "PUBLIC");
      var sku = fixtures.sku(product, SkuStatus.ACTIVE, 10);
      long order = fixtures.order(member, "ONE_TIME", "PAYMENT_PENDING", new BigDecimal("123.45"), null);
      fixtures.item(order, sku);
      jdbc.update("UPDATE order_items SET quantity=2 WHERE order_id=?", order);
      jdbc.update("UPDATE inventories SET reserved_quantity=2 WHERE sku_id=?", sku.getId());
      long payment = fixtures.payment(order, "NORMAL", "UNKNOWN", 1);
      jdbc.update("UPDATE payments SET payment_key=? WHERE id=?", "fixture-key-" + payment, payment);
      jdbc.update("INSERT INTO carts(member_id,version,created_at,updated_at) VALUES (?,7,?,?)", member, SecondaryReadFixtures.stamp(), SecondaryReadFixtures.stamp());
      long cart = fixtures.lastId();
      if (cartQuantity != null) jdbc.update("INSERT INTO cart_items(cart_id,sku_id,quantity) VALUES (?,?,?)", cart, sku.getId(), cartQuantity);
      jdbc.update("INSERT INTO coupons(name,discount_type,discount_value,minimum_order_amount,valid_from,valid_until,active) VALUES ('T06 recovery','FIXED_AMOUNT',1,0,'2026-01-01','2027-01-01',true)");
      long coupon = fixtures.lastId();
      jdbc.update("INSERT INTO member_coupons(member_id,coupon_id,status,reserved_order_id,issued_at) VALUES (?,?,'RESERVED',?,?)", member, coupon, order, SecondaryReadFixtures.stamp());
      return new Fixture(member, order, payment, sku.getId(), cart, fixtures.lastId());
    });
  }

  private int integer(String sql, Object... args) { return jdbc.queryForObject(sql, Integer.class, args); }
  private record Fixture(long member, long order, long payment, long sku, long cart, long coupon) {}
}
