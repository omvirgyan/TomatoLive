package com.tomatolive.order.state;

import java.util.Objects;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.ConflictException;
import com.tomatolive.common.exception.ForbiddenException;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.enums.PaymentStatus;
import com.tomatolive.user.enums.UserRole;
import org.springframework.stereotype.Component;

@Component
public class OrderStateMachine {

	public void validateTransition(Order order, OrderStatus target, AuthenticatedUser actor) {
		OrderStatus current = order.getStatus();
		if (current == target) {
			// Ensure foreign non-participants cannot probe current order state
			ensureParticipantOrAdmin(order, actor);
			throw new ConflictException(
					"INVALID_STATE_TRANSITION",
					"Order is already in status " + current
			);
		}

		// 1. Validate that the state transition itself exists in the state machine
		if (!isAllowedTransition(current, target)) {
			// Ensure foreign non-participants cannot probe arbitrary transitions
			ensureParticipantOrAdmin(order, actor);
			throw new ConflictException(
					"INVALID_STATE_TRANSITION",
					"Transition from " + current + " to " + target + " is not allowed"
			);
		}

		// 2. Validate actor role, resource ownership, and domain preconditions per transition
		switch (target) {
			case ACCEPTED -> {
				requireRestaurantOwner(order, actor);
				if (order.getPaymentStatus() != PaymentStatus.PAID) {
					throw new ConflictException(
							"PAYMENT_REQUIRED",
							"Order payment must be PAID before restaurant acceptance"
					);
				}
			}
			case READY -> requireRestaurantOwner(order, actor);
			case PICKED_UP -> {
				if (actor.role() != UserRole.RIDER) {
					throw new ForbiddenException("ROLE_FORBIDDEN", "Only the assigned rider can mark order PICKED_UP");
				}
				if (order.getRiderId() == null) {
					throw new ConflictException("RIDER_NOT_ASSIGNED", "Order has no assigned rider");
				}
				if (!Objects.equals(order.getRiderId(), actor.userId())) {
					throw new ForbiddenException("NOT_ASSIGNED_RIDER", "Only the assigned rider can pick up this order");
				}
			}
			case DELIVERED -> {
				if (actor.role() != UserRole.RIDER) {
					throw new ForbiddenException("ROLE_FORBIDDEN", "Only the assigned rider can mark order DELIVERED");
				}
				if (order.getRiderId() == null) {
					throw new ConflictException("RIDER_NOT_ASSIGNED", "Order has no assigned rider");
				}
				if (!Objects.equals(order.getRiderId(), actor.userId())) {
					throw new ForbiddenException("NOT_ASSIGNED_RIDER", "Only the assigned rider can deliver this order");
				}
			}
			case CANCELLED -> {
				if (current == OrderStatus.PLACED) {
					requirePlacedCanceller(order, actor);
				} else {
					// ACCEPTED or READY -> CANCELLED: restaurant or admin only
					requireRestaurantOrAdmin(order, actor);
				}
			}
			default -> throw new ConflictException(
					"INVALID_STATE_TRANSITION",
					"Transition from " + current + " to " + target + " is not allowed"
			);
		}
	}

	public boolean isAllowedTransition(OrderStatus from, OrderStatus to) {
		return switch (from) {
			case PLACED -> to == OrderStatus.ACCEPTED || to == OrderStatus.CANCELLED;
			case ACCEPTED -> to == OrderStatus.READY || to == OrderStatus.CANCELLED;
			case READY -> to == OrderStatus.PICKED_UP || to == OrderStatus.CANCELLED;
			case PICKED_UP -> to == OrderStatus.DELIVERED;
			case DELIVERED, CANCELLED -> false;
		};
	}

	private static void ensureParticipantOrAdmin(Order order, AuthenticatedUser actor) {
		boolean participant = switch (actor.role()) {
			case ADMIN -> true;
			case CUSTOMER -> Objects.equals(order.getCustomerId(), actor.userId());
			case RESTAURANT -> Objects.equals(order.getRestaurantId(), actor.userId());
			case RIDER -> order.getRiderId() != null && Objects.equals(order.getRiderId(), actor.userId());
		};
		if (!participant) {
			throw new ForbiddenException("ORDER_ACCESS_FORBIDDEN", "You do not have access to this order");
		}
	}

	private static void requireRestaurantOwner(Order order, AuthenticatedUser actor) {
		if (actor.role() != UserRole.RESTAURANT || !Objects.equals(order.getRestaurantId(), actor.userId())) {
			throw new ForbiddenException("ROLE_FORBIDDEN", "Only the order's restaurant can perform this transition");
		}
	}

	private static void requirePlacedCanceller(Order order, AuthenticatedUser actor) {
		boolean allowed = switch (actor.role()) {
			case ADMIN -> true;
			case CUSTOMER -> Objects.equals(order.getCustomerId(), actor.userId());
			case RESTAURANT -> Objects.equals(order.getRestaurantId(), actor.userId());
			case RIDER -> false;
		};
		if (!allowed) {
			throw new ForbiddenException("ROLE_FORBIDDEN", "You are not authorized to cancel this order");
		}
	}

	private static void requireRestaurantOrAdmin(Order order, AuthenticatedUser actor) {
		boolean allowed = actor.role() == UserRole.ADMIN
				|| (actor.role() == UserRole.RESTAURANT && Objects.equals(order.getRestaurantId(), actor.userId()));
		if (!allowed) {
			throw new ForbiddenException(
					"ROLE_FORBIDDEN",
					"Only the restaurant or an admin can cancel an order after acceptance"
			);
		}
	}

}
