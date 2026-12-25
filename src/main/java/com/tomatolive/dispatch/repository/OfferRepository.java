package com.tomatolive.dispatch.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.tomatolive.dispatch.entity.Offer;
import com.tomatolive.dispatch.enums.OfferStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OfferRepository extends JpaRepository<Offer, Long> {

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select o from Offer o where o.id = :id")
	Optional<Offer> findByIdForUpdate(@Param("id") Long id);

	@Query("select new com.tomatolive.dispatch.repository.OfferLockTarget(o.orderId, o.riderId) from Offer o where o.id = :id")
	Optional<OfferLockTarget> findLockTargetById(@Param("id") Long id);

	Optional<Offer> findFirstByOrderIdAndStatus(Long orderId, OfferStatus status);

	boolean existsByOrderIdAndStatus(Long orderId, OfferStatus status);

	@Query("select o from Offer o where o.riderId = :riderId and o.status = 'PENDING' and o.expiresAt > :now order by o.createdAt asc")
	List<Offer> findActivePendingOffersForRider(@Param("riderId") Long riderId, @Param("now") Instant now);

	@Query("select distinct o.riderId from Offer o where o.orderId = :orderId and o.createdAt >= :since")
	Set<Long> findRiderIdsOfferedSince(@Param("orderId") Long orderId, @Param("since") Instant since);

	@Query("select o.id from Offer o where o.status = 'PENDING' and o.expiresAt <= :now order by o.expiresAt asc")
	List<Long> findOverduePendingOfferIds(@Param("now") Instant now);

	List<Offer> findByOrderIdOrderByCreatedAtAscIdAsc(Long orderId);

	long countByOrderIdAndStatus(Long orderId, OfferStatus status);

}
