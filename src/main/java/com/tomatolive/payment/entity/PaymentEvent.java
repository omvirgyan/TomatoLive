package com.tomatolive.payment.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.domain.Persistable;

@Entity
@Table(name = "payment_events")
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PaymentEvent implements Persistable<String> {

	@Id
	@Column(name = "event_id", nullable = false, length = 128)
	private String eventId;

	@Column(name = "order_id", nullable = false)
	private Long orderId;

	@Column(name = "event_type", nullable = false, length = 64)
	private String eventType;

	@Column(name = "amount", nullable = false)
	private long amount;

	@Column(name = "received_at", nullable = false, updatable = false)
	private Instant receivedAt;

	@Transient
	private boolean isNew = true;

	public PaymentEvent(String eventId, Long orderId, String eventType, long amount, Instant receivedAt) {
		this.eventId = eventId;
		this.orderId = orderId;
		this.eventType = eventType;
		this.amount = amount;
		this.receivedAt = receivedAt;
		this.isNew = true;
	}

	@Override
	public String getId() {
		return eventId;
	}

	@Override
	public boolean isNew() {
		return isNew;
	}

	@PostLoad
	@PostPersist
	void markNotNew() {
		this.isNew = false;
	}

	@PrePersist
	void onCreate() {
		if (this.receivedAt == null) {
			this.receivedAt = Instant.now();
		}
	}

}
