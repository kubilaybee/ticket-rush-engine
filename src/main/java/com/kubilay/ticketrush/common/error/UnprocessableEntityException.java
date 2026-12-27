package com.kubilay.ticketrush.common.error;

import org.springframework.http.HttpStatus;

public class UnprocessableEntityException extends ApiException {

	public UnprocessableEntityException(String errorCode, String message) {
		this(errorCode, message, null);
	}

	public UnprocessableEntityException(String errorCode, String message, Throwable cause) {
		super(HttpStatus.UNPROCESSABLE_CONTENT, errorCode, message, cause);
	}

}
