package com.tomatolive.support.service;

import java.util.List;
import java.util.Optional;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.auth.security.CurrentUserProvider;
import com.tomatolive.delay.enums.DelayReason;
import com.tomatolive.delay.service.DelayClassificationService;
import com.tomatolive.delay.service.DelayClassificationService.DelayAssessment;
import com.tomatolive.order.dto.response.OrderResponse.OrderEventResponse;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.rider.service.RiderLocationService.LiveRiderLocation;
import com.tomatolive.support.dto.request.AskSupportRequest;
import com.tomatolive.support.dto.response.SupportAnswerResponse;
import com.tomatolive.support.dto.response.SupportOrderContext;
import com.tomatolive.support.transformer.SupportTransformer;
import com.tomatolive.tracking.dto.response.EtaEstimate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class SupportService {

	private final CurrentUserProvider currentUserProvider;
	private final SupportToolsService supportToolsService;
	private final DelayClassificationService delayClassificationService;
	private final LlmSupportClient llmSupportClient;
	private final SupportTransformer supportTransformer;

	/**
	 * Authenticates the customer, enforces strict order ownership via read-only tools,
	 * invokes optional hosted LLM (falling back safely to a grounded template on absence/error/timeout),
	 * and always populates order_id, status, and delay_reason directly from backend data.
	 */
	public SupportAnswerResponse askSupport(AskSupportRequest request) {
		AuthenticatedUser customer = currentUserProvider.getCurrentUser();
		Long orderId = request.orderId();

		// 1. Run deterministic, strictly read-only backend tools bound to authenticated customer
		Order order = supportToolsService.getOrder(customer, orderId);
		List<OrderEventResponse> timeline = supportToolsService.getTimeline(customer, orderId);
		Optional<LiveRiderLocation> riderLocation = supportToolsService.getRiderLocation(customer, orderId);
		EtaEstimate eta = supportToolsService.getEta(customer, orderId);
		DelayAssessment delayAssessment = delayClassificationService.classifyOrder(order);

		SupportOrderContext ctx = new SupportOrderContext(order, timeline, riderLocation, eta, delayAssessment);

		// 2. Try optional hosted LLM; always fall back to safe grounded template on failure/timeout/no-key
		String answer = llmSupportClient.generateAnswer(request.question().trim(), ctx)
				.orElseGet(() -> buildGroundedTemplateAnswer(ctx));

		// 3. Backend ALWAYS supplies order_id, status, and delay_reason directly from DB/Redis
		return supportTransformer.toSupportAnswerResponse(answer, order, delayAssessment.reason());
	}

	private static String buildGroundedTemplateAnswer(SupportOrderContext ctx) {
		Order order = ctx.order();
		DelayReason reason = ctx.delayAssessment().reason();
		Long etaSeconds = ctx.eta().etaSeconds();

		StringBuilder sb = new StringBuilder();
		sb.append("Order #").append(order.getId()).append(" is currently ").append(order.getStatus()).append(". ");

		if (order.getStatus() == OrderStatus.DELIVERED) {
			sb.append("Your order has already been delivered.");
			return sb.toString();
		}
		if (order.getStatus() == OrderStatus.CANCELLED) {
			sb.append("This order was cancelled (payment status: ").append(order.getPaymentStatus()).append(").");
			return sb.toString();
		}

		switch (reason) {
			case PAYMENT_PENDING -> sb.append("Payment has not completed yet, so the restaurant has not received the order.");
			case RESTAURANT_NOT_ACCEPTED -> sb.append("Payment is confirmed, and we are waiting for the restaurant to accept your order.");
			case PREP_SLOW -> sb.append("The restaurant is taking longer than usual to finish preparing your food.");
			case NO_RIDER -> sb.append("Your food is ready and our dispatch system is actively searching for the nearest available rider.");
			case OFFERS_EXPIRED -> sb.append("Your food is ready; previous rider offers expired and we are reassigning a new rider.");
			case RIDER_SIGNAL_LOST -> sb.append("A rider is assigned, though their live GPS signal has temporarily paused.");
			case TRANSIT_SLOW -> sb.append("Your rider has picked up the order, though delivery is running behind the original promised ETA.");
			case NONE -> sb.append("Your order is progressing normally without detected delays.");
		}

		if (etaSeconds != null && etaSeconds > 0) {
			long etaMinutes = Math.max(1L, Math.round(etaSeconds / 60.0));
			sb.append(" Current estimated arrival is about ").append(etaMinutes).append(" minute(s).");
		}
		return sb.toString();
	}

}
