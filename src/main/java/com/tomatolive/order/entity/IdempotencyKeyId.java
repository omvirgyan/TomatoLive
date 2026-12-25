package com.tomatolive.order.entity;

import java.io.Serializable;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Embeddable
@Getter
@EqualsAndHashCode
@AllArgsConstructor
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class IdempotencyKeyId implements Serializable {

	@Column(name = "user_id", nullable = false)
	private Long userId;

	@Column(name = "idem_key", nullable = false, length = 128)
	private String idemKey;

}
