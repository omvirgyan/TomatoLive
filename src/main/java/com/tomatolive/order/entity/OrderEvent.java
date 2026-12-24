package com.tomatolive.order.entity;

import java.time.Instant;
import java.util.Map;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "order_events")
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrderEvent {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "order_id", nullable = false)
	private Long orderId;

	@Column(name = "type", nullable = false, length = 60)
	private String type;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "detail", columnDefinition = "json")
	private Map<String, Object> detail;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	public OrderEvent(Long orderId, String type, Map<String, Object> detail, Instant createdAt) {
		this.orderId = orderId;
		this.type = type;
		this.detail = detail;
		this.createdAt = createdAt;
	}

	@PrePersist
	void onCreate() {
		if (this.createdAt == null) {
			this.createdAt = Instant.now();
		}
	}

}
