package com.playchale.api.events.web;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.playchale.api.events.internal.domain.GameSettings;
import com.playchale.api.events.internal.domain.ResultRules;
import com.playchale.api.events.internal.service.EventGameService;
import com.playchale.api.events.internal.service.EventGuestService;
import com.playchale.api.events.internal.service.EventPlayService;
import com.playchale.api.events.internal.service.EventScorerService;
import com.playchale.api.events.internal.service.EventService;
import com.playchale.api.events.internal.service.EventSponsorService;
import com.playchale.api.events.internal.service.EventViews;
import com.playchale.api.shared.error.BusinessException;
import com.playchale.api.shared.security.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Events: a games day in a workspace, its groups, people and games. Every change answers with the
 * whole event, as {@link EventViews.Detail}.
 */
@RestController
class EventController {

	private final EventService events;

	private final EventGameService games;

	private final EventPlayService play;

	private final EventSponsorService sponsors;

	private final EventGuestService guests;

	private final EventScorerService scorers;

	EventController(EventService events, EventGameService games, EventPlayService play, EventSponsorService sponsors, EventGuestService guests,
			EventScorerService scorers) {
		this.events = events;
		this.games = games;
		this.play = play;
		this.sponsors = sponsors;
		this.guests = guests;
		this.scorers = scorers;
	}

	record ScorerLinkRequest(String label) {
	}

	record ScorerVerifyRequest(String pin) {
	}

	record PlacingsRequest(List<EventPlayService.Placing> placings) {
	}

	record PeopleRequest(List<EventService.PersonInput> people) {
	}

	record PublicPageRequest(Boolean on) {
	}

	record DirectoryRequest(Boolean listed) {
	}

	record JoinRequest(UUID groupId, List<UUID> gameIds) {
	}

	record CoordinatorsRequest(List<UUID> userIds) {
	}

	/* The event */

	@GetMapping("/organisations/{organisationId}/events")
	List<EventViews.Summary> inWorkspace(CurrentUser me, @PathVariable UUID organisationId) {
		return events.inWorkspace(organisationId, me.id());
	}

	@PostMapping("/organisations/{organisationId}/events")
	@ResponseStatus(HttpStatus.CREATED)
	EventViews.Detail create(CurrentUser me, @PathVariable UUID organisationId, @RequestBody EventService.EventInput request) {
		return events.create(organisationId, request, me.id());
	}

	/** A first event with its workspace: {"workspace": {"name", "colour"?}, "event": {…}}. */
	record EventWithWorkspace(EventService.WorkspaceInput workspace, EventService.EventInput event) {
	}

	@PostMapping("/events")
	@ResponseStatus(HttpStatus.CREATED)
	EventViews.Detail createWithWorkspace(CurrentUser me, @RequestBody EventWithWorkspace request) {
		if (request.event() == null) {
			throw BusinessException.invalid("Give the event a name and a day.");
		}
		return events.createWithWorkspace(request.workspace(), request.event(), me.id());
	}

	@GetMapping("/me/events")
	List<EventViews.Summary> mine(CurrentUser me) {
		return events.mine(me.id());
	}

	@GetMapping("/events/{id}")
	EventViews.Detail get(CurrentUser me, @PathVariable UUID id) {
		return events.get(id, me.id());
	}

	@PatchMapping("/events/{id}")
	EventViews.Detail update(CurrentUser me, @PathVariable UUID id, @RequestBody EventService.EventInput request) {
		return events.update(id, request, me.id());
	}

	@PostMapping("/events/{id}/copy")
	@ResponseStatus(HttpStatus.CREATED)
	EventViews.Detail copy(CurrentUser me, @PathVariable UUID id, @RequestBody EventService.CopyInput request) {
		return events.copy(id, request, me.id());
	}

	@PostMapping("/events/{id}/cancel")
	EventViews.Detail cancel(CurrentUser me, @PathVariable UUID id) {
		return events.cancel(id, me.id());
	}

