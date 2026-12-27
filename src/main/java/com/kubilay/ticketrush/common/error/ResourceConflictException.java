package com.kubilay.ticketrush.common.error;

import org.springframework.http.HttpStatus;

public class ResourceConflictException extends ApiException {

	public ResourceConflictException(String errorCode, String message) {
		this(errorCode, message, null);
	}

	public ResourceConflictException(String errorCode, String message, Throwable cause) {
		super(HttpStatus.CONFLICT, errorCode, message, cause);
	}

}
