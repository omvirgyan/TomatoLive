package com.tomatolive.order.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "order_items")
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrderItem {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "order_id", nullable = false)
	private Long orderId;

	@Column(name = "name", nullable = false, length = 200)
	private String name;

	@Column(name = "qty", nullable = false)
	private int qty;

	@Column(name = "price", nullable = false)
	private long price;

	public OrderItem(Long orderId, String name, int qty, long price) {
		this.orderId = orderId;
		this.name = name;
		this.qty = qty;
		this.price = price;
	}

}
