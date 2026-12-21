package com.pawcycle.backend.subscription.application;

import com.pawcycle.backend.member.address.application.MemberDefaultAddressChangedEvent;
import com.pawcycle.backend.subscription.persistence.SubscriptionShippingPersistenceAdapter;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Releases subscription address-missing holds synchronously within the address-update transaction. */
@Component
class SubscriptionAddressEventListener {
  private final SubscriptionShippingPersistenceAdapter subscriptionShipping;

  SubscriptionAddressEventListener(SubscriptionShippingPersistenceAdapter subscriptionShipping) {
    this.subscriptionShipping = subscriptionShipping;
  }

  @EventListener
  void onDefaultAddressChanged(MemberDefaultAddressChangedEvent event) {
    subscriptionShipping.releaseAddressHolds(event.memberId());
  }
}
