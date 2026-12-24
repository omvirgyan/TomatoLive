package com.tomatolive.order.repository;

import java.util.List;

import com.tomatolive.order.entity.OrderEvent;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OrderEventRepository extends JpaRepository<OrderEvent, Long> {

	List<OrderEvent> findByOrderIdOrderByCreatedAtAscIdAsc(Long orderId);

}
