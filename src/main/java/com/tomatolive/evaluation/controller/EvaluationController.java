package com.tomatolive.evaluation.controller;

import com.tomatolive.evaluation.dto.request.EvalActorsRequest;
import com.tomatolive.evaluation.dto.response.EvalActorsResponse;
import com.tomatolive.evaluation.service.EvaluationService;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/eval")
@ConditionalOnProperty(name = "app.eval-hooks-enabled", havingValue = "true")
public class EvaluationController {

	private final EvaluationService evaluationService;

	public EvaluationController(EvaluationService evaluationService) {
		this.evaluationService = evaluationService;
	}

	@PostMapping("/actors")
	public ResponseEntity<EvalActorsResponse> createActors(@Valid @RequestBody EvalActorsRequest request) {
		return ResponseEntity.ok(evaluationService.createActors(request));
	}

}
