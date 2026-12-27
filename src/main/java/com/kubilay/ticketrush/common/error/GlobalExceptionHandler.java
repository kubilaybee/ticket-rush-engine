package com.kubilay.ticketrush.common.error;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

	private static final String ERROR_CODE = "errorCode";

	private static final String REQUEST_LEVEL_ERROR = "request";

	private static final String INVALID_VALUE = "invalid value";

	@ExceptionHandler(ApiException.class)
	ResponseEntity<Object> handleApiException(ApiException ex, WebRequest request) {
		return respond(ex, ex.getStatus(), ex.getErrorCode(), ex.getMessage(), request);
	}

	@ExceptionHandler(RateLimitExceededException.class)
	ResponseEntity<Object> handleRateLimitExceeded(RateLimitExceededException ex, WebRequest request) {
		HttpHeaders headers = new HttpHeaders();
		headers.set(HttpHeaders.RETRY_AFTER, Long.toString(ex.getRetryAfterSeconds()));
		return respond(ex, ex.getStatus(), ex.getErrorCode(), ex.getMessage(), headers, request);
	}

	@ExceptionHandler(IllegalArgumentException.class)
	ResponseEntity<Object> handleIllegalArgument(IllegalArgumentException ex, WebRequest request) {
		logger.warn("Request rejected with 400 because of an illegal argument", ex);
		return respond(ex, HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "The request contains an invalid argument.",
				request);
	}

	@ExceptionHandler(Exception.class)
	ResponseEntity<Object> handleUnexpected(Exception ex, WebRequest request) {
		return respond(ex, HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", null, request);
	}

	@Override
	protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		Map<String, List<String>> errors = new TreeMap<>();
		ex.getAllErrors().forEach(error -> addError(errors, error));
		return handleExceptionInternal(ex, validationProblem(status, errors), headers, status, request);
	}

	@Override
	protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		// An invalid return value is a server bug (500), not a client error.
		if (ex.isForReturnValue()) {
			return handleExceptionInternal(ex, null, headers, status, request);
		}
		Map<String, List<String>> errors = new TreeMap<>();
		for (ParameterValidationResult result : ex.getParameterValidationResults()) {
			if (result instanceof ParameterErrors parameterErrors) {
				parameterErrors.getAllErrors().forEach(error -> addError(errors, error));
			}
			else {
				String name = result.getMethodParameter().getParameterName();
				result.getResolvableErrors()
					.forEach(error -> addError(errors, name != null ? name : REQUEST_LEVEL_ERROR, error));
			}
		}
		ex.getCrossParameterValidationResults().forEach(error -> addError(errors, REQUEST_LEVEL_ERROR, error));
		return handleExceptionInternal(ex, validationProblem(status, errors), headers, status, request);
	}

	@Override
	protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
			HttpStatusCode status, WebRequest request) {
		if (status.is5xxServerError()) {
			logger.error("Request failed with status " + status.value(), ex);
		}
		return super.handleExceptionInternal(ex, body, headers, status, request);
	}

	@Override
	protected ResponseEntity<Object> createResponseEntity(Object body, HttpHeaders headers, HttpStatusCode status,
			WebRequest request) {
		if (body instanceof ProblemDetail problem) {
			if (status.value() == HttpStatus.INTERNAL_SERVER_ERROR.value()) {
				problem.setDetail("An unexpected error occurred. Please try again later.");
				problem.setProperty(ERROR_CODE, "INTERNAL_ERROR");
			}
			else if (problem.getProperties() == null || !problem.getProperties().containsKey(ERROR_CODE)) {
				HttpStatus resolved = HttpStatus.resolve(status.value());
				problem.setProperty(ERROR_CODE, resolved != null ? resolved.name() : "HTTP_" + status.value());
			}
			problem.setProperty("timestamp", Instant.now());
		}
		return super.createResponseEntity(body, headers, status, request);
	}

	private ResponseEntity<Object> respond(Exception ex, HttpStatus status, String errorCode, String detail,
			WebRequest request) {
		return respond(ex, status, errorCode, detail, new HttpHeaders(), request);
	}

	private ResponseEntity<Object> respond(Exception ex, HttpStatus status, String errorCode, String detail,
			HttpHeaders headers, WebRequest request) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
		problem.setProperty(ERROR_CODE, errorCode);
		return handleExceptionInternal(ex, problem, headers, status, request);
	}

	private static ProblemDetail validationProblem(HttpStatusCode status, Map<String, List<String>> errors) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, "Request validation failed.");
		problem.setProperty(ERROR_CODE, "VALIDATION_FAILED");
		problem.setProperty("errors", errors);
		return problem;
	}

	private static void addError(Map<String, List<String>> errors, ObjectError error) {
		addError(errors, error instanceof FieldError fieldError ? fieldError.getField() : REQUEST_LEVEL_ERROR, error);
	}

	private static void addError(Map<String, List<String>> errors, String field, MessageSourceResolvable error) {
		// The default message of a type mismatch names Java classes.
		boolean typeMismatch = error instanceof FieldError fieldError && fieldError.isBindingFailure();
		String message = typeMismatch ? null : error.getDefaultMessage();
		errors.computeIfAbsent(field, key -> new ArrayList<>()).add(message != null ? message : INVALID_VALUE);
	}

}
