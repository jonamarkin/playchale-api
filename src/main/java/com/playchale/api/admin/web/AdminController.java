package com.playchale.api.admin.web;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.playchale.api.admin.internal.service.AdminDesk;
import com.playchale.api.admin.internal.service.ShareStats;
import com.playchale.api.admin.internal.service.Staff;
import com.playchale.api.shared.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The admin desk.
 *
 * <p>Every route takes the signed-in person and hands them to the service, which refuses anyone who
 * doesn't work here — the guard is in the service rather than here so that a route added later
 * cannot forget it. A request from someone who isn't staff gets "Not found", because an admin area
 * confirming its own existence is a map for anyone poking at it.
 */
@RestController
@RequestMapping("/admin")
class AdminController {

	private final AdminDesk desk;

	private final Staff staff;

	private final ShareStats share;

	AdminController(AdminDesk desk, Staff staff, ShareStats share) {
		this.desk = desk;
		this.staff = staff;
		this.share = share;
	}

	/** admin.share.game: a played game's result, for a share image. */
	@GetMapping("/share/games/{id}")
	ShareStats.Result shareGame(CurrentUser me, @PathVariable UUID id) {
		return share.result(me.id(), id);
	}

	/** admin.share.recap: the last {@code days} (7 unless said), for a share image. */
	@GetMapping("/share/recap")
	ShareStats.Recap shareRecap(CurrentUser me, @RequestParam(defaultValue = "7") int days) {
		return share.recap(me.id(), days);
	}

	/** admin.share.milestone: how many have joined and played, for a share image. */
	@GetMapping("/share/milestone")
	ShareStats.Milestone shareMilestone(CurrentUser me) {
		return share.milestone(me.id());
	}

	/** admin.share.upcoming: games anyone can still join in the next {@code days}, for a share image. */
	@GetMapping("/share/upcoming")
	List<ShareStats.Upcoming> shareUpcoming(CurrentUser me, @RequestParam(defaultValue = "7") int days) {
		return share.upcoming(me.id(), days);
	}

	/** admin.me: whether this person works here, and as what. The web app asks before showing anything. */
	@GetMapping("/me")
	Map<String, String> me(CurrentUser me) {
		return Map.of("role", staff.require(me.id()));
	}

	/** admin.people */
	@GetMapping("/people")
	List<AdminDesk.Person> people(CurrentUser me, @RequestParam(required = false) String query,
			@RequestParam(defaultValue = "25") int limit) {
		return desk.find(me.id(), query, limit);
	}

	/** admin.history */
	@GetMapping("/people/{id}/history")
	List<AdminDesk.Entry> history(CurrentUser me, @PathVariable UUID id, @RequestParam(defaultValue = "50") int limit) {
		return desk.history(me.id(), id, limit);
	}

	/** admin.export: everything held about someone, for a data request. */
	@GetMapping("/people/{id}/export")
	Map<String, Object> export(CurrentUser me, @PathVariable UUID id) {
		return desk.export(me.id(), id);
	}

	/** admin.messages */
	@GetMapping("/messages")
	List<AdminDesk.Message> messages(CurrentUser me, @RequestParam(defaultValue = "50") int limit) {
		return desk.messages(me.id(), limit);
	}

	/** admin.removeMessage */
	@DeleteMapping("/messages/{id}")
	void removeMessage(CurrentUser me, @PathVariable UUID id, @RequestBody(required = false) Map<String, String> body) {
		desk.removeMessage(me.id(), id, body == null ? null : body.get("why"));
	}

	/** admin.sms: the SMS bundle's credits, for topping it up before sign-in codes stop. */
	@GetMapping("/sms")
	AdminDesk.Sms sms(CurrentUser me) {
		return desk.sms(me.id());
	}

	/** admin.health */
	@GetMapping("/health")
	AdminDesk.Health health(CurrentUser me, @RequestParam(defaultValue = "30") int days) {
		return desk.health(me.id(), days);
	}

	/** admin.visits: pages opened and films played on the web app, counted without knowing who. */
	@GetMapping("/visits")
	AdminDesk.Visits visits(CurrentUser me, @RequestParam(defaultValue = "30") int days) {
		return desk.visits(me.id(), days);
	}

	/** admin.trends: the overview's numbers period by period, for its chart. */
	@GetMapping("/trends")
	AdminDesk.Trends trends(CurrentUser me, @RequestParam(defaultValue = "30") int days) {
		return desk.trends(me.id(), days);
	}

