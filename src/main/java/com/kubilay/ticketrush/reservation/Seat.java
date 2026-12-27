package com.kubilay.ticketrush.reservation;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

@Entity
@Table(name = "seats")
public class Seat {

	@Id
	private UUID id;

	@Column(name = "event_id", nullable = false, updatable = false)
	private UUID eventId;

	@Column(name = "seat_no", nullable = false, updatable = false, length = 32)
	private String seatNo;

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false, length = 16)
	private SeatStatus status;

	@Column(name = "held_by")
	private UUID heldBy;

	@Column(name = "held_until")
	private Instant heldUntil;

	@Version
	@Column(name = "version", nullable = false)
	private long version;

	protected Seat() {
	}

	boolean isHoldableAt(Instant now) {
		return status == SeatStatus.AVAILABLE
				|| (status == SeatStatus.HELD && heldUntil != null && heldUntil.isBefore(now));
	}

	void hold(UUID userId, Instant until) {
		this.status = SeatStatus.HELD;
		this.heldBy = userId;
		this.heldUntil = until;
	}

	public UUID getId() {
		return id;
	}

	public UUID getEventId() {
		return eventId;
	}

	public String getSeatNo() {
		return seatNo;
	}

	public SeatStatus getStatus() {
		return status;
	}

	public UUID getHeldBy() {
		return heldBy;
	}

	public Instant getHeldUntil() {
		return heldUntil;
	}

}
