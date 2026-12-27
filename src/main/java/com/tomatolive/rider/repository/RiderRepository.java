package com.tomatolive.rider.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;

import com.tomatolive.rider.entity.Rider;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RiderRepository extends JpaRepository<Rider, Long> {

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select r from Rider r where r.id = :id")
	Optional<Rider> findByIdForUpdate(@Param("id") Long id);

	@Query("select r.id from Rider r where r.id in :riderIds and (r.activeCount + r.reservedCount) < r.capacity")
	Set<Long> findAvailableRiderIds(@Param("riderIds") Collection<Long> riderIds);

	@Query("select count(r) from Rider r where (r.activeCount + r.reservedCount) < r.capacity")
	long countRidersWithFreeCapacity();

	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("update Rider r set r.reservedCount = r.reservedCount + 1, r.updatedAt = :now "
			+ "where r.id = :riderId and (r.activeCount + r.reservedCount) < r.capacity")
	int tryReserveSlot(@Param("riderId") Long riderId, @Param("now") Instant now);

}
