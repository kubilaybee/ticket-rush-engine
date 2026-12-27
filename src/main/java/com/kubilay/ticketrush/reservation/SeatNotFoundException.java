package com.kubilay.ticketrush.reservation;

import com.kubilay.ticketrush.common.error.ApiException;

import org.springframework.http.HttpStatus;

public class SeatNotFoundException extends ApiException {

	public SeatNotFoundException() {
		super(HttpStatus.NOT_FOUND, "SEAT_NOT_FOUND", "The seat does not exist.", null);
	}

}
