package com.tomatolive.order.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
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
@Table(name = "idempotency_keys")
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class IdempotencyKey implements Persistable<IdempotencyKeyId> {

	@EmbeddedId
	private IdempotencyKeyId id;

	@Column(name = "request_hash", nullable = false, length = 64)
	private String requestHash;

	@Column(name = "order_id", unique = true)
	private Long orderId;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Transient
	private boolean isNew = true;

	public IdempotencyKey(Long userId, String idemKey, String requestHash, Instant createdAt) {
		this.id = new IdempotencyKeyId(userId, idemKey);
		this.requestHash = requestHash;
		this.createdAt = createdAt;
		this.isNew = true;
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
		if (this.createdAt == null) {
			this.createdAt = Instant.now();
		}
	}

}
