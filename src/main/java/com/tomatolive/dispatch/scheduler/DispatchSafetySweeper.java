package com.tomatolive.dispatch.scheduler;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import com.tomatolive.dispatch.enums.OfferStatus;
import com.tomatolive.dispatch.publisher.DispatchOutboxPublisher;
import com.tomatolive.dispatch.repository.OfferRepository;
import com.tomatolive.dispatch.service.DispatchProperties;
import com.tomatolive.dispatch.service.OfferExpiryService;
import com.tomatolive.order.service.OrderQueryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class DispatchSafetySweeper {

	private static final Logger log = LoggerFactory.getLogger(DispatchSafetySweeper.class);

	private final OfferRepository offerRepository;
	private final OfferExpiryService offerExpiryService;
	private final OrderQueryService orderQueryService;
	private final DispatchOutboxPublisher outboxPublisher;
	private final DispatchProperties properties;
	private final TransactionTemplate transactionTemplate;
	private final Clock clock;

	public DispatchSafetySweeper(
			OfferRepository offerRepository,
			OfferExpiryService offerExpiryService,
			OrderQueryService orderQueryService,
			DispatchOutboxPublisher outboxPublisher,
			DispatchProperties properties,
			TransactionTemplate transactionTemplate,
			Clock clock
	) {
		this.offerRepository = offerRepository;
		this.offerExpiryService = offerExpiryService;
		this.orderQueryService = orderQueryService;
		this.outboxPublisher = outboxPublisher;
		this.properties = properties;
		this.transactionTemplate = transactionTemplate;
		this.clock = clock;
	}

	/**
	 * 10-second safety sweeper recovering:
	 * 1. Overdue PENDING offers whose timer message was missed or delayed.
	 * 2. READY orders with no rider_id and no pending offer (lost/delayed dispatch recovery).
	 */
	@Scheduled(fixedDelayString = "${app.dispatch.sweeper-interval-ms:10000}")
	public void sweep() {
		sweepOverdueOffers();
		sweepStuckReadyOrders();
	}

	public int sweepOverdueOffers() {
		List<Long> overdueOfferIds = offerRepository.findOverduePendingOfferIds(clock.instant());
		int expired = 0;
		for (Long offerId : overdueOfferIds) {
			try {
				if (offerExpiryService.expireOffer(offerId)) {
					expired++;
				}
			} catch (Exception ex) {
				log.warn("Safety sweeper failed expiring offerId={}: {}", offerId, ex.getMessage());
			}
		}
		if (expired > 0) {
			log.info("Safety sweeper recovered {} overdue offer(s)", expired);
		}
		return expired;
	}

	public int sweepStuckReadyOrders() {
		Instant cutoff = clock.instant().minusSeconds(properties.getSweeperReadyGraceSeconds());
		List<Long> readyOrderIds = orderQueryService.findReadyUnassignedOrderIdsBefore(cutoff);
		int requeued = 0;
		for (Long orderId : readyOrderIds) {
			try {
				Boolean didEnqueue = transactionTemplate.execute(status -> {
					if (offerRepository.existsByOrderIdAndStatus(orderId, OfferStatus.PENDING)) {
						return false;
					}
					outboxPublisher.enqueueDispatch(orderId);
					return true;
				});
				if (Boolean.TRUE.equals(didEnqueue)) {
					requeued++;
				}
			} catch (Exception ex) {
				log.warn("Safety sweeper failed requeuing orderId={}: {}", orderId, ex.getMessage());
			}
		}
		if (requeued > 0) {
			log.info("Safety sweeper requeued {} READY unassigned order(s)", requeued);
		}
		return requeued;
	}

}
