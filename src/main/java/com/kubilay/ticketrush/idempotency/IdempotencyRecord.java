package com.kubilay.ticketrush.idempotency;

record IdempotencyRecord(String requestHash, boolean completed, Integer httpStatus, String responseBody) {

}
