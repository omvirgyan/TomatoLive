package com.tomatolive.config;

import com.tomatolive.auth.security.JwtAuthenticationFilter;
import com.tomatolive.auth.security.JwtProperties;
import com.tomatolive.auth.security.RestSecurityExceptionHandler;
import com.tomatolive.common.outbox.OutboxProperties;
import com.tomatolive.delay.service.DelayClassificationProperties;
import com.tomatolive.dispatch.service.DispatchProperties;
import com.tomatolive.payment.service.PaymentWebhookProperties;
import com.tomatolive.rider.service.RiderLocationProperties;
import com.tomatolive.support.service.SupportProperties;
import com.tomatolive.tracking.service.TrackingProperties;
import com.tomatolive.user.service.AdminSeedProperties;
import jakarta.servlet.DispatcherType;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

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
		SupportProperties.class
})
public class SecurityConfig {

	private final JwtAuthenticationFilter jwtAuthenticationFilter;
	private final RestSecurityExceptionHandler securityExceptionHandler;

	@Value("${app.eval-hooks-enabled:false}")
	private boolean evalHooksEnabled;

	@Bean
	public PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder();
	}

	@Bean
	public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		return http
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
				.build();
	}

}
