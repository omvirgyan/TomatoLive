package com.tomatolive.dispatch.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class DispatchService {

	private static final int MAX_LOCK_RETRIES = 3;

	private final DispatchTransactionService transactionService;

	public DispatchOutcome dispatchOrder(Long orderId) {
		for (int attempt = 1; attempt <= MAX_LOCK_RETRIES; attempt++) {
			try {
				return transactionService.dispatchInNewTransaction(orderId);
			} catch (PessimisticLockingFailureException ex) {
				if (attempt == MAX_LOCK_RETRIES) {
					throw ex;
				}
				log.warn("Dispatch lock retry attempt={} orderId={}", attempt, orderId);
				sleepBackoff(attempt);
			}
		}
		return DispatchOutcome.SKIPPED;
	}

	private static void sleepBackoff(int attempt) {
		try {
			Thread.sleep(25L * attempt);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
	}

	public enum DispatchOutcome {
		OFFERED,
		NO_RIDER,
		SKIPPED
	}

}
