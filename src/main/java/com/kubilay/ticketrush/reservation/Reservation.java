package com.kubilay.ticketrush.reservation;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * References the seat by id instead of an association, so loading reservations never loads seats.
 */
@Entity
@Table(name = "reservations")
public class Reservation {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@Column(name = "seat_id", nullable = false, updatable = false)
	private UUID seatId;

	@Column(name = "user_id", nullable = false, updatable = false)
	private UUID userId;

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false, length = 16)
	private ReservationStatus status;

	@Column(name = "expires_at", nullable = false)
	private Instant expiresAt;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	protected Reservation() {
	}

	static Reservation active(UUID seatId, UUID userId, Instant createdAt, Instant expiresAt) {
		Reservation reservation = new Reservation();
		reservation.seatId = seatId;
		reservation.userId = userId;
		reservation.status = ReservationStatus.ACTIVE;
		reservation.createdAt = createdAt;
		reservation.expiresAt = expiresAt;
		return reservation;
	}

	public void confirm() {
		this.status = ReservationStatus.CONFIRMED;
	}

	public UUID getId() {
		return id;
	}

	public UUID getSeatId() {
		return seatId;
	}

	public UUID getUserId() {
		return userId;
	}

	public ReservationStatus getStatus() {
		return status;
	}

	public Instant getExpiresAt() {
		return expiresAt;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

}
