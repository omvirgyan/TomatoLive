package com.tomatolive.evaluation.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.tomatolive.auth.service.AuthService;
import com.tomatolive.evaluation.dto.request.EvalActorsRequest;
import com.tomatolive.evaluation.dto.response.EvalActorsResponse;
import com.tomatolive.evaluation.dto.response.EvalActorsResponse.ActorToken;
import com.tomatolive.evaluation.dto.response.EvalActorsResponse.RiderActor;
import com.tomatolive.evaluation.transformer.EvaluationTransformer;
import com.tomatolive.restaurant.service.RestaurantService;
import com.tomatolive.rider.service.RiderService;
import com.tomatolive.user.entity.User;
import com.tomatolive.user.enums.UserRole;
import com.tomatolive.user.service.UserService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EvaluationService {

	private final UserService userService;
	private final RestaurantService restaurantService;
	private final RiderService riderService;
	private final AuthService authService;
	private final PasswordEncoder passwordEncoder;
	private final EvaluationTransformer evaluationTransformer;

	public EvaluationService(
			UserService userService,
			RestaurantService restaurantService,
			RiderService riderService,
			AuthService authService,
			PasswordEncoder passwordEncoder,
			EvaluationTransformer evaluationTransformer
	) {
		this.userService = userService;
		this.restaurantService = restaurantService;
		this.riderService = riderService;
		this.authService = authService;
		this.passwordEncoder = passwordEncoder;
		this.evaluationTransformer = evaluationTransformer;
	}

	@Transactional
	public EvalActorsResponse createActors(EvalActorsRequest request) {
		String batchId = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		// Hash one random batch password once with BCrypt so creating 100+ eval actors remains fast while never storing plaintext
		String batchPasswordHash = passwordEncoder.encode("Eval_" + UUID.randomUUID());
		int capacity = request.effectiveRiderCapacity();

		List<RiderActor> riders = new ArrayList<>(request.riders());
		for (int i = 1; i <= request.riders(); i++) {
			User user = userService.save(new User(
					"Eval Rider " + i,
					"eval-rider-" + batchId + "-" + i + "@tomatolive.eval",
					batchPasswordHash,
					null,
					UserRole.RIDER
			));
			riderService.create(user.getId(), capacity);
			String token = authService.issueTokenForUser(user);
			riders.add(evaluationTransformer.toRiderActor(user, token, capacity));
		}

		double baseLat = request.near().lat();
		double baseLng = request.near().lng();
		List<ActorToken> restaurants = new ArrayList<>(request.restaurants());
		for (int i = 1; i <= request.restaurants(); i++) {
			User user = userService.save(new User(
					"Eval Restaurant " + i,
					"eval-restaurant-" + batchId + "-" + i + "@tomatolive.eval",
					batchPasswordHash,
					null,
					UserRole.RESTAURANT
			));
			BigDecimal lat = offsetCoordinate(baseLat, i, true, -90.0, 90.0);
			BigDecimal lng = offsetCoordinate(baseLng, i, false, -180.0, 180.0);
			restaurantService.create(user.getId(), "Eval Restaurant " + i, lat, lng);
			String token = authService.issueTokenForUser(user);
			restaurants.add(evaluationTransformer.toActorToken(user, token));
		}

		List<ActorToken> customers = new ArrayList<>(request.customers());
		for (int i = 1; i <= request.customers(); i++) {
			User user = userService.save(new User(
					"Eval Customer " + i,
					"eval-customer-" + batchId + "-" + i + "@tomatolive.eval",
					batchPasswordHash,
					null,
					UserRole.CUSTOMER
			));
			String token = authService.issueTokenForUser(user);
			customers.add(evaluationTransformer.toActorToken(user, token));
		}

		return evaluationTransformer.toResponse(riders, restaurants, customers);
	}

	private static BigDecimal offsetCoordinate(double base, int index, boolean isLat, double min, double max) {
		double angle = index * 1.1;
		double radiusDeg = 0.003 + (index % 5) * 0.002; // ~0.3 km to ~1.2 km around supplied coordinates
		double delta = (isLat ? Math.sin(angle) : Math.cos(angle)) * radiusDeg;
		double value = Math.max(min, Math.min(max, base + delta));
		return BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP);
	}

}
