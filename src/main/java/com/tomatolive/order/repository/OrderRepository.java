package com.tomatolive.order.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import com.tomatolive.order.entity.Order;
import com.tomatolive.order.enums.OrderStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderRepository extends JpaRepository<Order, Long> {

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select o from Order o where o.id = :id")
	Optional<Order> findByIdForUpdate(@Param("id") Long id);

	@Query("select o.id from Order o where o.status = 'READY' and o.riderId is null and o.readyAt <= :cutoff order by o.readyAt asc")
	List<Long> findReadyUnassignedOrderIdsBefore(@Param("cutoff") Instant cutoff);

	@Query("select count(o) from Order o where o.status = 'READY' and o.riderId is null")
	long countReadyUnassignedOrders();

	@Query("select o.id from Order o where o.status = 'READY' and o.riderId is null and o.readyAt < :beforeReadyAt order by o.readyAt asc, o.id asc")
	List<Long> findOlderReadyUnassignedOrderIds(@Param("beforeReadyAt") Instant beforeReadyAt);

	@Query("select o from Order o where o.restaurantId = :restaurantId and o.id <> :excludeOrderId "
			+ "and o.riderId is not null and o.status in ('ACCEPTED', 'READY') order by o.readyAt asc, o.id asc")
	List<Order> findHeadingToSameRestaurantAssignedOrders(
			@Param("restaurantId") Long restaurantId,
			@Param("excludeOrderId") Long excludeOrderId
	);

	List<Order> findByRiderIdAndStatusIn(Long riderId, Collection<OrderStatus> statuses);

	List<Order> findByStatusInOrderByCreatedAtAsc(Collection<OrderStatus> statuses);

}
