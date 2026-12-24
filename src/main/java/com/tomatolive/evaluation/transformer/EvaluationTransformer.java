package com.tomatolive.evaluation.transformer;

import java.util.List;

import com.tomatolive.evaluation.dto.response.EvalActorsResponse;
import com.tomatolive.evaluation.dto.response.EvalActorsResponse.ActorToken;
import com.tomatolive.evaluation.dto.response.EvalActorsResponse.RiderActor;
import com.tomatolive.user.entity.User;
import org.springframework.stereotype.Component;

@Component
public class EvaluationTransformer {

	public RiderActor toRiderActor(User user, String token, int capacity) {
		return new RiderActor(String.valueOf(user.getId()), token, capacity);
	}

	public ActorToken toActorToken(User user, String token) {
		return new ActorToken(String.valueOf(user.getId()), token);
	}

	public EvalActorsResponse toResponse(
			List<RiderActor> riders,
			List<ActorToken> restaurants,
			List<ActorToken> customers
	) {
		return new EvalActorsResponse(riders, restaurants, customers);
	}

}
