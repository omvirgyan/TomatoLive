package com.tomatolive.dispatch.repository;

/**
 * Lightweight non-entity projection carrying only the foreign keys required
 * to acquire locks in strict global order (order -> rider -> offer) without
 * hydrating the Offer entity into Hibernate's 1st-level persistence context
 * before locks are held.
 */
public record OfferLockTarget(Long orderId, Long riderId) {
}
