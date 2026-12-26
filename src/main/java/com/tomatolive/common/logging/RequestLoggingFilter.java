package com.tomatolive.common.logging;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Populates SLF4J MDC with requestId and (when applicable) orderId for structured
 * log correlation across HTTP handlers and downstream services.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestLoggingFilter extends OncePerRequestFilter {

	public static final String HEADER_REQUEST_ID = "X-Request-Id";
	public static final String MDC_REQUEST_ID = "requestId";
	public static final String MDC_ORDER_ID = "orderId";

	private static final Pattern ORDER_ID_PATH_PATTERN = Pattern.compile("^/api/orders/(\\d+)(?:/.*)?$");

	@Override
	protected void doFilterInternal(
			HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain
	) throws ServletException, IOException {
		String requestId = resolveRequestId(request.getHeader(HEADER_REQUEST_ID));
		MDC.put(MDC_REQUEST_ID, requestId);
		response.setHeader(HEADER_REQUEST_ID, requestId);

		String uri = request.getRequestURI();
		if (uri != null) {
			Matcher matcher = ORDER_ID_PATH_PATTERN.matcher(uri);
			if (matcher.matches()) {
				MDC.put(MDC_ORDER_ID, matcher.group(1));
			}
		}

		try {
			filterChain.doFilter(request, response);
		} finally {
			MDC.remove(MDC_REQUEST_ID);
			MDC.remove(MDC_ORDER_ID);
		}
	}

	private static String resolveRequestId(String incoming) {
		if (incoming != null && !incoming.isBlank() && incoming.length() <= 64) {
			return incoming.trim();
		}
		return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
	}

}
