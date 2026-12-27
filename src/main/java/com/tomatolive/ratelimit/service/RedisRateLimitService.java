package com.tomatolive.ratelimit.service;

import java.util.List;

import com.tomatolive.ratelimit.dto.response.RateLimitDecision;
import com.tomatolive.ratelimit.enums.RateLimitBucket;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * Atomic Redis fixed-window counter rate limiter keyed by bucket + user/IP.
 * Fails open if Redis is unavailable so non-location APIs degrade safely.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RedisRateLimitService {

	private static final DefaultRedisScript<List> INCREMENT_SCRIPT = buildScript();

	private final StringRedisTemplate redisTemplate;
	private final RateLimitProperties properties;

	public RateLimitDecision checkAndConsume(RateLimitBucket bucket, String subjectKey) {
		long limit = resolveLimit(bucket);
		long windowSeconds = Math.max(1L, properties.getWindowSeconds());
		if (!properties.isEnabled() || limit <= 0) {
			return new RateLimitDecision(true, limit, Math.max(0L, limit), 0L);
		}

		String redisKey = "rl:" + bucket.keyPrefix() + ":" + subjectKey;
		long windowMs = windowSeconds * 1_000L;

		try {
			@SuppressWarnings("unchecked")
			List<Object> result = redisTemplate.execute(
					INCREMENT_SCRIPT,
					List.of(redisKey),
					String.valueOf(windowMs)
			);
			if (result == null || result.size() < 2) {
				return new RateLimitDecision(true, limit, limit, 0L);
			}
			long count = toLong(result.get(0), 1L);
			long pttlMs = toLong(result.get(1), windowMs);
			long retryAfterSec = Math.max(1L, (long) Math.ceil(Math.max(1L, pttlMs) / 1000.0));
			long remaining = Math.max(0L, limit - count);
			boolean allowed = count <= limit;
			return new RateLimitDecision(allowed, limit, remaining, allowed ? 0L : retryAfterSec);
		} catch (DataAccessException ex) {
			log.warn("Redis unavailable during rate limit check for key={}; failing open: {}",
					redisKey, ex.getMessage());
			return new RateLimitDecision(true, limit, limit, 0L);
		}
	}

	public long resolveLimit(RateLimitBucket bucket) {
		return switch (bucket) {
			case LOCATION -> properties.getLocationLimit();
			case AUTH -> properties.getAuthLimit();
			case SUPPORT -> properties.getSupportLimit();
			case API -> properties.getDefaultLimit();
		};
	}

	private static long toLong(Object val, long fallback) {
		if (val instanceof Number n) {
			return n.longValue();
		}
		if (val instanceof String s) {
			try {
				return Long.parseLong(s);
			} catch (NumberFormatException ignored) {
				return fallback;
			}
		}
		return fallback;
	}

	private static DefaultRedisScript<List> buildScript() {
		DefaultRedisScript<List> script = new DefaultRedisScript<>();
		script.setScriptText("""
				local current = redis.call('INCR', KEYS[1])
				if current == 1 then
				    redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[1]))
				end
				local ttl = redis.call('PTTL', KEYS[1])
				if ttl < 0 then
				    redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[1]))
				    ttl = tonumber(ARGV[1])
				end
				return {current, ttl}
				""");
		script.setResultType(List.class);
		return script;
	}

}
