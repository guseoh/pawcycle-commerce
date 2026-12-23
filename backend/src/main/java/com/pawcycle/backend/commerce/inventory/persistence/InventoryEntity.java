package com.pawcycle.backend.commerce.inventory.persistence;

import com.pawcycle.backend.catalog.sku.domain.Sku;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

@Entity
@Table(name = "inventories")
public class InventoryEntity {
  @Id
  @Column(name = "sku_id")
  private Long skuId;

  @OneToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "sku_id", insertable = false, updatable = false)
  private Sku sku;

  @Column(name = "available_quantity", nullable = false)
  private int availableQuantity;

  @Column(name = "reserved_quantity", nullable = false)
  private int reservedQuantity;

  @Column(nullable = false)
  private long version;

  protected InventoryEntity() {}

  public InventoryEntity(long skuId) {
    this.skuId = skuId;
  }

  public long skuId() {
    return skuId;
  }

  public int availableQuantity() {
    return availableQuantity;
  }

  public int reservedQuantity() {
    return reservedQuantity;
  }

  public long version() {
    return version;
  }

  public void release(int quantity) {
    requirePositive(quantity);
    if (reservedQuantity < quantity) {
      throw new IllegalStateException("Cannot release " + quantity + " when reserved=" + reservedQuantity);
    }
    availableQuantity += quantity;
    reservedQuantity -= quantity;
    version++;
  }

  public void deduct(int quantity) {
    requirePositive(quantity);
    if (reservedQuantity < quantity) {
      throw new IllegalStateException("Cannot deduct " + quantity + " when reserved=" + reservedQuantity);
    }
    reservedQuantity -= quantity;
    version++;
  }

  public void restore(int quantity) {
    requirePositive(quantity);
    availableQuantity += quantity;
    version++;
  }

  public void adjust(int delta) {
    if (availableQuantity + delta < 0) {
      throw new IllegalStateException("Cannot adjust available=" + availableQuantity + " by delta=" + delta);
    }
    availableQuantity += delta;
    version++;
  }

  private static void requirePositive(int quantity) {
    if (quantity <= 0) {
      throw new IllegalArgumentException("Quantity must be positive: " + quantity);
    }
  }
}
