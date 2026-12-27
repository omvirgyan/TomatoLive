package com.tomatolive.config;

import java.util.Arrays;
import java.util.List;

import com.tomatolive.auth.security.JwtAuthenticationFilter;
import com.tomatolive.auth.security.JwtProperties;
import com.tomatolive.auth.security.RestSecurityExceptionHandler;
import com.tomatolive.common.outbox.OutboxProperties;
import com.tomatolive.delay.service.DelayClassificationProperties;
import com.tomatolive.dispatch.service.DispatchProperties;
import com.tomatolive.payment.service.PaymentWebhookProperties;
import com.tomatolive.ratelimit.filter.RedisRateLimitFilter;
import com.tomatolive.ratelimit.service.RateLimitProperties;
import com.tomatolive.rider.service.RiderLocationProperties;
import com.tomatolive.support.service.SupportProperties;
import com.tomatolive.tracking.service.TrackingProperties;
import com.tomatolive.user.service.AdminSeedProperties;
import jakarta.servlet.DispatcherType;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
@EnableConfigurationProperties({
		JwtProperties.class,
		AdminSeedProperties.class,
		PaymentWebhookProperties.class,
		RiderLocationProperties.class,
		OutboxProperties.class,
		DispatchProperties.class,
		TrackingProperties.class,
		DelayClassificationProperties.class,
		SupportProperties.class,
		RateLimitProperties.class
})
public class SecurityConfig {

	private final JwtAuthenticationFilter jwtAuthenticationFilter;
	private final RedisRateLimitFilter redisRateLimitFilter;
	private final RestSecurityExceptionHandler securityExceptionHandler;

	@Value("${app.eval-hooks-enabled:false}")
	private boolean evalHooksEnabled;

	@Value("${app.cors.allowed-origins:http://localhost:3000}")
	private String allowedOrigins;

	@Bean
	public CorsConfigurationSource corsConfigurationSource() {
		List<String> origins = Arrays.stream(allowedOrigins.split(","))
				.map(String::trim)
				.filter(s -> !s.isBlank() && !"*".equals(s))
				.toList();
		CorsConfiguration config = new CorsConfiguration();
		config.setAllowedOrigins(origins);
		config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
		config.setAllowedHeaders(List.of(
				"Authorization", "Content-Type", "Idempotency-Key", "X-Signature", "X-Request-Id", "Accept"
		));
		config.setExposedHeaders(List.of("X-Request-Id"));
		config.setAllowCredentials(true);
		config.setMaxAge(3600L);

		UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
		source.registerCorsConfiguration("/**", config);
		return source;
	}

	@Bean
	public FilterRegistrationBean<RedisRateLimitFilter> disableRateLimitServletAutoRegistration(
			RedisRateLimitFilter filter
	) {
		FilterRegistrationBean<RedisRateLimitFilter> reg = new FilterRegistrationBean<>(filter);
		reg.setEnabled(false);
		return reg;
	}

	@Bean
	public PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder();
	}

	@Bean
	public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		return http
				.cors(Customizer.withDefaults())
				.csrf(AbstractHttpConfigurer::disable)
				.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.formLogin(AbstractHttpConfigurer::disable)
				.httpBasic(AbstractHttpConfigurer::disable)
				.exceptionHandling(ex -> ex
						.authenticationEntryPoint(securityExceptionHandler)
						.accessDeniedHandler(securityExceptionHandler)
				)
				.authorizeHttpRequests(auth -> {
					auth.dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll();
					auth.requestMatchers(
							"/actuator/health",
							"/actuator/health/**",
							"/docs",
							"/docs/**",
							"/swagger-ui/**",
							"/swagger-ui.html",
							"/v3/api-docs",
							"/v3/api-docs/**",
							"/api/auth/register",
							"/api/auth/login"
					).permitAll();
					auth.requestMatchers(HttpMethod.POST, "/api/payments/webhook").permitAll();
					if (evalHooksEnabled) {
						auth.requestMatchers(HttpMethod.POST, "/api/eval/actors").permitAll();
					}
					auth.requestMatchers("/api/admin/**").hasRole("ADMIN")
							.requestMatchers("/api/riders/**").hasRole("RIDER")
							.requestMatchers("/api/support/**").hasRole("CUSTOMER")
							.requestMatchers(HttpMethod.POST, "/api/orders").hasRole("CUSTOMER")
							.requestMatchers("/api/orders/**").hasAnyRole("CUSTOMER", "RESTAURANT", "RIDER", "ADMIN")
							.anyRequest().authenticated();
				})
				.addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
				.addFilterAfter(redisRateLimitFilter, JwtAuthenticationFilter.class)
				.build();
	}

}
