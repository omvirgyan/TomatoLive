package com.tomatolive.payment.repository;

import java.util.List;
import java.util.Optional;

import com.tomatolive.payment.entity.PaymentEvent;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentEventRepository extends JpaRepository<PaymentEvent, String> {

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select p from PaymentEvent p where p.eventId = :eventId")
	Optional<PaymentEvent> findByEventIdForUpdate(@Param("eventId") String eventId);

	List<PaymentEvent> findByOrderId(Long orderId);

}
