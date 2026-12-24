package com.tomatolive.dispatch.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;

@Service
public class OfferExpiryService {

	private static final Logger log = LoggerFactory.getLogger(OfferExpiryService.class);
	private static final int MAX_LOCK_RETRIES = 3;

	private final OfferExpiryTransactionService transactionService;

	public OfferExpiryService(OfferExpiryTransactionService transactionService) {
		this.transactionService = transactionService;
	}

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
