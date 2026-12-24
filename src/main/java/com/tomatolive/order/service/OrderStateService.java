package com.tomatolive.order.service;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.ConflictException;
import com.tomatolive.order.dto.request.UpdateOrderStatusRequest;
import com.tomatolive.order.dto.response.OrderResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;

@Service
public class OrderStateService {

	private static final Logger log = LoggerFactory.getLogger(OrderStateService.class);
	private static final int MAX_DEADLOCK_ATTEMPTS = 3;

	private final OrderStateTransactionService transactionService;

	public OrderStateService(OrderStateTransactionService transactionService) {
		this.transactionService = transactionService;
	}

	public OrderResponse transitionStatus(
			Long orderId,
			UpdateOrderStatusRequest request,
			AuthenticatedUser actor
	) {
		for (int attempt = 1; attempt <= MAX_DEADLOCK_ATTEMPTS; attempt++) {
			try {
				return transactionService.transitionInNewTransaction(orderId, request, actor);
			} catch (PessimisticLockingFailureException ex) {
				if (attempt == MAX_DEADLOCK_ATTEMPTS) {
					throw new ConflictException("LOCK_CONFLICT", "Concurrent modification conflict, please retry");
				}
				log.warn("Lock/deadlock retry attempt={} orderId={}", attempt, orderId);
				sleepBackoff(attempt);
			}
		}
		throw new ConflictException("LOCK_CONFLICT", "Concurrent modification conflict, please retry");
	}

	private static void sleepBackoff(int attempt) {
		try {
			Thread.sleep(30L * attempt);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
	}

}
