package com.tomatolive.order.entity;

import java.io.Serializable;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Embeddable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class IdempotencyKeyId implements Serializable {

	@Column(name = "user_id", nullable = false)
	private Long userId;

	@Column(name = "idem_key", nullable = false, length = 128)
	private String idemKey;

	public IdempotencyKeyId(Long userId, String idemKey) {
		this.userId = userId;
		this.idemKey = idemKey;
	}

	@Override
	public boolean equals(Object o) {
		if (this == o) {
			return true;
		}
		if (!(o instanceof IdempotencyKeyId that)) {
			return false;
		}
		return Objects.equals(userId, that.userId) && Objects.equals(idemKey, that.idemKey);
	}

	@Override
	public int hashCode() {
		return Objects.hash(userId, idemKey);
	}

}
