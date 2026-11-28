package com.playchale.api.events.internal.service;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.playchale.api.events.internal.domain.GameSettings;
import com.playchale.api.events.internal.domain.ResultRules;
import com.playchale.api.shared.error.BusinessException;
import com.playchale.api.shared.events.Happened;
import com.playchale.api.shared.security.RateLimiter;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Accountless court/table scorer links (CupOnline-style "sekretariat"): an organiser issues a
 * revocable magic link and 6-digit PIN for one game. A volunteer at the pitch or table opens the
 * link, enters the PIN, and records/clears match & heat results or moves match slots with zero
 * account signup.
 */
@Service
public class EventScorerService {

	private static final SecureRandom RANDOM = new SecureRandom();

	private static final int PIN_ATTEMPTS_PER_10M = 10;

	private final JdbcClient jdbc;

	private final Clock clock;

	private final EventAccess access;

	private final EventReader reader;

	private final EventPlayService play;

	private final RateLimiter limiter;

	private final Happened happened;

	EventScorerService(JdbcClient jdbc, Clock clock, EventAccess access, EventReader reader, EventPlayService play,
			RateLimiter limiter, Happened happened) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.access = access;
		this.reader = reader;
		this.play = play;
		this.limiter = limiter;
		this.happened = happened;
	}

	private record ScorerRow(UUID eventId, UUID gameId, String pinHash) {
	}

	/** Issues or rotates a game's court-scorer link + 6-digit PIN. Returned once. */
	@Transactional
	public EventViews.ScorerLink issue(UUID eventId, UUID gameId, String label, UUID userId) {
		var event = access.requireAdmin(eventId, userId);
		access.game(eventId, gameId);
		var token = EventService.code(24);
		var pin = String.format("%06d", RANDOM.nextInt(1_000_000));
		var cleanLabel = GameSettings.text(label, 60);
		var now = clock.instant().atOffset(ZoneOffset.UTC);
		jdbc.sql("""
				INSERT INTO event_game_scorers (game_id, token_hash, pin_hash, label, created_by, created_at, revoked_at)
				VALUES (:game, :tokenHash, :pinHash, :label, :by, :now, NULL)
				ON CONFLICT (game_id) DO UPDATE
				SET token_hash = EXCLUDED.token_hash, pin_hash = EXCLUDED.pin_hash, label = EXCLUDED.label,
				    created_by = EXCLUDED.created_by, created_at = EXCLUDED.created_at, revoked_at = NULL
				""").param("game", gameId).param("tokenHash", EventService.sha256(token)).param("pinHash", EventService.sha256(pin))
			.param("label", cleanLabel).param("by", userId).param("now", now).update();
		happened.record("event.scorer-link-issued", "event", eventId, userId, event.organisationId(), null,
				Map.of("game", gameId.toString()));
		return new EventViews.ScorerLink("/events/score/" + token, pin);
	}

	/** Revokes a game's active scorer link immediately. */
	@Transactional
	public EventViews.Detail revoke(UUID eventId, UUID gameId, UUID userId) {
		var event = access.requireAdmin(eventId, userId);
		access.game(eventId, gameId);
		jdbc.sql("UPDATE event_game_scorers SET revoked_at = :now WHERE game_id = :game AND revoked_at IS NULL")
			.param("now", clock.instant().atOffset(ZoneOffset.UTC)).param("game", gameId).update();
		happened.record("event.scorer-link-revoked", "event", eventId, userId, event.organisationId(), null,
				Map.of("game", gameId.toString()));
		return reader.detail(eventId, userId);
	}

	/** Public preview before entering the 6-digit PIN. */
	@Transactional(readOnly = true)
	public EventViews.ScorerPreview preview(String token) {
		var row = find(token);
		var event = access.event(row.eventId());
		var game = jdbc.sql("SELECT name, category, discipline, status FROM event_games WHERE id = :id").param("id", row.gameId())
			.query((rs, n) -> new String[] { rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4) }).single();
		return new EventViews.ScorerPreview(event.id(), event.name(), reader.brand(event), row.gameId(), game[0], game[1], game[2],
				game[3], event.status());
	}

	/** Unlocks the single-game scorer workspace after verifying the 6-digit PIN. */
	@Transactional(readOnly = true)
	public EventViews.ScorerWorkspace verify(String token, String pin, String connection) {
		var row = requirePin(token, pin, connection);
		return reader.scorerWorkspace(row.eventId(), row.gameId());
	}

	@Transactional
	public EventViews.ScorerWorkspace recordMatch(String token, String pin, UUID matchId, ResultRules.Asked asked, String connection) {
		var row = requirePin(token, pin, connection);
		play.recordMatchForScorer(row.eventId(), row.gameId(), matchId, asked);
		return reader.scorerWorkspace(row.eventId(), row.gameId());
	}

	@Transactional
	public EventViews.ScorerWorkspace clearMatch(String token, String pin, UUID matchId, String connection) {
		var row = requirePin(token, pin, connection);
		play.clearMatchForScorer(row.eventId(), row.gameId(), matchId);
		return reader.scorerWorkspace(row.eventId(), row.gameId());
	}

	@Transactional
	public EventViews.ScorerWorkspace moveMatch(String token, String pin, UUID matchId, EventPlayService.Slot slot, String connection) {
		var row = requirePin(token, pin, connection);
		play.moveMatchForScorer(row.eventId(), row.gameId(), matchId, slot);
		return reader.scorerWorkspace(row.eventId(), row.gameId());
	}

	@Transactional
	public EventViews.ScorerWorkspace recordHeat(String token, String pin, UUID heatId, List<EventPlayService.Placing> placings,
			String connection) {
		var row = requirePin(token, pin, connection);
		play.recordHeatForScorer(row.eventId(), row.gameId(), heatId, placings);
		return reader.scorerWorkspace(row.eventId(), row.gameId());
	}

	@Transactional
	public EventViews.ScorerWorkspace clearHeat(String token, String pin, UUID heatId, String connection) {
		var row = requirePin(token, pin, connection);
		play.clearHeatForScorer(row.eventId(), row.gameId(), heatId);
		return reader.scorerWorkspace(row.eventId(), row.gameId());
	}

	private ScorerRow requirePin(String token, String pin, String connection) {
		var row = find(token);
		var cleanPin = pin == null ? "" : pin.strip();
		var expected = row.pinHash().getBytes(java.nio.charset.StandardCharsets.UTF_8);
		var actual = EventService.sha256(cleanPin).getBytes(java.nio.charset.StandardCharsets.UTF_8);
		if (!MessageDigest.isEqual(expected, actual)) {
			if (!limiter.tryAcquire("event-scorer-pin:" + connection + ":" + row.gameId(), Duration.ofMinutes(10), PIN_ATTEMPTS_PER_10M)) {
				throw BusinessException.conflict("Too many wrong PINs. Wait a few minutes or ask the organiser for a new link.");
			}
			throw BusinessException.unauthenticated("That PIN doesn’t match. Ask the organiser for the 6-digit PIN.");
		}
		return row;
	}

	private ScorerRow find(String token) {
		var clean = token == null ? "" : token.strip();
		if (clean.isEmpty()) {
			throw BusinessException.notFound("That scorer link doesn’t work any more. Ask the organiser for a new one.");
		}
		return jdbc.sql("""
				SELECT g.event_id, s.game_id, s.pin_hash
				FROM event_game_scorers s JOIN event_games g ON g.id = s.game_id
				WHERE s.token_hash = :hash AND s.revoked_at IS NULL
				""").param("hash", EventService.sha256(clean))
			.query((rs, n) -> new ScorerRow((UUID) rs.getObject(1), (UUID) rs.getObject(2), rs.getString(3)))
			.optional()
			.orElseThrow(() -> BusinessException.notFound("That scorer link doesn’t work any more. Ask the organiser for a new one."));
	}

}
