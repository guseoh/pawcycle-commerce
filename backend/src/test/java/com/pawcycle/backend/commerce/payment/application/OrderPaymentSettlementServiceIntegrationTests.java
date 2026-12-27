package com.pawcycle.backend.commerce.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pawcycle.backend.support.SecondaryReadFixtures;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The settlement effects belong to the caller's payment transaction and never commit on their own. */
@SpringBootTest
@ActiveProfiles("test")
class OrderPaymentSettlementServiceIntegrationTests {
  @Autowired OrderPaymentSettlementService settlement;
  @Autowired JdbcTemplate jdbc;
  @Autowired EntityManager entities;
  @Autowired PlatformTransactionManager manager;
  private long member;
  private long order;

  @BeforeEach
  void setUp() {
    new TransactionTemplate(manager).executeWithoutResult(status -> {
      var fixtures = new SecondaryReadFixtures(jdbc, entities);
      member = fixtures.member();
      order = fixtures.order(member, "ONE_TIME", "PAYMENT_PENDING", new BigDecimal("123.45"), null);
    });
  }

  @AfterEach
  void cleanUp() {
    new TransactionTemplate(manager).executeWithoutResult(status -> {
      jdbc.update("DELETE FROM membership_reevaluation_requests WHERE member_id=?", member);
      jdbc.update("DELETE FROM notifications WHERE member_id=?", member);
      jdbc.update("DELETE FROM deliveries WHERE order_id=?", order);
      jdbc.update("DELETE FROM orders WHERE id=?", order);
      jdbc.update("DELETE FROM members WHERE id=?", member);
    });
  }

  @Test
  void settlementOutsideATransactionIsRefusedWithoutPartialEffects() {
    assertThatThrownBy(() -> settlement.deductInventory(List.of(), 1L))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThatThrownBy(() -> settlement.finalizeOrderPaidSideEffects(order, member))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertEffects(0);
  }

  @Test
  void settlementCommitsAndRollsBackWithTheCallerTransaction() {
    new TransactionTemplate(manager).executeWithoutResult(status -> {
      settlement.finalizeOrderPaidSideEffects(order, member);
      assertEffects(1);
      status.setRollbackOnly();
    });
    assertEffects(0);

    new TransactionTemplate(manager)
        .executeWithoutResult(status -> settlement.finalizeOrderPaidSideEffects(order, member));
    assertEffects(1);
  }

  private void assertEffects(int expected) {
    assertThat(count("SELECT COUNT(*) FROM deliveries WHERE order_id=?", order)).isEqualTo(expected);
    assertThat(count("SELECT COUNT(*) FROM notifications WHERE type='ORDER_PAID' AND reference_id=?", order))
        .isEqualTo(expected);
    assertThat(count("SELECT COUNT(*) FROM membership_reevaluation_requests WHERE member_id=?", member))
        .isEqualTo(expected);
  }

  private int count(String sql, long id) {
    return jdbc.queryForObject(sql, Integer.class, id);
  }
}