	@PostMapping("/events/{id}/join-link")
	EventViews.Detail newJoinLink(CurrentUser me, @PathVariable UUID id) {
		return events.newJoinLink(id, me.id());
	}

	@PostMapping("/events/{id}/board-link")
	EventViews.Detail newBoardLink(CurrentUser me, @PathVariable UUID id) {
		return events.newBoardLink(id, me.id());
	}

	/* Groups */

	@PostMapping("/events/{id}/groups")
	EventViews.Detail addGroup(CurrentUser me, @PathVariable UUID id, @RequestBody EventService.GroupInput request) {
		return events.addGroup(id, request, me.id());
	}

	@PatchMapping("/events/{id}/groups/{groupId}")
	EventViews.Detail updateGroup(CurrentUser me, @PathVariable UUID id, @PathVariable UUID groupId,
			@RequestBody EventService.GroupInput request) {
		return events.updateGroup(id, groupId, request, me.id());
	}

	@DeleteMapping("/events/{id}/groups/{groupId}")
	EventViews.Detail removeGroup(CurrentUser me, @PathVariable UUID id, @PathVariable UUID groupId) {
		return events.removeGroup(id, groupId, me.id());
	}

	/** {"via": "cash" | "momo" | "bank"} marks the group's fee paid; {"via": null} takes that back. */
	@PutMapping("/events/{id}/groups/{groupId}/fee")
	EventViews.Detail markGroupFee(CurrentUser me, @PathVariable UUID id, @PathVariable UUID groupId, @RequestBody FeeRequest request) {
		return events.markGroupFee(id, groupId, request.via(), me.id());
	}

	/* Reps: someone from a group registers its people */

	@PostMapping("/events/{id}/groups/{groupId}/rep-link")
	EventViews.Detail newRepLink(CurrentUser me, @PathVariable UUID id, @PathVariable UUID groupId) {
		return events.newRepLink(id, groupId, me.id());
	}

	@DeleteMapping("/events/{id}/groups/{groupId}/reps/{repId}")
	EventViews.Detail removeRep(CurrentUser me, @PathVariable UUID id, @PathVariable UUID groupId, @PathVariable UUID repId) {
		return events.removeRep(id, groupId, repId, me.id());
	}

	/** Open without signing in: the page says what the link is for, then asks them to sign in. */
	@GetMapping("/events/reps/{code}")
	EventViews.RepPreview repPreview(Optional<CurrentUser> me, @PathVariable String code) {
		return events.repPreview(code, me.map(CurrentUser::id).orElse(null));
	}

	@PostMapping("/events/reps/{code}")
	EventViews.Detail becomeRep(CurrentUser me, @PathVariable String code) {
		return events.becomeRep(code, me.id());
	}

	/** Accountless MyTeam workspace for a group's revocable rep link. */
	@GetMapping("/events/reps/{code}/workspace")
	EventViews.RepWorkspace repWorkspace(@PathVariable String code) {
		return events.repWorkspace(code);
	}

	@PostMapping("/events/reps/{code}/people")
	EventViews.RepWorkspace repAddPeople(@PathVariable String code, @RequestBody PeopleRequest request) {
		return events.repAddPeople(code, request.people());
	}

	@PatchMapping("/events/reps/{code}/people/{personId}")
	EventViews.RepWorkspace repUpdatePerson(@PathVariable String code, @PathVariable UUID personId,
			@RequestBody EventService.PersonInput request) {
		return events.repUpdatePerson(code, personId, request);
	}

	@DeleteMapping("/events/reps/{code}/people/{personId}")
	EventViews.RepWorkspace repRemovePerson(@PathVariable String code, @PathVariable UUID personId) {
		return events.repRemovePerson(code, personId);
	}

