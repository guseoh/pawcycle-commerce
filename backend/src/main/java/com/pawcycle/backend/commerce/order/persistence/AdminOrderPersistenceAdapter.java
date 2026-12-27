package com.pawcycle.backend.commerce.order.persistence;

import com.pawcycle.backend.commerce.order.model.OrderReadModel.AdminOrderView;
import com.pawcycle.backend.commerce.order.domain.CommerceOrderEntity;
import com.pawcycle.backend.commerce.order.persistence.CommerceOrderRepository;
import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class AdminOrderPersistenceAdapter {
  private final CommerceOrderRepository orders;
  private final EntityManager queries;

  public AdminOrderPersistenceAdapter(CommerceOrderRepository orders, EntityManager queries) {
    this.orders = orders;
    this.queries = queries;
  }

  @Transactional(readOnly = true)
  public List<AdminOrderView> findAll() {
    // The list has no page limit: read only its columns instead of managing one entity per order.
    return queries.createQuery("""
        select new com.pawcycle.backend.commerce.order.persistence.OrderReadRows$AdminSummary(
            o.id, o.orderNumber, o.memberId, o.status, o.paymentAmount, o.createdAt)
        from CommerceOrderEntity o order by o.id desc
        """, OrderReadRows.AdminSummary.class)
        .getResultList().stream().map(OrderReadRows.AdminSummary::toView).toList();
  }

  @Transactional(readOnly = true)
  public AdminOrderView find(long orderId) {
    return orders.findById(orderId).map(this::view).orElse(null);
  }

  private AdminOrderView view(CommerceOrderEntity order) {
    return new AdminOrderView(
        order.getId(),
        order.getOrderNumber(),
        order.getMemberId(),
        order.getStatus(),
        order.getPaymentAmount(),
        Timestamp.from(order.getCreatedAt().toInstant(ZoneOffset.UTC)));
  }

}
