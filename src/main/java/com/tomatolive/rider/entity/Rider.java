package com.tomatolive.rider.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.data.domain.Persistable;

@Entity
@Table(name = "riders")
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Rider implements Persistable<Long> {

	@Id
	@Column(name = "id", nullable = false)
	private Long id;

	@Column(name = "capacity", nullable = false)
	private int capacity = 2;

	@Column(name = "active_count", nullable = false)
	private int activeCount = 0;

	@Column(name = "reserved_count", nullable = false)
	private int reservedCount = 0;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Transient
	private boolean isNew = true;

	public Rider(Long userId, int capacity) {
		this.id = userId;
		this.capacity = capacity;
		this.activeCount = 0;
		this.reservedCount = 0;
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
