package com.tomatolive.support.service;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "app.support")
public class SupportProperties {

	/**
	 * Optional hosted LLM API key read from LLM_API_KEY env var.
	 * When blank, SupportService uses the deterministic grounded template fallback immediately.
	 */
	private String llmApiKey = "";

	/**
	 * OpenAI-compatible chat completions endpoint (configurable for any compatible provider).
	 */
	private String llmApiUrl = "https://api.openai.com/v1/chat/completions";

	/**
	 * Model identifier sent to the configured LLM provider.
	 */
	private String llmModel = "gpt-4o-mini";

	/**
	 * Hard HTTP connect + request timeout in milliseconds before falling back safely.
	 */
	private long llmTimeoutMs = 4_000L;

}
