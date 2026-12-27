package com.kubilay.ticketrush.common.error;

import org.springframework.http.HttpStatus;

public class ResourceGoneException extends ApiException {

	public ResourceGoneException(String errorCode, String message) {
		this(errorCode, message, null);
	}

	public ResourceGoneException(String errorCode, String message, Throwable cause) {
		super(HttpStatus.GONE, errorCode, message, cause);
	}

}
