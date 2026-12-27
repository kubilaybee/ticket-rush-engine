package com.kubilay.ticketrush.payment;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import com.kubilay.ticketrush.common.error.ApiException;
import com.kubilay.ticketrush.common.error.ResourceGoneException;
import com.kubilay.ticketrush.outbox.OutboxEventStore;
import com.kubilay.ticketrush.outbox.TicketIssuedEvent;
import com.kubilay.ticketrush.reservation.Reservation;
import com.kubilay.ticketrush.reservation.ReservationRepository;
import com.kubilay.ticketrush.reservation.ReservationStatus;
import com.kubilay.ticketrush.reservation.Seat;
import com.kubilay.ticketrush.reservation.SeatConflicts;
import com.kubilay.ticketrush.reservation.SeatNotFoundException;
import com.kubilay.ticketrush.reservation.SeatRepository;
import com.kubilay.ticketrush.reservation.SeatStatus;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentCheckoutService {

	private final SeatRepository seats;

	private final ReservationRepository reservations;

	private final PaymentGateway paymentGateway;

	private final OutboxEventStore outboxEvents;

	public PaymentCheckoutService(SeatRepository seats, ReservationRepository reservations,
			PaymentGateway paymentGateway, OutboxEventStore outboxEvents) {
		this.seats = seats;
		this.reservations = reservations;
		this.paymentGateway = paymentGateway;
		this.outboxEvents = outboxEvents;
	}

	/**
	 * The charge happens inside the transaction on purpose. The seat update locks the row, so nobody
	 * else can take over or pay for the seat meanwhile, and a failed charge rolls the sale back. Only
	 * the outbox event follows the charge, because it contains the payment reference.
	 * The price is one database connection held for the duration of the gateway call.
	 */
	@Transactional
	public PaymentCheckoutResponse checkout(UUID userId, PaymentCheckoutRequest request, String idempotencyKey) {
		UUID seatId = request.seatId();
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		if (seats.sellIfHeldBy(seatId, userId, now) == 0) {
			throw rejectionFor(seatId, userId);
		}
		Reservation reservation = confirmReservation(seatId, userId, now);

		PaymentReceipt receipt = paymentGateway.charge(userId, seatId, request.amount(), request.currency(),
				idempotencyKey);
		outboxEvents.add(new TicketIssuedEvent(UUID.randomUUID(), reservation.getId(), seatId, userId,
				receipt.paymentReference(), request.amount(), request.currency(), now));

		return new PaymentCheckoutResponse(reservation.getId(), seatId, userId, SeatStatus.SOLD.name(),
				receipt.paymentReference(), request.amount(), request.currency(), now);
	}

	private Reservation confirmReservation(UUID seatId, UUID userId, Instant now) {
		// Only the current hold is unexpired; earlier expired holds of the same user may still be ACTIVE.
		Reservation reservation = reservations
			.findBySeatIdAndUserIdAndStatusAndExpiresAtAfter(seatId, userId, ReservationStatus.ACTIVE, now)
			.orElseThrow(() -> new IllegalStateException("Held seat " + seatId + " has no active reservation"));
		reservation.confirm();
		// Flush so that a database error surfaces before the charge.
		return reservations.saveAndFlush(reservation);
	}

	private ApiException rejectionFor(UUID seatId, UUID userId) {
		Seat seat = seats.findById(seatId).orElseThrow(SeatNotFoundException::new);
		boolean holdExpired = seat.getStatus() == SeatStatus.AVAILABLE
				|| (seat.getStatus() == SeatStatus.HELD && userId.equals(seat.getHeldBy()));
		return holdExpired ? new ResourceGoneException("HOLD_EXPIRED", "The hold on this seat has expired.")
				: SeatConflicts.seatUnavailable();
	}

}
