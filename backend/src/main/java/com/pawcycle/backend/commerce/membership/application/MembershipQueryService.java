package com.pawcycle.backend.commerce.membership.application;

import com.pawcycle.backend.commerce.membership.model.MembershipView;
import com.pawcycle.backend.commerce.membership.persistence.MembershipQueryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MembershipQueryService {
  private final MembershipQueryRepository membership;

  public MembershipQueryService(MembershipQueryRepository membership) {
    this.membership = membership;
  }

  @Transactional(readOnly = true)
  public MembershipView membership(long memberId) {
    return membership.findForMember(memberId);
  }
}
