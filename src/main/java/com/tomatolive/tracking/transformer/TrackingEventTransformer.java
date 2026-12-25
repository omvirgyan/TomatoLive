package com.tomatolive.tracking.transformer;

import java.time.Instant;

import com.tomatolive.order.entity.Order;
import com.tomatolive.tracking.dto.response.EtaEstimate;
import com.tomatolive.tracking.dto.response.TrackingEtaEvent;
import com.tomatolive.tracking.dto.response.TrackingHeartbeatEvent;
import com.tomatolive.tracking.dto.response.TrackingLocationEvent;
import com.tomatolive.tracking.dto.response.TrackingStatusEvent;
import com.tomatolive.tracking.enums.TrackingEventType;
import org.springframework.stereotype.Component;

@Component
public class TrackingEventTransformer {

	public TrackingStatusEvent toStatusEvent(Order order, Long etaSeconds, Instant occurredAt) {
		return new TrackingStatusEvent(
				TrackingEventType.STATUS.eventName(),
				String.valueOf(order.getId()),
				order.getStatus(),
				order.getPaymentStatus(),
				order.getRiderId(),
				etaSeconds,
				order.getPromisedEta(),
				occurredAt
		);
	}

	public TrackingLocationEvent toLocationEvent(
			Long orderId,
			double lat,
			double lng,
			Long etaSeconds,
			Instant recordedAt
	) {
		return new TrackingLocationEvent(
				TrackingEventType.LOCATION.eventName(),
				String.valueOf(orderId),
				lat,
				lng,
				etaSeconds,
				recordedAt
		);
	}

	public TrackingEtaEvent toEtaEvent(EtaEstimate estimate) {
		return new TrackingEtaEvent(
				TrackingEventType.ETA.eventName(),
				estimate.orderId(),
				estimate.etaSeconds(),
				estimate.stage(),
				estimate.calculatedAt()
		);
	}

	public TrackingHeartbeatEvent toHeartbeatEvent(Instant now) {
		return new TrackingHeartbeatEvent(TrackingEventType.HEARTBEAT.eventName(), now);
	}

}
