package com.pawcycle.backend.commerce.coupon.api;

import com.pawcycle.backend.commerce.coupon.application.MemberCouponQueryService;
import com.pawcycle.backend.member.application.AuthenticatedMemberPrincipal;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/coupons")
public class MemberCouponController {
  private final MemberCouponQueryService memberCoupons;

  public MemberCouponController(MemberCouponQueryService memberCoupons) {
    this.memberCoupons = memberCoupons;
  }

  @GetMapping
  public List<MemberCouponResponse> list(
      @AuthenticationPrincipal AuthenticatedMemberPrincipal principal) {
    return memberCoupons.coupons(principal.memberId()).stream().map(MemberCouponResponse::from).toList();
  }
}
