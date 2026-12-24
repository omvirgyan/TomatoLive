package com.tomatolive;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ActuatorHealthTest {

	@LocalServerPort
	private int port;

	@Test
	@SuppressWarnings("unchecked")
	void actuatorHealthReturns200WithDependencyIndicatorsUp() {
		RestClient restClient = RestClient.create("http://localhost:" + port);

		ResponseEntity<Map<String, Object>> response = restClient.get()
				.uri("/actuator/health")
				.retrieve()
				.toEntity(new ParameterizedTypeReference<>() {
				});

		assertThat(response.getStatusCode().value()).isEqualTo(200);
		Map<String, Object> body = response.getBody();
		assertThat(body).isNotNull();
		System.out.println("ACTUATOR_HEALTH_RESPONSE=" + body);

		assertThat(body.get("status")).isEqualTo("UP");
		Map<String, Object> components = (Map<String, Object>) body.get("components");
		assertThat(components).isNotNull();
		assertThat(components).containsKeys("db", "redis", "rabbit");

		assertThat(((Map<String, Object>) components.get("db")).get("status")).isEqualTo("UP");
		assertThat(((Map<String, Object>) components.get("redis")).get("status")).isEqualTo("UP");
		assertThat(((Map<String, Object>) components.get("rabbit")).get("status")).isEqualTo("UP");
	}

	@Test
	void otherEndpointsRemainProtectedBySecurity() throws Exception {
		HttpClient client = HttpClient.newHttpClient();
		HttpRequest request = HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + port + "/api/orders/1"))
				.GET()
				.build();

		HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

		assertThat(response.statusCode()).isIn(401, 403);
	}

}
