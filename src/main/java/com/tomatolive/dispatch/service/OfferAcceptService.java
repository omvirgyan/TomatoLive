package com.tomatolive.dispatch.service;

import com.tomatolive.common.exception.ConflictException;
import com.tomatolive.dispatch.dto.response.OfferAcceptResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;

@Service
public class OfferAcceptService {

	private static final Logger log = LoggerFactory.getLogger(OfferAcceptService.class);
	private static final int MAX_LOCK_RETRIES = 3;

	private final OfferAcceptTransactionService transactionService;

	public OfferAcceptService(OfferAcceptTransactionService transactionService) {
		this.transactionService = transactionService;
	}

	public OfferAcceptResponse acceptOffer(Long riderId, Long offerId) {
		for (int attempt = 1; attempt <= MAX_LOCK_RETRIES; attempt++) {
			try {
				return transactionService.acceptInNewTransaction(riderId, offerId);
			} catch (PessimisticLockingFailureException ex) {
				if (attempt == MAX_LOCK_RETRIES) {
					throw new ConflictException("LOCK_CONFLICT", "Concurrent offer update conflict, please retry");
				}
				log.warn("Offer accept lock retry attempt={} riderId={} offerId={}", attempt, riderId, offerId);
				sleepBackoff(attempt);
			}
		}
		throw new ConflictException("LOCK_CONFLICT", "Concurrent offer update conflict, please retry");
	}

	private static void sleepBackoff(int attempt) {
		try {
			Thread.sleep(30L * attempt);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
	}

}
