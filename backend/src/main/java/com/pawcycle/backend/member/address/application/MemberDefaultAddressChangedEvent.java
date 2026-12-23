package com.pawcycle.backend.member.address.application;

/** In-transaction domain event emitted when a member's default shipping address changes. */
public record MemberDefaultAddressChangedEvent(long memberId) {}