	@PostMapping("/events/reps/{code}/games/{gameId}/entries")
	EventViews.RepWorkspace repAddEntry(@PathVariable String code, @PathVariable UUID gameId,
			@RequestBody EventGameService.EntryInput request) {
		return games.repAddEntry(code, gameId, request);
	}

	@DeleteMapping("/events/reps/{code}/games/{gameId}/entries/{entryId}")
	EventViews.RepWorkspace repRemoveEntry(@PathVariable String code, @PathVariable UUID gameId, @PathVariable UUID entryId) {
		return games.repRemoveEntry(code, gameId, entryId);
	}

	/* Sponsors */

	@PostMapping("/events/{id}/sponsors")
	EventViews.Detail addSponsor(CurrentUser me, @PathVariable UUID id, @RequestBody EventSponsorService.SponsorInput request) {
		return sponsors.add(id, request, me.id());
	}

	@PatchMapping("/events/{id}/sponsors/{sponsorId}")
	EventViews.Detail updateSponsor(CurrentUser me, @PathVariable UUID id, @PathVariable UUID sponsorId,
			@RequestBody EventSponsorService.SponsorInput request) {
		return sponsors.update(id, sponsorId, request, me.id());
	}

	@DeleteMapping("/events/{id}/sponsors/{sponsorId}")
	EventViews.Detail removeSponsor(CurrentUser me, @PathVariable UUID id, @PathVariable UUID sponsorId) {
		return sponsors.remove(id, sponsorId, me.id());
	}

	@PutMapping(value = "/events/{id}/sponsors/{sponsorId}/logo", consumes = { "image/png", "image/jpeg", "image/webp" })
	EventViews.Detail sponsorLogo(CurrentUser me, @PathVariable UUID id, @PathVariable UUID sponsorId,
			@RequestHeader(HttpHeaders.CONTENT_TYPE) String contentType, @RequestBody byte[] image) {
		return sponsors.logo(id, sponsorId, image, contentType, me.id());
	}

	/** A sponsor's logo, for the public page and the board: no sign-in. Its address changes with it, so it's cached for good. */
	@GetMapping("/events/sponsors/{sponsorId}/logo")
	ResponseEntity<byte[]> sponsorLogo(@PathVariable UUID sponsorId) {
		var logo = sponsors.logo(sponsorId);
		return ResponseEntity.ok().contentType(MediaType.parseMediaType(logo.contentType()))
			.header(HttpHeaders.CACHE_CONTROL, "public, max-age=31536000, immutable").body(logo.bytes());
	}

	/* People */

	@PostMapping("/events/{id}/people")
	EventViews.Detail addPeople(CurrentUser me, @PathVariable UUID id, @RequestBody PeopleRequest request) {
		return events.addPeople(id, request.people(), me.id());
	}

	@PatchMapping("/events/{id}/people/{personId}")
	EventViews.Detail updatePerson(CurrentUser me, @PathVariable UUID id, @PathVariable UUID personId,
			@RequestBody EventService.PersonInput request) {
		return events.updatePerson(id, personId, request, me.id());
	}

	@DeleteMapping("/events/{id}/people/{personId}")
	EventViews.Detail removePerson(CurrentUser me, @PathVariable UUID id, @PathVariable UUID personId) {
		return events.removePerson(id, personId, me.id());
	}

	/* Announcements and the entry fee */

	record AnnouncementRequest(String body) {
	}

	record FeeRequest(String via) {
	}

	@PostMapping("/events/{id}/announcements")
	EventViews.Detail announce(CurrentUser me, @PathVariable UUID id, @RequestBody AnnouncementRequest request) {
		return events.announce(id, request.body(), me.id());
	}

	@DeleteMapping("/events/{id}/announcements/{announcementId}")
	EventViews.Detail removeAnnouncement(CurrentUser me, @PathVariable UUID id, @PathVariable UUID announcementId) {
		return events.removeAnnouncement(id, announcementId, me.id());
	}

