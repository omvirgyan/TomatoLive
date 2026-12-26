package com.tomatolive.support.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.tomatolive.support.dto.response.SupportOrderContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Optional hosted LLM client with strict timeouts and safe fallback.
 * Never invents status/ETA/IDs — receives only verified read-only tool outputs
 * and returns Optional.empty() on missing key, network error, non-2xx, or timeout.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LlmSupportClient {

	private static final String SYSTEM_PROMPT = """
			You are Tomato Live's customer support assistant.
			Answer concisely in 1-3 sentences using ONLY the verified backend facts provided below.
			Never invent or contradict the order status, delay reason, rider assignment, or ETA.
			Never claim to cancel, refund, or reassign an order.
			""";

	private final SupportProperties properties;
	private final ObjectMapper objectMapper;

	@SuppressWarnings("unchecked")
	public Optional<String> generateAnswer(String customerQuestion, SupportOrderContext ctx) {
		String apiKey = properties.getLlmApiKey();
		if (apiKey == null || apiKey.isBlank()) {
			return Optional.empty();
		}

		long timeoutMs = Math.max(500L, properties.getLlmTimeoutMs());
		try {
			HttpClient client = HttpClient.newBuilder()
					.connectTimeout(Duration.ofMillis(timeoutMs))
					.build();

			String userPrompt = buildGroundedPrompt(customerQuestion, ctx);
			Map<String, Object> requestPayload = Map.of(
					"model", properties.getLlmModel(),
					"temperature", 0.2,
					"max_tokens", 180,
					"messages", List.of(
							Map.of("role", "system", "content", SYSTEM_PROMPT),
							Map.of("role", "user", "content", userPrompt)
					)
			);
			String requestJson = objectMapper.writeValueAsString(requestPayload);

			HttpRequest request = HttpRequest.newBuilder()
					.uri(URI.create(properties.getLlmApiUrl()))
					.timeout(Duration.ofMillis(timeoutMs))
					.header("Content-Type", "application/json")
					.header("Authorization", "Bearer " + apiKey.trim())
					.POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8))
					.build();

			HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() < 200 || response.statusCode() >= 300) {
				log.warn("LLM provider returned HTTP {} for orderId={}; using template fallback",
						response.statusCode(), ctx.order().getId());
				return Optional.empty();
			}

			Map<String, Object> body = objectMapper.readValue(response.body(), Map.class);
			Object choicesObj = body.get("choices");
			if (!(choicesObj instanceof List<?> choices) || choices.isEmpty()) {
				return Optional.empty();
			}
			Object firstChoice = choices.get(0);
			if (!(firstChoice instanceof Map<?, ?> choiceMap)) {
				return Optional.empty();
			}
			Object messageObj = choiceMap.get("message");
			if (!(messageObj instanceof Map<?, ?> messageMap)) {
				return Optional.empty();
			}
			Object contentObj = messageMap.get("content");
			if (contentObj instanceof String content && !content.isBlank()) {
				return Optional.of(content.trim());
			}
			return Optional.empty();
		} catch (Exception ex) {
			log.warn("LLM call failed/timed out for orderId={}; using safe template fallback: {}",
					ctx.order().getId(), ex.getMessage());
			return Optional.empty();
		}
	}

	private static String buildGroundedPrompt(String question, SupportOrderContext ctx) {
		StringBuilder sb = new StringBuilder();
		sb.append("Customer question: ").append(question).append("\n\n");
		sb.append("Verified backend tool facts:\n");
		sb.append("- order_id: ").append(ctx.order().getId()).append("\n");
		sb.append("- status: ").append(ctx.order().getStatus()).append("\n");
		sb.append("- payment_status: ").append(ctx.order().getPaymentStatus()).append("\n");
		sb.append("- total: ").append(ctx.order().getTotal()).append("\n");
		sb.append("- rider_assigned: ").append(ctx.order().getRiderId() != null).append("\n");
		sb.append("- rider_location_available: ").append(ctx.riderLocation().isPresent()).append("\n");
		sb.append("- eta_seconds: ").append(ctx.eta().etaSeconds()).append("\n");
		sb.append("- delay_reason: ").append(ctx.delayAssessment().reason()).append("\n");
		sb.append("- delay_detail: ").append(ctx.delayAssessment().detail()).append("\n");
		sb.append("- timeline_events_count: ").append(ctx.timeline().size()).append("\n");
		return sb.toString();
	}

}
