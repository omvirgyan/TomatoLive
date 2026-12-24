package com.tomatolive.order.repository;

import com.tomatolive.order.entity.IdempotencyKey;
import com.tomatolive.order.entity.IdempotencyKeyId;
import org.springframework.data.jpa.repository.JpaRepository;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, IdempotencyKeyId> {
}