	/** {"via": "cash" | "momo"} marks it paid; {"via": null} takes that back. */
	@PutMapping("/events/{id}/people/{personId}/fee")
	EventViews.Detail markFee(CurrentUser me, @PathVariable UUID id, @PathVariable UUID personId, @RequestBody FeeRequest request) {
		return events.markFee(id, personId, request.via(), me.id());
	}

	/* Claim links: someone added by name attaches their account */

	@PostMapping("/events/{id}/people/{personId}/claim-link")
	EventViews.ClaimLink claimLink(CurrentUser me, @PathVariable UUID id, @PathVariable UUID personId) {
		return events.claimLink(id, personId, me.id());
	}

	/** Open without signing in: the page says what the link is for, then asks them to sign in. */
	@GetMapping("/events/claims/{token}")
	EventViews.ClaimPreview claimPreview(Optional<CurrentUser> me, @PathVariable String token) {
		return events.claimPreview(token, me.map(CurrentUser::id).orElse(null));
	}

	@PostMapping("/events/claims/{token}")
	EventViews.Detail claim(CurrentUser me, @PathVariable String token) {
		return events.claim(token, me.id());
	}

	/** A player's finished events and their places, for their profile: public, like the rest of it. */
	@GetMapping("/users/{userId}/event-results")
	List<EventViews.Result> results(@PathVariable UUID userId) {
		return events.resultsOf(userId);
	}

	/* Joining with the link, and the signed-in player's own games */

	/** Open without signing in: someone without an account can sign up as a guest. */
	@GetMapping("/events/join/{code}")
	EventViews.JoinPreview preview(Optional<CurrentUser> me, @PathVariable String code) {
		return events.preview(code, me.map(CurrentUser::id).orElse(null));
	}

	record GuestJoinRequest(String name, String phone, UUID groupId, List<UUID> gameIds) {
	}

	/** Signing up without an account: their name, number, group and games. The token comes back once. */
	@PostMapping("/events/join/{code}/guests")
	@ResponseStatus(HttpStatus.CREATED)
	EventViews.GuestJoined joinAsGuest(Optional<CurrentUser> me, @PathVariable String code, @RequestBody GuestJoinRequest request,
			HttpServletRequest http) {
		if (me.isPresent()) {
			throw BusinessException.conflict("You’re signed in, so join as yourself.");
		}
		return guests.join(code, request.name(), request.phone(), request.groupId(), request.gameIds(), http.getRemoteAddr());
	}

	/** A guest's place, by the token their phone keeps: their games, to change while sign-ups are open, or leave. */
	@GetMapping("/events/guest-places/{token}")
	EventViews.GuestPlace guestPlace(@PathVariable String token) {
		return guests.place(token);
	}

	@PutMapping("/events/guest-places/{token}")
	EventViews.GuestPlace changeGuestPlace(@PathVariable String token, @RequestBody JoinRequest request) {
		return guests.change(token, request.groupId(), request.gameIds());
	}

	@DeleteMapping("/events/guest-places/{token}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void leaveAsGuest(@PathVariable String token) {
		guests.leave(token);
	}

	/** Signed in on the phone that signed up as a guest: the place becomes the account's. */
	@PostMapping("/events/guest-places/{token}/claim")
	EventViews.Detail claimGuestPlace(CurrentUser me, @PathVariable String token) {
		return guests.claim(token, me.id());
	}

	@PostMapping("/events/join/{code}")
	EventViews.Detail join(CurrentUser me, @PathVariable String code, @RequestBody JoinRequest request) {
		return events.join(code, request.groupId(), request.gameIds(), me.id());
	}

	@PutMapping("/events/{id}/games/{gameId}/me")
	EventViews.Detail enter(CurrentUser me, @PathVariable UUID id, @PathVariable UUID gameId) {
		return events.enter(id, gameId, me.id());
	}

