package com.kubilay.ticketrush.common.error;

import org.springframework.http.HttpStatus;

/**
 * Base for domain errors with a fixed HTTP status. The message is returned to the client,
 * so it must never contain internal details; put those in the cause, which is only logged.
 */
public abstract class ApiException extends RuntimeException {

	private final HttpStatus status;

	private final String errorCode;

	protected ApiException(HttpStatus status, String errorCode, String message, Throwable cause) {
		super(message, cause);
		this.status = status;
		this.errorCode = errorCode;
	}

	public HttpStatus getStatus() {
		return status;
	}

	public String getErrorCode() {
		return errorCode;
	}

}
