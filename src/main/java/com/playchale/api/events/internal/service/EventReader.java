package com.playchale.api.events.internal.service;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.playchale.api.events.internal.service.EventAccess.EventRow;
import com.playchale.api.organisations.api.OrganisationAccess;
import com.playchale.api.shared.error.BusinessException;
import com.playchale.api.shared.maps.Pin;
import com.playchale.api.users.api.UserDirectory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Puts an event together for its screens: every group, person, game and entry in one answer. */
@Component
class EventReader {

	private final JdbcClient jdbc;

	private final OrganisationAccess organisations;

	private final UserDirectory users;

	private final EventAccess access;

	private final EventStandings standings;

	private final long publicCacheMs;

	private record Cached<T>(T value, long expiresAtMs) {
	}

	private final java.util.concurrent.ConcurrentHashMap<String, Cached<EventViews.Detail>> publicCache = new java.util.concurrent.ConcurrentHashMap<>();

	private final java.util.concurrent.ConcurrentHashMap<String, Cached<EventViews.Board>> boardCache = new java.util.concurrent.ConcurrentHashMap<>();

	EventReader(JdbcClient jdbc, OrganisationAccess organisations, UserDirectory users, EventAccess access, EventStandings standings,
			@org.springframework.beans.factory.annotation.Value("${playchale.events.public-cache-ms:5000}") long publicCacheMs) {
		this.jdbc = jdbc;
		this.organisations = organisations;
		this.users = users;
		this.access = access;
		this.standings = standings;
		this.publicCacheMs = publicCacheMs;
	}

	@Transactional(readOnly = true)
	EventViews.Detail detail(UUID eventId, UUID viewerId) {
		var row = access.event(eventId);
		var role = access.role(row, viewerId);
		if (role == null) {
			throw BusinessException.notFound(EventAccess.GONE);
		}
		return build(row, viewerId, role);
	}

	/** Full event view for internal notification dispatch when an accountless scorer acts. */
	@Transactional(readOnly = true)
	EventViews.Detail detailForSystem(UUID eventId) {
		return build(access.event(eventId), null, "admin");
	}

	/** Single-game workspace for an accountless court scorer (after PIN verification). */
	@Transactional(readOnly = true)
	EventViews.ScorerWorkspace scorerWorkspace(UUID eventId, UUID gameId) {
		var detail = build(access.event(eventId), null, null);
		var game = detail.games().stream().filter(g -> g.id().equals(gameId)).findFirst()
			.orElseThrow(() -> BusinessException.notFound("That game isn’t in this event any more."));
		var info = detail.event();
		return new EventViews.ScorerWorkspace(info.id(), info.name(), info.timezone(), detail.organisation(), info.status(),
				detail.groups(), game.forPublic());
	}

	/** Accountless MyTeam workspace for a group's revocable rep link. */
	@Transactional(readOnly = true)
	EventViews.RepWorkspace repWorkspace(UUID eventId, UUID groupId) {
		var detail = build(access.event(eventId), null, "admin");
		var group = detail.groups().stream().filter(g -> g.id().equals(groupId)).findFirst()
			.orElseThrow(() -> BusinessException.notFound("That group isn’t in this event any more."));
		var groupPeople = detail.people().stream().filter(p -> groupId.equals(p.groupId())).map(EventViews.Person::withoutPhone).toList();
		var groupGames = detail.games().stream().map(g -> {
			var entries = g.entries().stream().filter(e -> groupId.equals(e.groupId())).toList();
			var interested = g.interested().stream().filter(pid -> groupPeople.stream().anyMatch(p -> p.id().equals(pid))).toList();
			return new EventViews.Game(g.id(), g.discipline(), g.name(), g.category(), g.entryKind(), g.teamSize(), g.format(), g.scoring(),
					g.bestOf(), g.drawsAllowed(), g.thirdPlace(), g.heatSize(), g.advancePerHeat(), g.poolSize(), g.advancePerPool(),
					g.location(), g.startsAt(), g.matchMinutes(), g.locations(), g.status(), g.position(), List.of(), entries, interested,
					List.of(), List.of(), null, null, List.of(), null, g.plate(), null, g.streamUrl());
		}).toList();
		var info = detail.event();
		return new EventViews.RepWorkspace(info.id(), info.name(), detail.organisation(), info.startsOn(), info.endsOn(), info.status(),
				info.registrationOpen(), info.entryFee(), info.groupFee(), info.currency(), group, groupPeople, groupGames);
	}

