package com.tomatolive.rider.service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.tomatolive.common.exception.BadRequestException;
import com.tomatolive.common.exception.ServiceUnavailableException;
import com.tomatolive.rider.dto.response.RiderLocationResponse;
import com.tomatolive.rider.transformer.RiderTransformer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessException;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Service;

@Service
public class RiderLocationService {

	private static final Logger log = LoggerFactory.getLogger(RiderLocationService.class);

	private final StringRedisTemplate redisTemplate;
	private final RiderLocationProperties properties;
	private final RiderTransformer riderTransformer;
	private final ApplicationEventPublisher eventPublisher;
	private final Clock clock;

	public RiderLocationService(
			StringRedisTemplate redisTemplate,
			RiderLocationProperties properties,
			RiderTransformer riderTransformer,
			ApplicationEventPublisher eventPublisher,
			Clock clock
	) {
		this.redisTemplate = redisTemplate;
		this.properties = properties;
		this.riderTransformer = riderTransformer;
		this.eventPublisher = eventPublisher;
		this.clock = clock;
	}

	/**
	 * Updates rider coordinates in Redis GEO (longitude first, then latitude) and last-seen epoch ms in sorted set.
	 * Never writes pings to MySQL. Returns 503 if Redis is unavailable.
	 */
	public RiderLocationResponse updateLocation(Long riderId, double lat, double lng) {
		if (Double.isNaN(lat) || Double.isInfinite(lat) || lat < -90.0 || lat > 90.0) {
			throw new BadRequestException("VALIDATION_ERROR", "lat must be between -90 and 90");
		}
		if (Double.isNaN(lng) || Double.isInfinite(lng) || lng < -180.0 || lng > 180.0) {
			throw new BadRequestException("VALIDATION_ERROR", "lng must be between -180 and 180");
		}

		Instant now = clock.instant();
		long nowMillis = now.toEpochMilli();
		String member = String.valueOf(riderId);

		try {
			// Redis GEO requires LONGITUDE FIRST (x), then LATITUDE (y)
			redisTemplate.opsForGeo().add(properties.getGeoKey(), new Point(lng, lat), member);
			redisTemplate.opsForZSet().add(properties.getLastSeenKey(), member, (double) nowMillis);
		} catch (DataAccessException ex) {
			String msg = ex.getMessage();
			if (msg != null && msg.toLowerCase().contains("invalid longitude,latitude")) {
				throw new BadRequestException("VALIDATION_ERROR", "Coordinates outside supported Redis GEO bounds");
			}
			log.error("Redis unavailable while updating location for riderId={}", riderId, ex);
			throw new ServiceUnavailableException("REDIS_UNAVAILABLE", "Location service is temporarily unavailable");
		}

		eventPublisher.publishEvent(new RiderLocationUpdatedEvent(riderId, lat, lng, now));
		return riderTransformer.toLocationResponse(riderId, lat, lng, nowMillis);
	}

	/**
	 * Returns current live rider location and last-seen timestamp if rider is present and fresh (not silent > 60s).
	 */
	public Optional<LiveRiderLocation> getFreshLocation(Long riderId) {
		String member = String.valueOf(riderId);
		long nowMillis = clock.millis();
		try {
			Double score = redisTemplate.opsForZSet().score(properties.getLastSeenKey(), member);
			if (score == null || !isScoreFresh(score.longValue(), nowMillis)) {
				return Optional.empty();
			}
			List<Point> positions = redisTemplate.opsForGeo().position(properties.getGeoKey(), member);
			if (positions == null || positions.isEmpty() || positions.get(0) == null) {
				return Optional.empty();
			}
			Point point = positions.get(0);
			// Point x = longitude, y = latitude
			return Optional.of(new LiveRiderLocation(riderId, point.getY(), point.getX(), score.longValue()));
		} catch (DataAccessException ex) {
			log.error("Redis unavailable while reading location for riderId={}", riderId, ex);
			throw new ServiceUnavailableException("REDIS_UNAVAILABLE", "Location service is temporarily unavailable");
		}
	}

	/**
	 * Returns last-seen epoch millis regardless of staleness (used by M9 delay classification RIDER_SIGNAL_LOST).
	 */
	public Optional<Long> getLastSeenEpochMillis(Long riderId) {
		try {
			Double score = redisTemplate.opsForZSet().score(properties.getLastSeenKey(), String.valueOf(riderId));
			return score == null ? Optional.empty() : Optional.of(score.longValue());
		} catch (DataAccessException ex) {
			log.error("Redis unavailable while reading last_seen for riderId={}", riderId, ex);
			throw new ServiceUnavailableException("REDIS_UNAVAILABLE", "Location service is temporarily unavailable");
		}
	}