	@DeleteMapping("/events/{id}/games/{gameId}/me")
	EventViews.Detail leave(CurrentUser me, @PathVariable UUID id, @PathVariable UUID gameId) {
		return events.leave(id, gameId, me.id());
	}

	/* Games */

	@PostMapping("/events/{id}/games")
	EventViews.Detail addGame(CurrentUser me, @PathVariable UUID id, @RequestBody GameSettings.Asked request) {
		return games.add(id, request, me.id());
	}

	@PatchMapping("/events/{id}/games/{gameId}")
	EventViews.Detail updateGame(CurrentUser me, @PathVariable UUID id, @PathVariable UUID gameId,
			@RequestBody GameSettings.Asked request) {
		return games.update(id, gameId, request, me.id());
	}

	@DeleteMapping("/events/{id}/games/{gameId}")
	EventViews.Detail removeGame(CurrentUser me, @PathVariable UUID id, @PathVariable UUID gameId) {
		return games.remove(id, gameId, me.id());
	}

	@PutMapping("/events/{id}/games/{gameId}/coordinators")
	EventViews.Detail coordinators(CurrentUser me, @PathVariable UUID id, @PathVariable UUID gameId,
			@RequestBody CoordinatorsRequest request) {
		return games.coordinators(id, gameId, request.userIds(), me.id());
	}

	/* Court scorers: accountless magic link + 6-digit PIN per game */

	@PostMapping("/events/{id}/games/{gameId}/scorer-link")
	EventViews.ScorerLink issueScorerLink(CurrentUser me, @PathVariable UUID id, @PathVariable UUID gameId,
			@RequestBody(required = false) ScorerLinkRequest request) {
		return scorers.issue(id, gameId, request == null ? null : request.label(), me.id());
	}

	@DeleteMapping("/events/{id}/games/{gameId}/scorer-link")
	EventViews.Detail revokeScorerLink(CurrentUser me, @PathVariable UUID id, @PathVariable UUID gameId) {
		return scorers.revoke(id, gameId, me.id());
	}

	@GetMapping("/events/score/{token}")
	EventViews.ScorerPreview scorerPreview(@PathVariable String token) {
		return scorers.preview(token);
	}

	@PostMapping("/events/score/{token}/verify")
	EventViews.ScorerWorkspace scorerVerify(@PathVariable String token, @RequestBody ScorerVerifyRequest request, HttpServletRequest http) {
		return scorers.verify(token, request == null ? null : request.pin(), http.getRemoteAddr());
	}

	@PutMapping("/events/score/{token}/matches/{matchId}/result")
	EventViews.ScorerWorkspace scorerRecordMatch(@PathVariable String token, @PathVariable UUID matchId,
			@RequestHeader("X-Scorer-Pin") String pin, @RequestBody ResultRules.Asked request, HttpServletRequest http) {
		return scorers.recordMatch(token, pin, matchId, request, http.getRemoteAddr());
	}

	@DeleteMapping("/events/score/{token}/matches/{matchId}/result")
	EventViews.ScorerWorkspace scorerClearMatch(@PathVariable String token, @PathVariable UUID matchId,
			@RequestHeader("X-Scorer-Pin") String pin, HttpServletRequest http) {
		return scorers.clearMatch(token, pin, matchId, http.getRemoteAddr());
	}

	@PutMapping("/events/score/{token}/matches/{matchId}/slot")
	EventViews.ScorerWorkspace scorerMoveMatch(@PathVariable String token, @PathVariable UUID matchId,
			@RequestHeader("X-Scorer-Pin") String pin, @RequestBody EventPlayService.Slot request, HttpServletRequest http) {
		return scorers.moveMatch(token, pin, matchId, request, http.getRemoteAddr());
	}

	@PutMapping("/events/score/{token}/heats/{heatId}/placings")
	EventViews.ScorerWorkspace scorerRecordHeat(@PathVariable String token, @PathVariable UUID heatId,
			@RequestHeader("X-Scorer-Pin") String pin, @RequestBody PlacingsRequest request, HttpServletRequest http) {
		return scorers.recordHeat(token, pin, heatId, request.placings(), http.getRemoteAddr());
	}