	/**
	 * The event behind a board link, for a screen nobody is signed in on: the overall table, how each
	 * game stands and who's up next, and the latest results.
	 */
	@Transactional(readOnly = true)
	EventViews.Board board(String token) {
		var key = token == null ? "" : token.strip();
		var nowMs = System.currentTimeMillis();
		if (publicCacheMs > 0) {
			var hit = boardCache.get(key);
			if (hit != null && hit.expiresAtMs() > nowMs) {
				return hit.value();
			}
		}
		var eventId = jdbc.sql("SELECT id FROM events WHERE board_token = :token").param("token", key)
			.query(UUID.class).optional()
			.orElseThrow(() -> BusinessException.notFound("That board link doesn’t work any more. Ask the organisers for the new one."));
		var detail = build(access.event(eventId), null, null);
		var info = detail.event();
		var latest = new ArrayList<EventViews.Latest>();
		var groupNames = detail.groups().stream().collect(java.util.stream.Collectors.toMap(EventViews.Group::id, EventViews.Group::name));
		var games = detail.games().stream().map(g -> applyYouthSafe(g, info.hideStandings(), info.maskPublicNames(), groupNames)).toList();
		var boardGames = new ArrayList<EventViews.BoardGame>();
		for (var game : games) {
			var name = game.category() == null ? game.name() : game.name() + " · " + game.category();
			var places = info.hideStandings() ? List.<String>of() : game.places().stream().limit(3).map(e -> EventStandings.nameOf(game, e)).toList();
			var next = new ArrayList<EventViews.Next>();
			for (var m : game.matches()) {
				if (m.recordedAt() != null && m.homeEntryId() != null && m.awayEntryId() != null) {
					latest.add(new EventViews.Latest(name, EventPlayService.summary(game, m), m.recordedAt()));
				}
				else if (m.recordedAt() == null && m.homeEntryId() != null && m.awayEntryId() != null) {
					next.add(new EventViews.Next(EventStandings.nameOf(game, m.homeEntryId()) + " v " + EventStandings.nameOf(game, m.awayEntryId()),
							m.startsAt(), m.location()));
				}
			}
			for (var h : game.heats()) {
				if (h.recordedAt() != null) {
					latest.add(new EventViews.Latest(name, EventPlayService.summary(game, h), h.recordedAt()));
				}
				else {
					next.add(new EventViews.Next(("final".equals(h.stage()) ? "Final" : "Heat " + h.number()) + ": "
							+ h.lanes().stream().map(l -> EventStandings.nameOf(game, l.entryId())).collect(java.util.stream.Collectors.joining(", ")),
							h.startsAt(), h.location()));
				}
			}
			// Soonest first where there's a time; the bracket's order where there isn't.
			next.sort(java.util.Comparator.comparing(EventViews.Next::startsAt, java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())));
			boardGames.add(new EventViews.BoardGame(game.id(), game.discipline(), name, game.category(), game.status(), game.location(),
					game.startsAt(), places, next.stream().limit(2).toList()));
		}
		latest.sort(java.util.Comparator.comparing(EventViews.Latest::at).reversed());
		// The board shows today's latest word from the organisers; yesterday's has had its moment.
		var announcement = announcements(eventId, 1).stream().filter(a -> a.postedAt().isAfter(java.time.Instant.now().minus(java.time.Duration.ofHours(12))))
			.findFirst().orElse(null);
		var result = new EventViews.Board(info.name(), info.timezone(), detail.organisation(), info.startsOn(), info.endsOn(), info.venue(), info.status(),
				detail.groups(), info.hideStandings() ? List.of() : detail.table(), boardGames, latest.stream().limit(8).toList(), java.time.Instant.now(), announcement, detail.sponsors(),
				info.publicPath(), info.hideStandings(), info.streamUrl());
		if (publicCacheMs > 0) {
			if (boardCache.size() > 500) {
				boardCache.clear();
			}
			boardCache.put(key, new Cached<>(result, nowMs + publicCacheMs));
		}
		return result;
	}

	/**
	 * The event's public page, when its admins turned one on: the games, results and table as the
	 * board shows them (names only, nobody's account, no money, no links), with today's latest word
	 * from the organisers. Open to anyone with the link.
	 */
	@Transactional(readOnly = true)
	EventViews.Detail publicView(String slug) {
		var key = slug == null ? "" : slug.strip().toLowerCase(java.util.Locale.ROOT);
		var nowMs = System.currentTimeMillis();
		if (publicCacheMs > 0) {
			var hit = publicCache.get(key);
			if (hit != null && hit.expiresAtMs() > nowMs) {
				return hit.value();
			}
		}
		var eventId = jdbc.sql("SELECT id FROM events WHERE public_slug = :slug")
			.param("slug", key).query(UUID.class).optional()
			.orElseThrow(() -> BusinessException.notFound("This page isn’t public any more. Ask the organisers for the link."));
		var detail = build(access.event(eventId), null, null);
		var info = detail.event();
		var latest = announcements(eventId, 1).stream()
			.filter(a -> a.postedAt().isAfter(java.time.Instant.now().minus(java.time.Duration.ofHours(12))))
			.map(a -> new EventViews.Announcement(a.id(), a.body(), a.postedAt(), null)).toList();
		var groupNames = detail.groups().stream().collect(java.util.stream.Collectors.toMap(EventViews.Group::id, EventViews.Group::name));
		var publicGames = detail.games().stream()
			.map(EventViews.Game::forPublic)
			.map(g -> applyYouthSafe(g, info.hideStandings(), info.maskPublicNames(), groupNames))
			.toList();
		var result = new EventViews.Detail(info.forPublic(), detail.organisation(), null, detail.groups(), List.of(),
				publicGames, info.hideStandings() ? List.of() : detail.table(), null, latest, detail.sponsors());
		if (publicCacheMs > 0) {
			if (publicCache.size() > 500) {
				publicCache.clear();
			}
			publicCache.put(key, new Cached<>(result, nowMs + publicCacheMs));
		}
		return result;
	}

	/** Masks individual names and/or hides competitive standings on public pages & projector boards when Youth-Safe toggles are on. */
	private static EventViews.Game applyYouthSafe(EventViews.Game game, boolean hideStandings, boolean maskPublicNames, Map<UUID, String> groupNames) {
		if (!hideStandings && !maskPublicNames) {
			return game;
		}
		var entries = game.entries();
		if (maskPublicNames && !"team".equals(game.entryKind())) {
			var counters = new HashMap<String, Integer>();
			entries = entries.stream().map(e -> {
				var base = e.groupId() != null ? groupNames.getOrDefault(e.groupId(), "Participant") : "Participant";
				var n = counters.merge(base, 1, Integer::sum);
				return new EventViews.Entry(e.id(), base + " #" + n, e.groupId(), List.of(), e.seed(), e.status(), e.pool());
			}).toList();
		}
		return new EventViews.Game(game.id(), game.discipline(), game.name(), game.category(), game.entryKind(), game.teamSize(), game.format(),
				game.scoring(), game.bestOf(), game.drawsAllowed(), game.thirdPlace(), game.heatSize(), game.advancePerHeat(), game.poolSize(),
				game.advancePerPool(), game.location(), game.startsAt(), game.matchMinutes(), game.locations(), game.status(), game.position(),
				game.coordinators(), entries, game.interested(), game.matches(), game.heats(),
				hideStandings ? null : game.table(), hideStandings ? null : game.pools(), hideStandings ? List.of() : game.places(),
				game.scorerLinkActive(), game.plate(), hideStandings ? null : game.plateWinnerEntryId(), game.streamUrl());
	}

	/** Opt-in public directory of Games Days & Cups: featured ("Fokus") first, then chronological. */
	@Transactional(readOnly = true)
	List<EventViews.DirectoryEntry> directory(String area, String discipline, String when, Boolean registrationOpen, String query) {
		var today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
		var sql = new StringBuilder("""
				SELECT e.id, e.name, o.name AS org_name, o.primary_colour, e.starts_on, e.ends_on, e.venue_name, e.venue_area,
				       e.status, e.registration_open, e.featured, e.public_slug, e.stream_url IS NOT NULL AS has_stream,
				       (SELECT count(*) FROM event_groups g WHERE g.event_id = e.id) AS groups_count,
				       COALESCE((SELECT array_agg(DISTINCT gm.discipline) FROM event_games gm WHERE gm.event_id = e.id), ARRAY[]::text[]) AS disciplines
				FROM events e
				JOIN organisations o ON o.id = e.organisation_id
				WHERE e.listed_in_directory = true AND e.public_slug IS NOT NULL AND e.status <> 'cancelled'
				""");
		var params = new HashMap<String, Object>();
		if ("live".equals(when)) {
			sql.append(" AND e.starts_on <= :today AND e.ends_on >= :today AND e.status = 'open'");
			params.put("today", today);
		}
		else if ("past".equals(when)) {
			sql.append(" AND (e.ends_on < :today OR e.status = 'finished')");
			params.put("today", today);
		}
		else {
			sql.append(" AND e.ends_on >= :today AND e.status = 'open'");
			params.put("today", today);
		}
		if (Boolean.TRUE.equals(registrationOpen)) {
			sql.append(" AND e.registration_open = true");
		}
		if (area != null && !area.isBlank()) {
			sql.append(" AND lower(coalesce(e.venue_area, '') || ' ' || coalesce(e.venue_name, '')) LIKE :area");
			params.put("area", "%" + area.strip().toLowerCase(java.util.Locale.ROOT) + "%");
		}
		if (query != null && !query.isBlank()) {
			sql.append(" AND lower(e.name || ' ' || o.name || ' ' || coalesce(e.venue_area, '')) LIKE :q");
			params.put("q", "%" + query.strip().toLowerCase(java.util.Locale.ROOT) + "%");
		}
		if (discipline != null && !discipline.isBlank()) {
			sql.append(" AND EXISTS (SELECT 1 FROM event_games gm WHERE gm.event_id = e.id AND gm.discipline = :disc)");
			params.put("disc", discipline.strip().toLowerCase(java.util.Locale.ROOT));
		}
		sql.append(" ORDER BY e.featured DESC, e.starts_on ASC LIMIT 60");
		var stmt = jdbc.sql(sql.toString());
		for (var e : params.entrySet()) {
			stmt = stmt.param(e.getKey(), e.getValue());
		}
		return stmt.query((rs, n) -> {
			var arr = rs.getArray("disciplines");
			var discs = arr == null ? List.<String>of() : Arrays.asList((String[]) arr.getArray());
			return new EventViews.DirectoryEntry((UUID) rs.getObject("id"), rs.getString("name"), rs.getString("org_name"),
					rs.getString("primary_colour"), rs.getObject("starts_on", java.time.LocalDate.class),
					rs.getObject("ends_on", java.time.LocalDate.class), rs.getString("venue_name"), rs.getString("venue_area"),
					rs.getString("status"), rs.getBoolean("registration_open"), rs.getBoolean("featured"),
					"/e/" + rs.getString("public_slug"), discs, rs.getInt("groups_count"), rs.getBoolean("has_stream"));
		}).list();
	}

	/** The whole event. {@code role} null for the board, which shows no viewer and no links. */
	private EventViews.Detail build(EventRow row, UUID viewerId, String role) {
		var eventId = row.id();
		var info = info(eventId);
		var groups = groups(eventId);
		var linked = new HashSet<UUID>();
		var people = jdbc.sql("""
				SELECT id, display_name, group_id, user_id, source, fee_paid_via, fee_paid_at, guest_phone, shirt_size, meal_note, jersey_number
				FROM event_people
				WHERE event_id = :event ORDER BY lower(display_name), created_at
				""").param("event", eventId).query((rs, n) -> {
				var userId = (UUID) rs.getObject("user_id");
				if (userId != null) {
					linked.add(userId);
				}
				var paidAt = rs.getObject("fee_paid_at", java.time.OffsetDateTime.class);
				return new EventViews.Person((UUID) rs.getObject("id"), rs.getString("display_name"), (UUID) rs.getObject("group_id"),
						userId, null, rs.getString("source"), rs.getString("fee_paid_via"), paidAt == null ? null : paidAt.toInstant(),
						rs.getString("guest_phone"), rs.getString("shirt_size"), rs.getString("meal_note"), rs.getString("jersey_number"));
			}).list();

		var coordinatorRows = jdbc.sql("""
				SELECT c.game_id, c.user_id FROM event_game_coordinators c JOIN event_games g ON g.id = c.game_id
				WHERE g.event_id = :event ORDER BY c.created_at
				""").param("event", eventId).query((rs, n) -> new UUID[] { (UUID) rs.getObject(1), (UUID) rs.getObject(2) }).list();
		coordinatorRows.forEach(r -> linked.add(r[1]));
		var accounts = users.findAll(linked);
		people = people.stream().map(p -> p.userId() == null || !accounts.containsKey(p.userId()) ? p
				: new EventViews.Person(p.id(), p.name(), p.groupId(), p.userId(), accounts.get(p.userId()).avatar(), p.source(), p.feePaidVia(),
						p.feePaidAt(), p.guestPhone(), p.shirtSize(), p.mealNote(), p.jerseyNumber())).toList();

		var coordinators = new HashMap<UUID, List<EventViews.Coordinator>>();
		var mine = new ArrayList<UUID>();
		for (var r : coordinatorRows) {
			var account = accounts.get(r[1]);
			coordinators.computeIfAbsent(r[0], k -> new ArrayList<>()).add(new EventViews.Coordinator(r[1],
					account == null ? "Former member" : account.name(), account == null ? null : account.avatar()));
			if (r[1].equals(viewerId) && viewerId != null) {
				mine.add(r[0]);
			}
		}

		var entryPeople = new HashMap<UUID, List<UUID>>();
		jdbc.sql("""
				SELECT ep.entry_id, ep.person_id FROM event_entry_people ep JOIN event_games g ON g.id = ep.game_id
				JOIN event_people p ON p.id = ep.person_id
				WHERE g.event_id = :event ORDER BY lower(p.display_name)
				""").param("event", eventId).query((rs, n) -> new UUID[] { (UUID) rs.getObject(1), (UUID) rs.getObject(2) }).list()
			.forEach(r -> entryPeople.computeIfAbsent(r[0], k -> new ArrayList<>()).add(r[1]));
		var entries = new HashMap<UUID, List<EventViews.Entry>>();
		jdbc.sql("""
				SELECT e.id, e.game_id, e.name, e.group_id, e.seed, e.status, e.pool FROM event_entries e JOIN event_games g ON g.id = e.game_id
				WHERE g.event_id = :event ORDER BY e.seed
				""").param("event", eventId).query((rs, n) -> {
				var id = (UUID) rs.getObject("id");
				entries.computeIfAbsent((UUID) rs.getObject("game_id"), k -> new ArrayList<>()).add(new EventViews.Entry(id,
						rs.getString("name"), (UUID) rs.getObject("group_id"), entryPeople.getOrDefault(id, List.of()), rs.getInt("seed"),
						rs.getString("status"), shortOrNull(rs, "pool")));
				return id;
			}).list();
		var interest = new HashMap<UUID, List<UUID>>();
		jdbc.sql("""
				SELECT i.game_id, i.person_id FROM event_game_interest i JOIN event_games g ON g.id = i.game_id
				WHERE g.event_id = :event ORDER BY i.created_at
				""").param("event", eventId).query((rs, n) -> new UUID[] { (UUID) rs.getObject(1), (UUID) rs.getObject(2) }).list()
			.forEach(r -> interest.computeIfAbsent(r[0], k -> new ArrayList<>()).add(r[1]));

		var admin = "admin".equals(role);
		var activeScorers = admin ? new HashSet<>(jdbc.sql("""
				SELECT s.game_id FROM event_game_scorers s JOIN event_games g ON g.id = s.game_id
				WHERE g.event_id = :event AND s.revoked_at IS NULL
				""").param("event", eventId).query(UUID.class).list()) : java.util.Set.<UUID>of();

		var games = jdbc.sql("SELECT * FROM event_games WHERE event_id = :event ORDER BY position").param("event", eventId)
			.query((rs, n) -> {
				var id = (UUID) rs.getObject("id");
				return new EventViews.Game(id, rs.getString("discipline"), rs.getString("name"), rs.getString("category"),
						rs.getString("entry_kind"), (Integer) rs.getObject("team_size"), rs.getString("format"), rs.getString("scoring"),
						shortOrNull(rs, "best_of"), rs.getBoolean("draws_allowed"), rs.getBoolean("third_place"),
						shortOrNull(rs, "heat_size"), shortOrNull(rs, "advance_per_heat"), shortOrNull(rs, "pool_size"),
						shortOrNull(rs, "advance_per_pool"), rs.getString("location"),
						instant(rs, "starts_at"), shortOrNull(rs, "match_minutes"), locations(rs.getArray("locations")),
						rs.getString("status"), rs.getInt("position"),
						coordinators.getOrDefault(id, List.of()), entries.getOrDefault(id, List.of()), interest.getOrDefault(id, List.of()),
						List.of(), List.of(), null, null, List.of(), admin && activeScorers.contains(id) ? Boolean.TRUE : null,
						rs.getBoolean("plate"), null, rs.getString("stream_url"));
			}).list();

		var play = standings.load(eventId);
		var played = games.stream().map(g -> standings.withPlay(g, play)).toList();
		var table = standings.groupTable(groups, info.placingPoints(), played);

		var represents = role == null ? List.<UUID>of() : access.represented(eventId, viewerId);
		var links = admin ? links(eventId) : null;
		var viewer = role == null ? null
				: new EventViews.Viewer(role, access.personOf(eventId, viewerId), List.copyOf(mine), represents.isEmpty() ? null : represents);
		// The board shows names only: no accounts, no faces. Who has paid is the admins' and each person's
		// own; a rep sees their own group's.
		var ownPerson = viewer == null ? null : viewer.personId();
		var shownPeople = role == null ? List.<EventViews.Person>of()
				: admin ? people
						: people.stream().map(p -> (p.id().equals(ownPerson) || represents.contains(p.groupId()) ? p : p.withoutFee()).withoutPhone()).toList();
		// A group's fee and reps are the admins' and its own reps' business.
		var fullGroups = admin || !represents.isEmpty() ? groupsInFull(eventId) : List.<EventViews.Group>of();
		var shownGroups = admin ? fullGroups
				: groups.stream().map(g -> represents.contains(g.id())
						? fullGroups.stream().filter(f -> f.id().equals(g.id())).findFirst().orElse(g) : g).toList();
		return new EventViews.Detail(info, brand(row), viewer, shownGroups, shownPeople, played, table, links, announcements(eventId, 20),
				sponsors(eventId));
	}

	/** The admins' links: to join, to the board, and each group's rep link. */
	private EventViews.Links links(UUID eventId) {
		var reps = jdbc.sql("SELECT id, rep_code FROM event_groups WHERE event_id = :event ORDER BY position, name").param("event", eventId)
			.query((rs, n) -> new EventViews.RepLink((UUID) rs.getObject(1), "/events/rep?code=" + rs.getString(2))).list();
		return jdbc.sql("SELECT join_code, board_token FROM events WHERE id = :id").param("id", eventId)
			.query((rs, n) -> new EventViews.Links("/events/join?code=" + rs.getString(1), "/events/board/" + rs.getString(2), reps))
			.single();
	}

	/** The groups with whether each paid its fee, and its reps. */
	List<EventViews.Group> groupsInFull(UUID eventId) {
		var repRows = jdbc.sql("""
				SELECT r.group_id, r.user_id FROM event_group_reps r JOIN event_groups g ON g.id = r.group_id
				WHERE g.event_id = :event ORDER BY r.added_at
				""").param("event", eventId).query((rs, n) -> new UUID[] { (UUID) rs.getObject(1), (UUID) rs.getObject(2) }).list();
		var accounts = users.findAll(repRows.stream().map(r -> r[1]).collect(java.util.stream.Collectors.toSet()));
		var reps = new HashMap<UUID, List<EventViews.Rep>>();
		for (var r : repRows) {
			var account = accounts.get(r[1]);
			reps.computeIfAbsent(r[0], k -> new ArrayList<>()).add(new EventViews.Rep(r[1], account == null ? "Former member" : account.name(),
					account == null ? null : account.avatar()));
		}
		return jdbc.sql("""
				SELECT id, name, colour, position, fee_paid_via, fee_paid_at FROM event_groups WHERE event_id = :event ORDER BY position, name
				""").param("event", eventId).query((rs, n) -> {
				var id = (UUID) rs.getObject("id");
				var paidAt = rs.getObject("fee_paid_at", OffsetDateTime.class);
				return new EventViews.Group(id, rs.getString("name"), rs.getString("colour"), rs.getInt("position"), rs.getString("fee_paid_via"),
						paidAt == null ? null : paidAt.toInstant(), reps.getOrDefault(id, List.of()));
			}).list();
	}

	/** The event's sponsors, the headline sponsor first. */
	List<EventViews.Sponsor> sponsors(UUID eventId) {
		return jdbc.sql("""
				SELECT id, name, headline, logo_version, logo IS NOT NULL AS has_logo, website_url, tagline FROM event_sponsors
				WHERE event_id = :event ORDER BY headline DESC, position, created_at
				""").param("event", eventId).query((rs, n) -> {
				var id = (UUID) rs.getObject("id");
				return new EventViews.Sponsor(id, rs.getString("name"), rs.getBoolean("headline"),
						rs.getBoolean("has_logo") ? "/events/sponsors/%s/logo?v=%d".formatted(id, rs.getInt("logo_version")) : null,
						rs.getString("website_url"), rs.getString("tagline"));
			}).list();
	}

	EventViews.Info info(UUID eventId) {
		return jdbc.sql("SELECT * FROM events WHERE id = :id").param("id", eventId).query((rs, n) -> new EventViews.Info(
				(UUID) rs.getObject("id"), (UUID) rs.getObject("organisation_id"), rs.getString("name"),
				rs.getObject("starts_on", java.time.LocalDate.class), rs.getObject("ends_on", java.time.LocalDate.class),
				rs.getString("timezone"), rs.getString("country").strip(), venue(rs), rs.getString("status"),
				rs.getBoolean("registration_open"), points(rs.getArray("placing_points")), instant(rs, "created_at"),
				rs.getObject("entry_fee", Long.class), com.playchale.api.market.Market.get(rs.getString("country").strip()).currency(),
				rs.getString("public_slug") == null ? null : "/e/" + rs.getString("public_slug"), rs.getObject("group_fee", Long.class),
				rs.getBoolean("hide_standings"), rs.getBoolean("mask_public_names"), rs.getBoolean("listed_in_directory"),
				rs.getBoolean("featured"), rs.getString("stream_url")))
			.optional().orElseThrow(() -> BusinessException.notFound(EventAccess.GONE));
	}

	/** The latest announcements, newest first, with who posted each (their name as it is now). */
	List<EventViews.Announcement> announcements(UUID eventId, int limit) {
		var rows = jdbc.sql("""
				SELECT id, body, posted_at, posted_by FROM event_announcements WHERE event_id = :event ORDER BY posted_at DESC LIMIT :limit
				""").param("event", eventId).param("limit", limit)
			.query((rs, n) -> new Object[] { rs.getObject(1), rs.getString(2), rs.getObject(3, java.time.OffsetDateTime.class).toInstant(),
					rs.getObject(4) })
			.list();
		var people = users.findAll(rows.stream().map(r -> (UUID) r[3]).filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet()));
		return rows.stream().map(r -> {
			var poster = r[3] == null ? null : people.get((UUID) r[3]);
			return new EventViews.Announcement((UUID) r[0], (String) r[1], (Instant) r[2], poster == null ? null : poster.name());
		}).toList();
	}

	List<EventViews.Group> groups(UUID eventId) {
		return jdbc.sql("SELECT id, name, colour, position FROM event_groups WHERE event_id = :event ORDER BY position, name")
			.param("event", eventId)
			.query((rs, n) -> new EventViews.Group((UUID) rs.getObject(1), rs.getString(2), rs.getString(3), rs.getInt(4))).list();
	}

	EventViews.Brand brand(EventRow event) {
		var brand = organisations.brand(event.organisationId());
		return brand == null ? null : new EventViews.Brand(brand.id(), brand.name(), brand.primaryColour(), brand.logoUrl());
	}

	/**
	 * Finished events someone took part in with their account (joined with the link, or claimed the
	 * name they were added under): for their profile, so public. Every game they played, and their
	 * place in it.
	 */
	@Transactional(readOnly = true)
	List<EventViews.Result> resultsOf(UUID userId) {
		var taking = jdbc.sql("""
				SELECT p.id AS person, p.event_id FROM event_people p JOIN events e ON e.id = p.event_id
				WHERE p.user_id = :user AND e.status = 'finished'
				ORDER BY e.starts_on DESC
				""").param("user", userId).query((rs, n) -> new UUID[] { (UUID) rs.getObject(1), (UUID) rs.getObject(2) }).list();
		var results = new ArrayList<EventViews.Result>();
		for (var row : taking) {
			var personId = row[0];
			// Built as the board sees it: every game and its places, without anyone's account details.
			var detail = build(access.event(row[1]), null, null);
			var groupId = jdbc.sql("SELECT group_id FROM event_people WHERE id = :id").param("id", personId)
				.query((rs, n) -> (UUID) rs.getObject(1)).list().stream().filter(java.util.Objects::nonNull).findFirst().orElse(null);
			var group = groupId == null ? null : detail.groups().stream().filter(g -> g.id().equals(groupId)).findFirst().orElse(null);
			Integer groupPlace = null;
			if (group != null) {
				for (int i = 0; i < detail.table().size(); i++) {
					if (detail.table().get(i).groupId().equals(group.id()) && detail.table().get(i).points() > 0) {
						groupPlace = i + 1;
					}
				}
			}
			var games = new ArrayList<EventViews.GamePlace>();
			for (var game : detail.games()) {
				var entry = game.entries().stream().filter(e -> "entered".equals(e.status()) && e.personIds().contains(personId)).findFirst();
				if (entry.isEmpty()) {
					continue;
				}
				var at = game.places().indexOf(entry.get().id());
				games.add(new EventViews.GamePlace(game.name(), game.category(), game.discipline(), at < 0 ? null : at + 1));
			}
			var info = detail.event();
			results.add(new EventViews.Result(info.id(), info.name(), detail.organisation() == null ? null : detail.organisation().name(),
					info.startsOn(), info.endsOn(), group, groupPlace, games));
		}
		return results;
	}

	/** Events in a workspace, newest first. For anyone with a seat in it. */
	@Transactional(readOnly = true)
	List<EventViews.Summary> inWorkspace(UUID organisationId, UUID viewerId) {
		var seat = organisations.roleOf(organisationId, viewerId)
			.orElseThrow(() -> BusinessException.notFound("That organisation doesn’t exist any more."));
		var role = "official".equals(seat) ? "staff" : "admin";
		return summaries("e.organisation_id = :scope", organisationId, role);
	}

	/**
	 * The events the signed-in player has a part in: through their workspace, a game they coordinate,
	 * or taking part themselves. Their role is worked out per event.
	 */
	@Transactional(readOnly = true)
	List<EventViews.Summary> mine(UUID userId) {
		return jdbc.sql("""
				SELECT DISTINCT e.id, e.starts_on FROM events e
				WHERE e.organisation_id IN (SELECT organisation_id FROM organisation_memberships WHERE user_id = :user)
				   OR EXISTS (SELECT 1 FROM event_people p WHERE p.event_id = e.id AND p.user_id = :user)
				   OR EXISTS (SELECT 1 FROM event_game_coordinators c JOIN event_games g ON g.id = c.game_id
				              WHERE g.event_id = e.id AND c.user_id = :user)
				ORDER BY e.starts_on DESC LIMIT 50
				""").param("user", userId).query((rs, n) -> (UUID) rs.getObject(1)).list().stream()
			.flatMap(id -> {
				var role = access.role(access.event(id), userId);
				return summaries("e.id = :scope", id, role == null ? "player" : role).stream();
			}).toList();
	}

	private List<EventViews.Summary> summaries(String where, UUID scope, String role) {
		return jdbc.sql("""
				SELECT e.id, e.organisation_id, o.name AS organisation_name, o.primary_colour, e.name, e.starts_on, e.ends_on,
				       e.venue_name, e.status,
				       (SELECT count(*) FROM event_games g WHERE g.event_id = e.id) AS games,
				       (SELECT count(*) FROM event_people p WHERE p.event_id = e.id) AS people
				FROM events e JOIN organisations o ON o.id = e.organisation_id
				WHERE %s ORDER BY e.starts_on DESC, e.created_at DESC
				""".formatted(where)).param("scope", scope).query((rs, n) -> new EventViews.Summary((UUID) rs.getObject("id"),
				(UUID) rs.getObject("organisation_id"), rs.getString("organisation_name"), rs.getString("primary_colour"),
				rs.getString("name"), rs.getObject("starts_on", java.time.LocalDate.class), rs.getObject("ends_on", java.time.LocalDate.class),
				rs.getString("venue_name"), rs.getString("status"), rs.getInt("games"), rs.getInt("people"), role)).list();
	}

	/** What someone opening a join link sees, and what they already have there. */
	@Transactional(readOnly = true)
	EventViews.JoinPreview preview(UUID eventId, UUID userId) {
		var row = access.event(eventId);
		var info = info(eventId);
		var games = jdbc.sql("SELECT id, discipline, name, category, entry_kind, status FROM event_games WHERE event_id = :event ORDER BY position")
			.param("event", eventId).query((rs, n) -> new EventViews.JoinGame((UUID) rs.getObject(1), rs.getString(2), rs.getString(3),
					rs.getString(4), rs.getString(5), rs.getString(6))).list();
		EventViews.Mine mine = null;
		var personId = access.personOf(eventId, userId);
		if (personId != null) {
			var groupId = jdbc.sql("SELECT group_id FROM event_people WHERE id = :id").param("id", personId)
				.query((rs, n) -> (UUID) rs.getObject(1)).single();
			mine = new EventViews.Mine(personId, groupId, gamesOf(personId));
		}
		return new EventViews.JoinPreview(info.id(), info.name(), brand(row), info.startsOn(), info.endsOn(), info.venue(), info.status(),
				info.registrationOpen(), groups(eventId), games, mine, info.country());
	}

	/** A guest's place, by their person: the event as its link shows it, with their games. */
	EventViews.GuestPlace guestPlace(UUID eventId, UUID personId) {
		var row = jdbc.sql("SELECT display_name, group_id FROM event_people WHERE id = :id").param("id", personId)
			.query((rs, n) -> new Object[] { rs.getString(1), rs.getObject(2) }).single();
		var preview = preview(eventId, null);
		var mine = new EventViews.Mine(personId, (UUID) row[1], gamesOf(personId));
		var event = new EventViews.JoinPreview(preview.id(), preview.name(), preview.organisation(), preview.startsOn(), preview.endsOn(),
				preview.venue(), preview.status(), preview.registrationOpen(), preview.groups(), preview.games(), mine, preview.country());
		return new EventViews.GuestPlace(event, (String) row[0], info(eventId).publicPath());
	}

	/** The games someone is in, or has asked to be in. */
	List<UUID> gamesOf(UUID personId) {
		return jdbc.sql("""
				SELECT g.id FROM event_games g WHERE g.id IN (
				  SELECT game_id FROM event_entry_people WHERE person_id = :person
				  UNION SELECT game_id FROM event_game_interest WHERE person_id = :person)
				ORDER BY g.position
				""").param("person", personId).query(UUID.class).list();
	}

	private static EventViews.Venue venue(ResultSet rs) throws SQLException {
		var name = rs.getString("venue_name");
		var pin = pin(rs);
		return name == null ? null : new EventViews.Venue(name, rs.getString("venue_area"), rs.getString("map_url"), pin == null ? null : pin.view());
	}

	/** Where the event is on the map, as kept: an edit that leaves it alone keeps its age. */
	Pin pin(UUID eventId) {
		return jdbc.sql("SELECT latitude, longitude, place_id, pin_source, pinned_at FROM events WHERE id = :id").param("id", eventId)
			.query((rs, n) -> pin(rs)).optional().orElse(null);
	}

	private static Pin pin(ResultSet rs) throws SQLException {
		var source = rs.getString("pin_source");
		if (source == null) {
			return null;
		}
		var pinnedAt = rs.getObject("pinned_at", OffsetDateTime.class);
		return new Pin(rs.getObject("latitude", Double.class), rs.getObject("longitude", Double.class), rs.getString("place_id"), source,
				pinnedAt == null ? null : pinnedAt.toInstant());
	}

	private static List<Integer> points(Array array) throws SQLException {
		return array == null ? List.of() : Arrays.stream((Integer[]) array.getArray()).toList();
	}

	private static List<String> locations(Array array) throws SQLException {
		return array == null ? null : List.of((String[]) array.getArray());
	}

	private static Integer shortOrNull(ResultSet rs, String column) throws SQLException {
		var value = rs.getObject(column);
		return value == null ? null : ((Number) value).intValue();
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		var value = rs.getTimestamp(column);
		return value == null ? null : value.toInstant();
	}

	static Map<UUID, String> namesOf(JdbcClient jdbc, List<UUID> personIds) {
		var names = new HashMap<UUID, String>();
		if (!personIds.isEmpty()) {
			jdbc.sql("SELECT id, display_name FROM event_people WHERE id IN (:ids)").param("ids", personIds)
				.query((rs, n) -> names.put((UUID) rs.getObject(1), rs.getString(2))).list();
		}
		return names;
	}

}
