package com.tomatolive.auth.security;

import java.io.IOException;
import java.util.List;

import com.tomatolive.common.exception.UnauthorizedException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

	private static final String BEARER_PREFIX = "Bearer ";

	private final JwtService jwtService;
	private final RestSecurityExceptionHandler securityExceptionHandler;

	public JwtAuthenticationFilter(
			JwtService jwtService,
			RestSecurityExceptionHandler securityExceptionHandler
	) {
		this.jwtService = jwtService;
		this.securityExceptionHandler = securityExceptionHandler;
	}

	@Override
	protected void doFilterInternal(
			HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain
	) throws ServletException, IOException {
		String header = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (header == null || !header.startsWith(BEARER_PREFIX)) {
			filterChain.doFilter(request, response);
			return;
		}

		String token = header.substring(BEARER_PREFIX.length()).trim();
		try {
			AuthenticatedUser principal = jwtService.parseAndValidate(token);
			var authorities = List.of(new SimpleGrantedAuthority("ROLE_" + principal.role().name()));
			var authentication = new UsernamePasswordAuthenticationToken(principal, null, authorities);
			authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
			SecurityContextHolder.getContext().setAuthentication(authentication);
			filterChain.doFilter(request, response);
		} catch (UnauthorizedException ex) {
			SecurityContextHolder.clearContext();
			securityExceptionHandler.writeError(response, HttpStatus.UNAUTHORIZED, ex.getCode(), ex.getMessage());
		}
	}

}
