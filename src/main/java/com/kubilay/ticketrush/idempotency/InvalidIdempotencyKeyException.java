package com.kubilay.ticketrush.idempotency;

import com.kubilay.ticketrush.common.error.ApiException;

import org.springframework.http.HttpStatus;

public class InvalidIdempotencyKeyException extends ApiException {

	public InvalidIdempotencyKeyException(String message) {
		super(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY", message, null);
	}

}
