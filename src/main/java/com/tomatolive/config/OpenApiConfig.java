package com.tomatolive.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

	public static final String BEARER_SCHEME_NAME = "bearerAuth";

	@Bean
	public OpenAPI tomatoLiveOpenAPI() {
		return new OpenAPI()
				.info(new Info()
						.title("Tomato Live API")
						.description("Real-time order dispatch, rider capacity safety, live tracking, payments, and grounded AI support.")
						.version("1.0.0"))
				.components(new Components()
						.addSecuritySchemes(BEARER_SCHEME_NAME, new SecurityScheme()
								.name(BEARER_SCHEME_NAME)
								.type(SecurityScheme.Type.HTTP)
								.scheme("bearer")
								.bearerFormat("JWT")));
	}

}
