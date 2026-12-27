package com.pawcycle.backend.commerce.coupon.application;

import com.pawcycle.backend.commerce.coupon.model.MemberCouponView;
import com.pawcycle.backend.commerce.coupon.persistence.CouponPersistenceAdapter;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MemberCouponQueryService {
  private final CouponPersistenceAdapter coupons;

  public MemberCouponQueryService(CouponPersistenceAdapter coupons) {
    this.coupons = coupons;
  }

  @Transactional(readOnly = true)
  public List<MemberCouponView> coupons(long memberId) {
    return List.copyOf(coupons.findForMember(memberId));
  }
}
