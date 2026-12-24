package com.tomatolive.user.transformer;

import com.tomatolive.user.dto.response.UserProfileResponse;
import com.tomatolive.user.entity.User;
import org.springframework.stereotype.Component;

@Component
public class UserTransformer {

	public UserProfileResponse toProfileResponse(User user) {
		return new UserProfileResponse(
				user.getId(),
				user.getEmail(),
				user.getFullName(),
				user.getRole(),
				user.getCreatedAt()
		);
	}

}
