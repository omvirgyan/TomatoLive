package com.tomatolive.common.response;

import java.util.List;

public record ApiErrorResponse(ErrorBody error) {

	public static ApiErrorResponse of(String code, String message) {
		return new ApiErrorResponse(new ErrorBody(code, message, List.of()));
	}

	public static ApiErrorResponse of(String code, String message, List<FieldErrorDetail> details) {
		return new ApiErrorResponse(new ErrorBody(code, message, details == null ? List.of() : List.copyOf(details)));
	}

	public record ErrorBody(String code, String message, List<FieldErrorDetail> details) {
	}

	public record FieldErrorDetail(String field, String message) {
	}

}
