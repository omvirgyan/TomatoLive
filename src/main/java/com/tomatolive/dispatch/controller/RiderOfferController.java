package com.tomatolive.dispatch.controller;

import java.util.List;

import com.tomatolive.auth.security.AuthorizationGuard;
import com.tomatolive.dispatch.dto.response.OfferAcceptResponse;
import com.tomatolive.dispatch.dto.response.OfferResponse;
import com.tomatolive.dispatch.service.OfferAcceptService;
import com.tomatolive.dispatch.service.OfferQueryService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders/{id}/offers")
public class RiderOfferController {

	private final OfferQueryService offerQueryService;
	private final OfferAcceptService offerAcceptService;
	private final AuthorizationGuard authorizationGuard;

	public RiderOfferController(
			OfferQueryService offerQueryService,
			OfferAcceptService offerAcceptService,
			AuthorizationGuard authorizationGuard
	) {
		this.offerQueryService = offerQueryService;
		this.offerAcceptService = offerAcceptService;
		this.authorizationGuard = authorizationGuard;
	}

	@GetMapping
	public ResponseEntity<List<OfferResponse>> getPendingOffers(@PathVariable Long id) {
		authorizationGuard.requireSelf(id);
		return ResponseEntity.ok(offerQueryService.getActivePendingOffersForRider(id));
	}

	@PostMapping("/{offerId}/accept")
	public ResponseEntity<OfferAcceptResponse> acceptOffer(
			@PathVariable Long id,
			@PathVariable Long offerId
	) {
		authorizationGuard.requireSelf(id);
		return ResponseEntity.ok(offerAcceptService.acceptOffer(id, offerId));
	}

}