	/** admin.funnel: from a visit to doing something, and using PlayChale without an account. */
	@GetMapping("/funnel")
	AdminDesk.Funnel funnel(CurrentUser me, @RequestParam(defaultValue = "30") int days) {
		return desk.funnel(me.id(), days);
	}

	/** admin.events: upcoming, past or cancelled, found by name or whose they are. */
	@GetMapping("/events")
	List<AdminDesk.EventRow> events(CurrentUser me, @RequestParam(defaultValue = "upcoming") String when,
			@RequestParam(required = false) String query, @RequestParam(defaultValue = "50") int limit) {
		return desk.events(me.id(), when, query, limit);
	}

	/** admin.event: who runs it, and how its games are getting on. Looking is recorded. */
	@GetMapping("/events/{id}")
	AdminDesk.EventDetail event(CurrentUser me, @PathVariable UUID id) {
		return desk.event(me.id(), id);
	}

	record FeaturedRequest(Boolean featured) {
	}

	/** admin.event-featured: toggle Featured ("Fokus") visibility in the public event directory. */
	@PutMapping("/events/{id}/featured")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void setEventFeatured(CurrentUser me, @PathVariable UUID id, @RequestBody FeaturedRequest request) {
		desk.setEventFeatured(me.id(), id, Boolean.TRUE.equals(request.featured()));
	}

	/** admin.event-unlist: remove an event from the public directory (moderation). */
	@DeleteMapping("/events/{id}/directory")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void unlistEvent(CurrentUser me, @PathVariable UUID id) {
		desk.unlistEvent(me.id(), id);
	}

	/** admin.games: newest made, upcoming, played or called off, found by title, place or host. */
	@GetMapping("/games")
	List<AdminDesk.GameRow> games(CurrentUser me, @RequestParam(defaultValue = "new") String when,
			@RequestParam(required = false) String query, @RequestParam(defaultValue = "50") int limit) {
		return desk.games(me.id(), when, query, limit);
	}

	/** admin.venues: waiting for staff to check, live, or declined. */
	@GetMapping("/venues")
	List<AdminDesk.VenueRow> venues(CurrentUser me, @RequestParam(defaultValue = "waiting") String when,
			@RequestParam(required = false) String query, @RequestParam(defaultValue = "50") int limit) {
		return desk.venues(me.id(), when, query, limit);
	}

	/** admin.waiting: venues to check and reported things to decide on, for the desk's tabs. */
	@GetMapping("/waiting")
	AdminDesk.Waiting waiting(CurrentUser me) {
		return desk.waiting(me.id());
	}

	/** admin.reports: reported things waiting for a decision, or (decided=true) the latest decisions. */
	@GetMapping("/reports")
	List<AdminDesk.Reported> reports(CurrentUser me, @RequestParam(defaultValue = "false") boolean decided) {
		return desk.reports(me.id(), decided);
	}

	/** admin.takeDownReported: the game, message or venue comes down with the reason; its reports close. */
	@PostMapping("/reports/{type}/{id}/take-down")
	void takeDownReported(CurrentUser me, @PathVariable String type, @PathVariable UUID id, @RequestBody(required = false) Map<String, String> body) {
		desk.takeDownReported(me.id(), type, id, body == null ? null : body.get("why"));
	}

	/** admin.dismissReports: nothing wrong with it; its reports close and it stays. */
	@PostMapping("/reports/{type}/{id}/dismiss")
	void dismissReports(CurrentUser me, @PathVariable String type, @PathVariable UUID id, @RequestBody(required = false) Map<String, String> body) {
		desk.dismissReports(me.id(), type, id, body == null ? null : body.get("why"));
	}

	/** admin.approveVenue: live for players; its owner is told. */
	@PostMapping("/venues/{id}/approve")
	void approveVenue(CurrentUser me, @PathVariable UUID id) {
		desk.approveVenue(me.id(), id);
	}

	/** admin.declineVenue: hidden from players until its owner changes what the note asks. */
	@PostMapping("/venues/{id}/decline")
	void declineVenue(CurrentUser me, @PathVariable UUID id, @RequestBody(required = false) Map<String, String> body) {
		desk.declineVenue(me.id(), id, body == null ? null : body.get("why"));
	}

	/** admin.takeDownGame: calls a fake or spam game off, telling its host and players why. */
	@PostMapping("/games/{id}/take-down")
	void takeDown(CurrentUser me, @PathVariable UUID id, @RequestBody(required = false) Map<String, String> body) {
		desk.takeDown(me.id(), id, body == null ? null : body.get("why"));
	}

}
