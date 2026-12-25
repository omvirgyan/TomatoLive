package com.tomatolive.dispatch.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class OfferExpiryService {

	private static final int MAX_LOCK_RETRIES = 3;

	private final OfferExpiryTransactionService transactionService;

	public boolean expireOffer(Long offerId) {
		for (int attempt = 1; attempt <= MAX_LOCK_RETRIES; attempt++) {
			try {
				return transactionService.expireInNewTransaction(offerId);
			} catch (PessimisticLockingFailureException ex) {
				if (attempt == MAX_LOCK_RETRIES) {
					throw ex;
				}
				log.warn("Offer expiry lock retry attempt={} offerId={}", attempt, offerId);
				sleepBackoff(attempt);
			}
		}
		return false;
	}

	private static void sleepBackoff(int attempt) {
		try {
			Thread.sleep(30L * attempt);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
	}

}
