package com.tomatolive.dispatch.service;

import java.time.Clock;
import java.util.List;

import com.tomatolive.dispatch.dto.response.OfferResponse;
import com.tomatolive.dispatch.enums.OfferStatus;
import com.tomatolive.dispatch.repository.OfferRepository;
import com.tomatolive.dispatch.transformer.OfferTransformer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OfferQueryService {

	private final OfferRepository offerRepository;
	private final OfferTransformer offerTransformer;
	private final Clock clock;

	@Transactional(readOnly = true)
	public List<OfferResponse> getActivePendingOffersForRider(Long riderId) {
		return offerTransformer.toOfferResponses(
				offerRepository.findActivePendingOffersForRider(riderId, clock.instant())
		);
	}

	@Transactional(readOnly = true)
	public long countExpiredOffers(Long orderId) {
		return offerRepository.countByOrderIdAndStatus(orderId, OfferStatus.EXPIRED);
	}

}
