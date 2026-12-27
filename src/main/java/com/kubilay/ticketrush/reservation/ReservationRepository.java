package com.kubilay.ticketrush.reservation;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ReservationRepository extends JpaRepository<Reservation, UUID> {

	Optional<Reservation> findBySeatIdAndUserIdAndStatusAndExpiresAtAfter(UUID seatId, UUID userId,
			ReservationStatus status, Instant now);

}