	@DeleteMapping("/events/score/{token}/heats/{heatId}/placings")
	EventViews.ScorerWorkspace scorerClearHeat(@PathVariable String token, @PathVariable UUID heatId,
			@RequestHeader("X-Scorer-Pin") String pin, HttpServletRequest http) {
		return scorers.clearHeat(token, pin, heatId, http.getRemoteAddr());
	}

	/* Playing */

	@PostMapping("/events/{id}/games/{gameId}/draw")
	EventViews.Detail draw(CurrentUser me, @PathVariable UUID id, @PathVariable UUID gameId) {
		return play.draw(id, gameId, me.id());
	}

	@DeleteMapping("/events/{id}/games/{gameId}/draw")
	EventViews.Detail undraw(CurrentUser me, @PathVariable UUID id, @PathVariable UUID gameId) {
		return play.undraw(id, gameId, me.id());
	}

	@PutMapping("/events/{id}/games/{gameId}/plan")
	EventViews.Detail plan(CurrentUser me, @PathVariable UUID id, @PathVariable UUID gameId, @RequestBody EventPlayService.Plan request) {
		return play.plan(id, gameId, request, me.id());
	}

	@PutMapping("/events/{id}/matches/{matchId}/slot")
	EventViews.Detail moveMatch(CurrentUser me, @PathVariable UUID id, @PathVariable UUID matchId, @RequestBody EventPlayService.Slot request) {
		return play.moveMatch(id, matchId, request, me.id());
	}

	@PutMapping("/events/{id}/heats/{heatId}/slot")
	EventViews.Detail moveHeat(CurrentUser me, @PathVariable UUID id, @PathVariable UUID heatId, @RequestBody EventPlayService.Slot request) {
		return play.moveHeat(id, heatId, request, me.id());
	}

	@PutMapping("/events/{id}/matches/{matchId}/result")
	EventViews.Detail recordMatch(CurrentUser me, @PathVariable UUID id, @PathVariable UUID matchId, @RequestBody ResultRules.Asked request) {
		return play.recordMatch(id, matchId, request, me.id());
	}

	@DeleteMapping("/events/{id}/matches/{matchId}/result")
	EventViews.Detail clearMatch(CurrentUser me, @PathVariable UUID id, @PathVariable UUID matchId) {
		return play.clearMatch(id, matchId, me.id());
	}

	@PutMapping("/events/{id}/heats/{heatId}/placings")
	EventViews.Detail recordHeat(CurrentUser me, @PathVariable UUID id, @PathVariable UUID heatId, @RequestBody PlacingsRequest request) {
		return play.recordHeat(id, heatId, request.placings(), me.id());
	}

	@DeleteMapping("/events/{id}/heats/{heatId}/placings")
	EventViews.Detail clearHeat(CurrentUser me, @PathVariable UUID id, @PathVariable UUID heatId) {
		return play.clearHeat(id, heatId, me.id());
	}

	@PostMapping("/events/{id}/finish")
	EventViews.Detail finish(CurrentUser me, @PathVariable UUID id) {
		return play.finish(id, me.id());
	}

	@PostMapping("/events/{id}/reopen")
	EventViews.Detail reopen(CurrentUser me, @PathVariable UUID id) {
		return play.reopen(id, me.id());
	}

	/** Opt-in public directory of upcoming & live Games Days (/public/events). */
	@GetMapping("/public/events")
	List<EventViews.DirectoryEntry> directory(
			@org.springframework.web.bind.annotation.RequestParam(required = false) String area,
			@org.springframework.web.bind.annotation.RequestParam(required = false) String discipline,
			@org.springframework.web.bind.annotation.RequestParam(required = false) String when,
			@org.springframework.web.bind.annotation.RequestParam(required = false) Boolean registrationOpen,
			@org.springframework.web.bind.annotation.RequestParam(required = false) String q) {
		return events.directory(area, discipline, when, registrationOpen, q);
	}

