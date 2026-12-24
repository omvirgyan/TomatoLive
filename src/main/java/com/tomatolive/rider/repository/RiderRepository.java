package com.tomatolive.rider.repository;

import java.util.Optional;

import com.tomatolive.rider.entity.Rider;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RiderRepository extends JpaRepository<Rider, Long> {

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select r from Rider r where r.id = :id")
	Optional<Rider> findByIdForUpdate(@Param("id") Long id);

}
