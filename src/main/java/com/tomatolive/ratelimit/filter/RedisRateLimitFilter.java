package com.tomatolive.ratelimit.filter;

import java.io.IOException;
import java.util.regex.Pattern;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.auth.security.RestSecurityExceptionHandler;
import com.tomatolive.ratelimit.dto.response.RateLimitDecision;
import com.tomatolive.ratelimit.enums.RateLimitBucket;
import com.tomatolive.ratelimit.service.RateLimitProperties;
import com.tomatolive.ratelimit.service.RedisRateLimitService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Per-user (when authenticated) / per-IP (when anonymous) Redis rate limiting filter.
 * Runs immediately after JwtAuthenticationFilter inside the Spring Security chain.
 */
@Component
@RequiredArgsConstructor
public class RedisRateLimitFilter extends OncePerRequestFilter {

	public static final String HEADER_LIMIT = "X-RateLimit-Limit";
	public static final String HEADER_REMAINING = "X-RateLimit-Remaining";
	public static final String HEADER_WINDOW_SECONDS = "X-RateLimit-Window-Seconds";

	private static final Pattern RIDER_LOCATION_PATTERN = Pattern.compile("^/api/riders/\\d+/location$");

	private final RedisRateLimitService rateLimitService;
	private final RateLimitProperties properties;
	private final RestSecurityExceptionHandler securityExceptionHandler;

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		if (!properties.isEnabled()) {
			return true;
		}
		String path = request.getRequestURI();
		if (path == null) {
			return true;
		}
		// Never throttle health probes, OpenAPI docs, payment webhooks, or evaluation actor seeding
		return path.startsWith("/actuator/")
				|| path.equals("/docs")
				|| path.startsWith("/docs/")
				|| path.startsWith("/swagger-ui")
				|| path.startsWith("/v3/api-docs")
				|| path.equals("/api/payments/webhook")
				|| path.equals("/api/eval/actors");
	}

	@Override
	protected void doFilterInternal(
			HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain
	) throws ServletException, IOException {
		RateLimitBucket bucket = classifyBucket(request.getRequestURI());
		String subjectKey = resolveSubjectKey(request);

		RateLimitDecision decision = rateLimitService.checkAndConsume(bucket, subjectKey);
		response.setHeader(HEADER_LIMIT, String.valueOf(decision.limit()));
		response.setHeader(HEADER_REMAINING, String.valueOf(decision.remaining()));
		response.setHeader(HEADER_WINDOW_SECONDS, String.valueOf(properties.getWindowSeconds()));

		if (!decision.allowed()) {
			response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
			securityExceptionHandler.writeError(
					response,
					HttpStatus.TOO_MANY_REQUESTS,
					"RATE_LIMIT_EXCEEDED",
					"Too many requests; retry after " + decision.retryAfterSeconds() + " second(s)"
			);
			return;
		}

		filterChain.doFilter(request, response);
	}

	private static RateLimitBucket classifyBucket(String uri) {
		if (uri == null) {
			return RateLimitBucket.API;
		}
		if (RIDER_LOCATION_PATTERN.matcher(uri).matches()) {
			return RateLimitBucket.LOCATION;
		}
		if (uri.equals("/api/auth/login") || uri.equals("/api/auth/register")) {
			return RateLimitBucket.AUTH;
		}
		if (uri.startsWith("/api/support/")) {
			return RateLimitBucket.SUPPORT;
		}
		return RateLimitBucket.API;
	}

	private static String resolveSubjectKey(HttpServletRequest request) {
		Authentication auth = SecurityContextHolder.getContext().getAuthentication();
		if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof AuthenticatedUser user) {
			return "user:" + user.userId();
		}
		String cfIp = request.getHeader("CF-Connecting-IP");
		if (cfIp != null && !cfIp.isBlank()) {
			return "ip:" + cfIp.trim();
		}
		String forwarded = request.getHeader("X-Forwarded-For");
		if (forwarded != null && !forwarded.isBlank()) {
			String firstIp = forwarded.split(",")[0].trim();
			if (!firstIp.isBlank()) {
				return "ip:" + firstIp;
			}
		}
		String remoteAddr = request.getRemoteAddr();
		return "ip:" + (remoteAddr == null || remoteAddr.isBlank() ? "unknown" : remoteAddr);
	}

}
