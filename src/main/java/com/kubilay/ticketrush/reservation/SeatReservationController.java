package com.kubilay.ticketrush.reservation;

import java.util.UUID;

import com.kubilay.ticketrush.ratelimit.RateLimited;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/seats")
public class SeatReservationController {

	private final SeatHoldService seatHoldService;

	private final ReservationProperties properties;

	public SeatReservationController(SeatHoldService seatHoldService, ReservationProperties properties) {
		this.seatHoldService = seatHoldService;
		this.properties = properties;
	}

	@RateLimited
	@PostMapping("/{seatId}/hold")
	@ResponseStatus(HttpStatus.CREATED)
	public HoldSeatResponse holdSeat(@PathVariable UUID seatId, @RequestHeader("X-User-Id") UUID userId,
			@RequestParam(required = false) LockStrategyType strategy) {
		LockStrategyType effective = strategy != null ? strategy : properties.defaultStrategy();
		return HoldSeatResponse.of(seatHoldService.holdSeat(seatId, userId, effective), effective);
	}

}
