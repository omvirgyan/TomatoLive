package com.tomatolive.dispatch.transformer;

import java.util.List;

import com.tomatolive.dispatch.dto.response.OfferAcceptResponse;
import com.tomatolive.dispatch.dto.response.OfferResponse;
import com.tomatolive.dispatch.entity.Offer;
import com.tomatolive.order.enums.OrderStatus;
import org.springframework.stereotype.Component;

@Component
public class OfferTransformer {

	public OfferResponse toOfferResponse(Offer offer) {
		return new OfferResponse(
				offer.getId(),
				offer.getOrderId(),
				offer.getRiderId(),
				offer.getStatus(),
				offer.getExpiresAt(),
				offer.getCreatedAt()
		);
	}

	public List<OfferResponse> toOfferResponses(List<Offer> offers) {
		return offers.stream().map(this::toOfferResponse).toList();
	}

	public OfferAcceptResponse toOfferAcceptResponse(Offer offer, OrderStatus orderStatus) {
		return new OfferAcceptResponse(
				offer.getId(),
				offer.getOrderId(),
				offer.getRiderId(),
				offer.getStatus(),
				orderStatus
		);
	}

}
