package com.kubilay.ticketrush.idempotency;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Executes a controller method at most once per {@code Idempotency-Key} header and replays the
 * stored response afterwards. The method must return a {@code ResponseEntity}, whose status and
 * body are stored. Failed executions are not stored, so the same key can be retried.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Idempotent {

}
