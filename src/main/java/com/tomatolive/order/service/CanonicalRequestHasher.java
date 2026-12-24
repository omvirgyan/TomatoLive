package com.tomatolive.order.service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

import com.tomatolive.order.dto.request.CreateOrderRequest.OrderItemRequest;
import org.springframework.stereotype.Component;

@Component
public class CanonicalRequestHasher {

	public String hashCreateOrder(
			Long restaurantId,
			BigDecimal dropLat,
			BigDecimal dropLng,
			List<OrderItemRequest> items
	) {
		StringBuilder canonical = new StringBuilder(256);
		canonical.append("restaurant_id=").append(restaurantId)
				.append("|drop_lat=").append(dropLat.toPlainString())
				.append("|drop_lng=").append(dropLng.toPlainString())
				.append("|items=[");
		for (int i = 0; i < items.size(); i++) {
			OrderItemRequest item = items.get(i);
			if (i > 0) {
				canonical.append(',');
			}
			String normalizedName = item.name().trim();
			canonical.append('{')
					.append("name=").append(normalizedName.length()).append(':').append(normalizedName)
					.append(",qty=").append(item.qty())
					.append(",price=").append(item.price())
					.append('}');
		}
		canonical.append(']');
		return sha256Hex(canonical.toString());
	}

	public static String sha256Hex(String input) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(hash);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 algorithm not available", ex);
		}
	}

}
