package com.tomatolive.order.entity;

import java.math.BigDecimal;
import java.time.Instant;

import com.tomatolive.order.enums.OrderStatus;
import com.tomatolive.order.enums.PaymentStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "orders")
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Order {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "customer_id", nullable = false)
	private Long customerId;

	@Column(name = "restaurant_id", nullable = false)
	private Long restaurantId;

	@Column(name = "rider_id")
	private Long riderId;

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false, length = 30)
	private OrderStatus status = OrderStatus.PLACED;

	@Enumerated(EnumType.STRING)
	@Column(name = "payment_status", nullable = false, length = 30)
	private PaymentStatus paymentStatus = PaymentStatus.PENDING;

	@Column(name = "total", nullable = false)
	private long total;

	@Column(name = "drop_lat", nullable = false, precision = 9, scale = 6)
	private BigDecimal dropLat;

	@Column(name = "drop_lng", nullable = false, precision = 9, scale = 6)
	private BigDecimal dropLng;

	@Column(name = "promised_eta")
	private Instant promisedEta;

	@Column(name = "accepted_at")
	private Instant acceptedAt;

	@Column(name = "ready_at")
	private Instant readyAt;

	@Column(name = "picked_up_at")
	private Instant pickedUpAt;

	@Column(name = "delivered_at")
	private Instant deliveredAt;

	@Column(name = "cancelled_at")
	private Instant cancelledAt;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	public Order(
			Long customerId,
			Long restaurantId,
			long total,
			BigDecimal dropLat,
			BigDecimal dropLng,
			Instant createdAt
	) {
		this.customerId = customerId;
		this.restaurantId = restaurantId;
		this.status = OrderStatus.PLACED;
		this.paymentStatus = PaymentStatus.PENDING;
		this.total = total;
		this.dropLat = dropLat;
		this.dropLng = dropLng;
		this.createdAt = createdAt;
		this.updatedAt = createdAt;
	}

	@PrePersist
	void onCreate() {
		Instant now = Instant.now();
		if (this.createdAt == null) {
			this.createdAt = now;
		}
		if (this.updatedAt == null) {
			this.updatedAt = now;
		}
	}

	@PreUpdate
	void onUpdate() {
		this.updatedAt = Instant.now();
	}

}
