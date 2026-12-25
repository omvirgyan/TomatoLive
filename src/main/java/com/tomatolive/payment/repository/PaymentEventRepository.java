package com.tomatolive.payment.repository;

import java.time.Instant;
import java.util.List;

import com.tomatolive.payment.entity.PaymentEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentEventRepository extends JpaRepository<PaymentEvent, String> {

	@Modifying
	@Query(value = "INSERT IGNORE INTO payment_events (event_id, order_id, event_type, amount, received_at) "
			+ "VALUES (:eventId, :orderId, :eventType, :amount, :receivedAt)", nativeQuery = true)
	int insertIgnore(
			@Param("eventId") String eventId,
			@Param("orderId") Long orderId,
			@Param("eventType") String eventType,
			@Param("amount") long amount,
			@Param("receivedAt") Instant receivedAt
	);

	List<PaymentEvent> findByOrderId(Long orderId);

}
