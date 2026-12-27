package com.tomatolive.dispatch.service;

import com.tomatolive.dispatch.enums.OfferStatus;
import com.tomatolive.dispatch.repository.OfferRepository;
import com.tomatolive.order.service.OrderQueryService;
import com.tomatolive.rider.service.RiderService;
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
	private final OrderQueryService orderQueryService;
	private final RiderService riderService;
	private final OfferRepository offerRepository;
	private final DispatchProperties properties;

	/**
	 * Dispatches a READY order. During surge (READY unassigned orders > free riders with
	 * scarce capacity available), prioritizes the longest-waiting unassigned READY order first
	 * before dispatching the requested order.
	 */
	public DispatchOutcome dispatchOrder(Long orderId) {
		if (properties.isSurgeEnabled()) {
			long readyUnassigned = orderQueryService.countReadyUnassignedOrders();
			long freeRiders = riderService.countRidersWithFreeCapacity();
			if (readyUnassigned > freeRiders && freeRiders > 0) {
				orderQueryService.findOrderByIdOptional(orderId)
						.map(order -> order.getReadyAt())
						.ifPresent(requestedReadyAt -> {
							for (Long oldestId : orderQueryService.findOlderReadyUnassignedOrderIds(requestedReadyAt)) {
								if (!oldestId.equals(orderId)
										&& !offerRepository.existsByOrderIdAndStatus(oldestId, OfferStatus.PENDING)) {
									log.info("Surge priority: dispatching longest-waiting orderId={} ahead of orderId={}",
											oldestId, orderId);
									dispatchSingleWithRetry(oldestId);
									break;
								}
							}
						});
			}
		}
		return dispatchSingleWithRetry(orderId);
	}

	private DispatchOutcome dispatchSingleWithRetry(Long orderId) {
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
