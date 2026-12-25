package com.tomatolive.tracking.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.tomatolive.common.exception.ServiceUnavailableException;
import com.tomatolive.order.entity.Order;
import com.tomatolive.rider.service.RiderLocationService;
import com.tomatolive.rider.service.RiderLocationService.LiveRiderLocation;
import com.tomatolive.tracking.dto.response.EtaEstimate;
import com.tomatolive.tracking.dto.response.TrackingEtaEvent;
import com.tomatolive.tracking.dto.response.TrackingHeartbeatEvent;
import com.tomatolive.tracking.dto.response.TrackingLocationEvent;
import com.tomatolive.tracking.dto.response.TrackingStatusEvent;
import com.tomatolive.tracking.enums.TrackingEventType;
import com.tomatolive.tracking.transformer.TrackingEventTransformer;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

@Slf4j
@Service
@RequiredArgsConstructor
public class TrackingSseRegistry implements MessageListener {

	private final ConcurrentHashMap<Long, Set<SseEmitter>> emittersByOrderId = new ConcurrentHashMap<>();

	private final EtaCalculationService etaCalculationService;
	private final RiderLocationService riderLocationService;
	private final TrackingEventTransformer eventTransformer;
	private final TrackingProperties properties;
	private final ObjectMapper objectMapper;
	private final Clock clock;

	/**
	 * Opens an SSE tracking stream for an already-authorized order, registers lifecycle
	 * cleanup callbacks (completion, timeout, error), and immediately transmits a fresh snapshot.
	 */
	public SseEmitter subscribe(Order order) {
		Long orderId = order.getId();
		SseEmitter emitter = new SseEmitter(properties.getSseTimeoutMs());

		emittersByOrderId.computeIfAbsent(orderId, ignored -> ConcurrentHashMap.newKeySet()).add(emitter);

		emitter.onCompletion(() -> removeEmitter(orderId, emitter));
		emitter.onTimeout(() -> {
			removeEmitter(orderId, emitter);
			safeComplete(emitter);
		});
		emitter.onError(ex -> {
			removeEmitter(orderId, emitter);
			safeComplete(emitter);
		});

		sendInitialSnapshot(order, emitter);
		return emitter;
	}

	/**
	 * Receives Redis Pub/Sub messages published to channel `order:{id}` and fans them
	 * out to all active SSE emitters watching that order.
	 */
	@Override
	@SuppressWarnings("unchecked")
	public void onMessage(Message message, byte[] pattern) {
		String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
		if (!channel.startsWith(TrackingPublisherService.CHANNEL_PREFIX)) {
			return;
		}
		Long orderId;
		try {
			orderId = Long.parseLong(channel.substring(TrackingPublisherService.CHANNEL_PREFIX.length()));
		} catch (NumberFormatException ex) {
			return;
		}

		Set<SseEmitter> emitters = emittersByOrderId.get(orderId);
		if (emitters == null || emitters.isEmpty()) {
			return;
		}

		String payloadJson = new String(message.getBody(), StandardCharsets.UTF_8);
		String eventName = TrackingEventType.STATUS.eventName();
		try {
			Map<String, Object> parsed = objectMapper.readValue(payloadJson, Map.class);
			Object typeVal = parsed.get("type");
			if (typeVal instanceof String s && !s.isBlank()) {
				eventName = s;
			}
		} catch (Exception ex) {
			log.debug("Failed to parse tracking event type on channel={}", channel, ex);
		}

		for (SseEmitter emitter : emitters) {
			sendRawJson(orderId, emitter, eventName, payloadJson);
		}
	}

	/**
	 * Sends periodic SSE heartbeat events every 15 seconds (configurable) to keep proxies
	 * and connections alive and prune stale disconnected clients.
	 */
	@Scheduled(fixedRateString = "${app.tracking.heartbeat-interval-ms:15000}")
	public void sendHeartbeats() {
		if (emittersByOrderId.isEmpty()) {
			return;
		}
		TrackingHeartbeatEvent heartbeat = eventTransformer.toHeartbeatEvent(clock.instant());
		String heartbeatJson = objectMapper.writeValueAsString(heartbeat);

		for (Map.Entry<Long, Set<SseEmitter>> entry : emittersByOrderId.entrySet()) {
			Long orderId = entry.getKey();
			for (SseEmitter emitter : entry.getValue()) {
				sendRawJson(orderId, emitter, TrackingEventType.HEARTBEAT.eventName(), heartbeatJson);
			}
		}
	}

	public int getActiveEmitterCount(Long orderId) {
		Set<SseEmitter> emitters = emittersByOrderId.get(orderId);
		return emitters == null ? 0 : emitters.size();
	}

	@PreDestroy
	public void closeAllEmittersOnShutdown() {
		for (Set<SseEmitter> emitters : emittersByOrderId.values()) {
			for (SseEmitter emitter : emitters) {
				safeComplete(emitter);
			}
		}
		emittersByOrderId.clear();
	}

	private void sendInitialSnapshot(Order order, SseEmitter emitter) {
		Long orderId = order.getId();
		Optional<LiveRiderLocation> liveLocation = Optional.empty();
		if (order.getRiderId() != null) {
			try {
				liveLocation = riderLocationService.getFreshLocation(order.getRiderId());
			} catch (ServiceUnavailableException ex) {
				log.warn("Redis unavailable while building initial snapshot for orderId={}", orderId);
			}
		}

		EtaEstimate eta = etaCalculationService.calculateEtaWithRiderCoords(
				order,
				liveLocation.map(LiveRiderLocation::lat).orElse(null),
				liveLocation.map(LiveRiderLocation::lng).orElse(null)
		);

		TrackingStatusEvent statusSnapshot = eventTransformer.toStatusEvent(
				order, eta.etaSeconds(), order.getUpdatedAt() == null ? clock.instant() : order.getUpdatedAt());
		if (!sendObject(orderId, emitter, TrackingEventType.STATUS.eventName(), statusSnapshot)) {
			return;
		}

		if (liveLocation.isPresent()) {
			LiveRiderLocation loc = liveLocation.get();
			TrackingLocationEvent locSnapshot = eventTransformer.toLocationEvent(
					orderId, loc.lat(), loc.lng(), eta.etaSeconds(), Instant.ofEpochMilli(loc.lastSeenEpochMs()));
			if (!sendObject(orderId, emitter, TrackingEventType.LOCATION.eventName(), locSnapshot)) {
				return;
			}
		}

		TrackingEtaEvent etaSnapshot = eventTransformer.toEtaEvent(eta);
		sendObject(orderId, emitter, TrackingEventType.ETA.eventName(), etaSnapshot);
	}

	private boolean sendObject(Long orderId, SseEmitter emitter, String eventName, Object payload) {
		String json = objectMapper.writeValueAsString(payload);
		return sendRawJson(orderId, emitter, eventName, json);
	}

	private boolean sendRawJson(Long orderId, SseEmitter emitter, String eventName, String json) {
		try {
			emitter.send(SseEmitter.event()
					.name(eventName)
					.data(json, MediaType.APPLICATION_JSON));
			return true;
		} catch (IOException | IllegalStateException ex) {
			removeEmitter(orderId, emitter);
			safeComplete(emitter);
			return false;
		}
	}

	private void removeEmitter(Long orderId, SseEmitter emitter) {
		emittersByOrderId.computeIfPresent(orderId, (id, set) -> {
			set.remove(emitter);
			return set.isEmpty() ? null : set;
		});
	}

	private static void safeComplete(SseEmitter emitter) {
		try {
			emitter.complete();
		} catch (Exception ignored) {
			// Emitter already completed or disconnected
		}
	}

}