	/**
	 * Independent dispatch freshness check: guarantees cleanup scheduler delay cannot admit a rider silent > 60s.
	 */
	public boolean isRiderFresh(Long riderId) {
		long nowMillis = clock.millis();
		try {
			Double score = redisTemplate.opsForZSet().score(properties.getLastSeenKey(), String.valueOf(riderId));
			return score != null && isScoreFresh(score.longValue(), nowMillis);
		} catch (DataAccessException ex) {
			log.error("Redis unavailable during rider freshness check riderId={}", riderId, ex);
			throw new ServiceUnavailableException("REDIS_UNAVAILABLE", "Location service is temporarily unavailable");
		}
	}

	/**
	 * Runs Redis GEOSEARCH for nearest riders within radiusKm (longitude first, then latitude)
	 * and independently filters out any rider silent for more than staleThresholdMs (60s).
	 */
	public List<NearbyRiderCandidate> findNearestFreshRiders(
			double targetLat,
			double targetLng,
			double radiusKm,
			int limit
	) {
		long nowMillis = clock.millis();
		try {
			GeoResults<GeoLocation<String>> results = redisTemplate.opsForGeo().search(
					properties.getGeoKey(),
					GeoReference.fromCoordinate(targetLng, targetLat),
					new Distance(radiusKm, Metrics.KILOMETERS),
					GeoSearchCommandArgs.newGeoSearchArgs()
							.includeDistance()
							.sortAscending()
							.limit(limit)
			);
			if (results == null) {
				return List.of();
			}

			List<NearbyRiderCandidate> freshCandidates = new ArrayList<>();
			for (GeoResult<GeoLocation<String>> geoResult : results.getContent()) {
				String member = geoResult.getContent().getName();
				if (member == null) {
					continue;
				}
				Double lastSeenScore = redisTemplate.opsForZSet().score(properties.getLastSeenKey(), member);
				if (lastSeenScore == null || !isScoreFresh(lastSeenScore.longValue(), nowMillis)) {
					continue;
				}
				try {
					long riderId = Long.parseLong(member);
					double distanceKm = geoResult.getDistance() == null ? 0.0 : geoResult.getDistance().getValue();
					freshCandidates.add(new NearbyRiderCandidate(riderId, distanceKm, lastSeenScore.longValue()));
				} catch (NumberFormatException ignored) {
					log.warn("Ignoring non-numeric rider member in Redis GEO: {}", member);
				}
			}
			return freshCandidates;
		} catch (DataAccessException ex) {
			log.error("Redis unavailable during GEOSEARCH near ({}, {})", targetLat, targetLng, ex);
			throw new ServiceUnavailableException("REDIS_UNAVAILABLE", "Location service is temporarily unavailable");
		}
	}

	/**
	 * Removes riders silent for >= staleThresholdMs (60 seconds) from riders:last_seen and riders:geo.
	 * Safely re-checks last_seen before removing from GEO so a concurrent fresh ping is never evicted.
	 */
	public int evictStaleRiders() {
		long cutoffMillis = clock.millis() - properties.getStaleThresholdMs();
		try {
			Set<String> staleMembers = redisTemplate.opsForZSet()
					.rangeByScore(properties.getLastSeenKey(), Double.NEGATIVE_INFINITY, (double) cutoffMillis);
			if (staleMembers == null || staleMembers.isEmpty()) {
				return 0;
			}

			// Atomically remove only entries whose score is still <= cutoffMillis
			redisTemplate.opsForZSet()
					.removeRangeByScore(properties.getLastSeenKey(), Double.NEGATIVE_INFINITY, (double) cutoffMillis);

			int evictedCount = 0;
			for (String member : staleMembers) {
				// Only remove from GEO if not concurrently refreshed by a new ping
				Double currentScore = redisTemplate.opsForZSet().score(properties.getLastSeenKey(), member);
				if (currentScore == null) {
					redisTemplate.opsForGeo().remove(properties.getGeoKey(), member);
					evictedCount++;
				}
			}

			if (evictedCount > 0) {
				log.info("Evicted {} stale rider(s) silent for >= {} ms", evictedCount, properties.getStaleThresholdMs());
			}
			return evictedCount;
		} catch (DataAccessException ex) {
			log.warn("Redis unavailable during offline rider cleanup; will retry on next tick: {}", ex.getMessage());
			return 0;
		}
	}

	/**
	 * Removes a specific rider from Redis GEO and last-seen (helper for test cleanup / explicit offline).
	 */
	public void removeRider(Long riderId) {
		String member = String.valueOf(riderId);
		redisTemplate.opsForZSet().remove(properties.getLastSeenKey(), member);
		redisTemplate.opsForGeo().remove(properties.getGeoKey(), member);
	}

	private boolean isScoreFresh(long lastSeenEpochMillis, long nowMillis) {
		return (nowMillis - lastSeenEpochMillis) < properties.getStaleThresholdMs();
	}

	public record LiveRiderLocation(Long riderId, double lat, double lng, long lastSeenEpochMs) {
	}

	public record NearbyRiderCandidate(Long riderId, double distanceKm, long lastSeenEpochMs) {
	}

}
