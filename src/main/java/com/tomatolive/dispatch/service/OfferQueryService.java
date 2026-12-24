package com.tomatolive.dispatch.service;

import java.time.Clock;
import java.util.List;

import com.tomatolive.dispatch.dto.response.OfferResponse;
import com.tomatolive.dispatch.repository.OfferRepository;
import com.tomatolive.dispatch.transformer.OfferTransformer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OfferQueryService {

	private final OfferRepository offerRepository;
	private final OfferTransformer offerTransformer;
	private final Clock clock;

	public OfferQueryService(
			OfferRepository offerRepository,
			OfferTransformer offerTransformer,
			Clock clock
	) {
		this.offerRepository = offerRepository;
		this.offerTransformer = offerTransformer;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public List<OfferResponse> getActivePendingOffersForRider(Long riderId) {
		return offerTransformer.toOfferResponses(
				offerRepository.findActivePendingOffersForRider(riderId, clock.instant())
		);
	}

}
