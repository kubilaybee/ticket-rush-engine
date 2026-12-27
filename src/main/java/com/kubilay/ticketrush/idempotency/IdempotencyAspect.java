package com.kubilay.ticketrush.idempotency;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.UUID;

import com.kubilay.ticketrush.common.error.ResourceConflictException;
import com.kubilay.ticketrush.common.error.UnprocessableEntityException;

import jakarta.servlet.http.HttpServletRequest;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ResolvableType;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Aspect
@Component
public class IdempotencyAspect {

	private static final Logger log = LoggerFactory.getLogger(IdempotencyAspect.class);

	private static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

	private static final String USER_ID_HEADER = "X-User-Id";

	private static final int MAX_KEY_LENGTH = 255;

	private final IdempotencyRecordStore records;

	private final IdempotencyLock lock;

	private final ObjectMapper objectMapper;

	IdempotencyAspect(IdempotencyRecordStore records, IdempotencyLock lock, ObjectMapper objectMapper) {
		this.records = records;
		this.lock = lock;
		this.objectMapper = objectMapper;
	}

	@Around("@annotation(com.kubilay.ticketrush.idempotency.Idempotent)")
	public Object executeOnce(ProceedingJoinPoint joinPoint) throws Throwable {
		Method method = ((MethodSignature) joinPoint.getSignature()).getMethod();
		if (method.getReturnType() != ResponseEntity.class) {
			throw new IllegalStateException("@Idempotent requires a ResponseEntity return type: " + method);
		}
		HttpServletRequest request = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes())
			.getRequest();
		String key = requireKey(request);
		String requestHash = RequestFingerprint.of(request.getMethod(), request.getRequestURI(),
				request.getHeader(USER_ID_HEADER), requestBody(method, joinPoint.getArgs()));

		var existing = records.find(key);
		if (existing.isPresent()) {
			return replay(existing.get(), requestHash, method);
		}

		String lockToken = UUID.randomUUID().toString();
		if (!lock.tryAcquire(key, lockToken)) {
			return replayOrConflict(key, requestHash, method);
		}
		try {
			if (!records.insertInProgress(key, requestHash)) {
				return replayOrConflict(key, requestHash, method);
			}
			return executeAndStore(joinPoint, key);
		}
		finally {
			lock.release(key, lockToken);
		}
	}

	private ResponseEntity<?> executeAndStore(ProceedingJoinPoint joinPoint, String key) throws Throwable {
		ResponseEntity<?> response;
		try {
			response = (ResponseEntity<?>) joinPoint.proceed();
		}
		catch (Throwable ex) {
			releaseKey(key, ex);
			throw ex;
		}
		try {
			records.complete(key, response.getStatusCode().value(), objectMapper.writeValueAsString(response.getBody()));
		}
		catch (DataAccessException | TransactionException | JacksonException ex) {
			// The operation has already happened. Keeping the key IN_PROGRESS blocks a second execution.
			log.error("Request succeeded but its response was not stored, idempotency key {} stays IN_PROGRESS", key,
					ex);
		}
		return response;
	}

	private void releaseKey(String key, Throwable failure) {
		try {
			records.deleteInProgress(key);
		}
		catch (DataAccessException | TransactionException ex) {
			log.error("Could not delete idempotency key {} after a failure, it stays IN_PROGRESS", key, ex);
			failure.addSuppressed(ex);
		}
	}

	private ResponseEntity<?> replayOrConflict(String key, String requestHash, Method method) {
		// No record means the other request has only just started, or failed and is cleaning up.
		return replay(records.find(key).orElseThrow(IdempotencyAspect::inProgress), requestHash, method);
	}

	private ResponseEntity<?> replay(IdempotencyRecord record, String requestHash, Method method) {
		if (!record.requestHash().equals(requestHash)) {
			throw new UnprocessableEntityException("IDEMPOTENCY_PAYLOAD_MISMATCH",
					"The Idempotency-Key was already used for a different request.");
		}
		if (!record.completed()) {
			throw inProgress();
		}
		var bodyType = objectMapper.constructType(ResolvableType.forMethodReturnType(method).getGeneric().getType());
		Object body = objectMapper.readValue(record.responseBody(), bodyType);
		return ResponseEntity.status(record.httpStatus()).body(body);
	}

	private static ResourceConflictException inProgress() {
		return new ResourceConflictException("IDEMPOTENCY_CONFLICT",
				"A request with this Idempotency-Key is still being processed.");
	}

	private static String requireKey(HttpServletRequest request) {
		String key = request.getHeader(IDEMPOTENCY_KEY_HEADER);
		if (!StringUtils.hasText(key)) {
			throw new InvalidIdempotencyKeyException("The Idempotency-Key header is required.");
		}
		if (key.length() > MAX_KEY_LENGTH) {
			throw new InvalidIdempotencyKeyException(
					"The Idempotency-Key header must not exceed " + MAX_KEY_LENGTH + " characters.");
		}
		return key;
	}

	private static Object requestBody(Method method, Object[] args) {
		Parameter[] parameters = method.getParameters();
		for (int i = 0; i < parameters.length; i++) {
			if (parameters[i].isAnnotationPresent(RequestBody.class)) {
				return args[i];
			}
		}
		return null;
	}

}