	/** An event's public page: open to anyone with the link, while its admins keep it on. */
	@GetMapping("/public/events/{slug}")
	EventViews.Detail publicView(@PathVariable String slug, HttpServletRequest http) {
		var detail = events.publicView(slug);
		if (!isBot(http)) {
			sponsors.recordView(detail.event().id(), "public_page");
		}
		return detail;
	}

	@PostMapping("/public/events/{slug}/sponsors/{sponsorId}/click")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void sponsorClick(@PathVariable String slug, @PathVariable UUID sponsorId, HttpServletRequest http) {
		if (!isBot(http)) {
			sponsors.recordSponsorClick(slug, sponsorId);
		}
	}

	@PutMapping("/events/{id}/public-page")
	EventViews.Detail publicPage(CurrentUser me, @PathVariable UUID id, @RequestBody PublicPageRequest request) {
		return events.publicPage(id, Boolean.TRUE.equals(request.on()), me.id());
	}

	@PutMapping("/events/{id}/directory")
	EventViews.Detail setDirectory(CurrentUser me, @PathVariable UUID id, @RequestBody DirectoryRequest request) {
		return events.setDirectory(id, Boolean.TRUE.equals(request.listed()), me.id());
	}

	@GetMapping("/events/{id}/reach")
	EventViews.ReachReport reach(CurrentUser me, @PathVariable UUID id) {
		return sponsors.reach(id, me.id());
	}

	@GetMapping("/boards/{token}")
	EventViews.Board board(@PathVariable String token, HttpServletRequest http) {
		var board = play.board(token);
		if (!isBot(http) && board.publicPath() != null) {
			// Board view counted silently via public slug lookup if public page is enabled
			var slug = board.publicPath().startsWith("/e/") ? board.publicPath().substring(3) : null;
			if (slug != null) {
				try {
					sponsors.recordView(events.publicView(slug).event().id(), "board");
				}
				catch (RuntimeException ignored) {
				}
			}
		}
		return board;
	}

	private static boolean isBot(HttpServletRequest http) {
		var ua = http == null ? null : http.getHeader(HttpHeaders.USER_AGENT);
		if (ua == null) {
			return false;
		}
		var lower = ua.toLowerCase(java.util.Locale.ROOT);
		return lower.contains("bot") || lower.contains("spider") || lower.contains("crawl") || lower.contains("headless");
	}

		/* Entries */

	@PostMapping("/events/{id}/games/{gameId}/entries")
	EventViews.Detail addEntry(CurrentUser me, @PathVariable UUID id, @PathVariable UUID gameId,
			@RequestBody EventGameService.EntryInput request) {
		return games.addEntry(id, gameId, request, me.id());
	}

	@PostMapping("/events/{id}/games/{gameId}/entries/by-group")
	EventViews.Detail teamPerGroup(CurrentUser me, @PathVariable UUID id, @PathVariable UUID gameId) {
		return games.teamPerGroup(id, gameId, me.id());
	}

	@PatchMapping("/events/{id}/games/{gameId}/entries/{entryId}")
	EventViews.Detail updateEntry(CurrentUser me, @PathVariable UUID id, @PathVariable UUID gameId, @PathVariable UUID entryId,
			@RequestBody EventGameService.EntryInput request) {
		return games.updateEntry(id, gameId, entryId, request, me.id());
	}

	@DeleteMapping("/events/{id}/games/{gameId}/entries/{entryId}")
	EventViews.Detail removeEntry(CurrentUser me, @PathVariable UUID id, @PathVariable UUID gameId, @PathVariable UUID entryId) {
		return games.removeEntry(id, gameId, entryId, me.id());
	}

}
