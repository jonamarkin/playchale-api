package com.playchale.api.events.web;

import com.playchale.api.TestSignIn;
import com.playchale.api.TestcontainersConfiguration;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Phase 1 CupOnline-inspired capabilities: starter games + instant public page + board publicPath,
 * accountless court-scorer link + 6-digit PIN, and accountless group rep (MyTeam) portal with
 * participant logistics fields.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class EventPhase1ApiTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ObjectMapper json;

	private Cookie admin;

	private String orgId;

	@BeforeEach
	void setUp() throws Exception {
		jdbc.sql("""
				TRUNCATE users, sign_in_codes, sessions, organisations, organisation_memberships, organisation_invitations,
				         events, notifications, audit_events CASCADE
				""").update();
		admin = TestSignIn.as(mvc, "024 455 7101");
		var workspace = ok(send(post("/organisations"), admin, """
				{"name":"Hillview Youth","slug":"hillview-youth","country":"GH","primaryColour":"#0c3a3a"}
				"""), 201);
		orgId = workspace.at("/organisation/id").asString();
	}

	@Test
	void starterGamesAndInstantPublicPageAppearOnBoard() throws Exception {
		var created = ok(send(post("/organisations/" + orgId + "/events"), admin, """
				{
				  "name": "Annual Youth Games",
				  "startsOn": "2030-08-15",
				  "groups": [{"name": "Joy"}, {"name": "Hope"}],
				  "publishPublicPage": true,
				  "games": [
				    {"discipline": "oware", "name": "Oware Singles"},
				    {"discipline": "football", "name": "5-a-side Football"}
				  ]
				}
				"""), 201);

		assertThat(created.at("/games").size()).isEqualTo(2);
		var publicPath = created.at("/event/publicPath").asString();
		assertThat(publicPath).startsWith("/e/annual-youth-games-");

		var boardToken = created.at("/links/boardUrl").asString().replace("/events/board/", "");
		var board = ok(mvc.perform(get("/boards/" + boardToken)), 200);
		assertThat(board.at("/publicPath").asString()).isEqualTo(publicPath);
	}

	@Test
	void courtScorerLinkWithPinScoresAndMovesMatchesWithoutAccount() throws Exception {
		var created = ok(send(post("/organisations/" + orgId + "/events"), admin, """
				{
				  "name": "Scorer Test Day",
				  "startsOn": "2030-08-16",
				  "groups": [{"name": "Red"}, {"name": "Blue"}],
				  "games": [{"discipline": "oware", "name": "Oware"}]
				}
				"""), 201);
		var eventId = created.at("/event/id").asString();
		var gameId = created.at("/games/0/id").asString();

		var people = ok(send(post("/events/" + eventId + "/people"), admin, """
				{"people":[{"name":"Kofi"},{"name":"Ama"}]}
				"""), 200).get("people");
		for (var p : people) {
			ok(send(post("/events/" + eventId + "/games/" + gameId + "/entries"), admin,
					"{\"personIds\":[\"%s\"]}".formatted(p.get("id").asString())), 200);
		}
		var drawn = ok(send(post("/events/" + eventId + "/games/" + gameId + "/draw"), admin, null), 200);
		var matchId = drawn.at("/games/0/matches/0/id").asString();

		// Issue scorer link + 6-digit PIN
		var issued = ok(send(post("/events/" + eventId + "/games/" + gameId + "/scorer-link"), admin, "{\"label\":\"Table 1\"}"), 200);
		var token = issued.at("/url").asString().replace("/events/score/", "");
		var pin = issued.at("/pin").asString();
		assertThat(pin).matches("\\d{6}");

		// Admin sees scorerLinkActive = true
		var detail = ok(send(get("/events/" + eventId), admin, null), 200);
		assertThat(detail.at("/games/0/scorerLinkActive").asBoolean()).isTrue();

		// Preview works unauthenticated
		var preview = ok(mvc.perform(get("/events/score/" + token)), 200);
		assertThat(preview.at("/gameName").asString()).isEqualTo("Oware");

		// Wrong PIN rejected
		var wrongPin = pin.equals("000000") ? "111111" : "000000";
		mvc.perform(post("/events/score/" + token + "/verify").contentType(MediaType.APPLICATION_JSON)
			.content("{\"pin\":\"" + wrongPin + "\"}")).andExpect(r -> assertThat(r.getResponse().getStatus()).isEqualTo(401));

		// Right PIN unlocks workspace
		var ws = ok(mvc.perform(post("/events/score/" + token + "/verify").contentType(MediaType.APPLICATION_JSON)
			.content("{\"pin\":\"" + pin + "\"}")), 200);
		assertThat(ws.at("/game/matches").size()).isEqualTo(1);

		// Move slot & record match result without any session cookie
		var moved = ok(mvc.perform(put("/events/score/" + token + "/matches/" + matchId + "/slot")
			.header("X-Scorer-Pin", pin).contentType(MediaType.APPLICATION_JSON)
			.content("{\"location\":\"Table 4\"}")), 200);
		assertThat(moved.at("/game/matches/0/location").asString()).isEqualTo("Table 4");

		var scored = ok(mvc.perform(put("/events/score/" + token + "/matches/" + matchId + "/result")
			.header("X-Scorer-Pin", pin).contentType(MediaType.APPLICATION_JSON)
			.content("{\"winner\":\"home\"}")), 200);
		assertThat(scored.at("/game/matches/0/winnerEntryId").asString()).isNotBlank();

		// Revoking stops the link immediately
		ok(send(delete("/events/" + eventId + "/games/" + gameId + "/scorer-link"), admin, null), 200);
		mvc.perform(get("/events/score/" + token)).andExpect(r -> assertThat(r.getResponse().getStatus()).isEqualTo(404));
	}

	@Test
	void accountlessGroupRepManagesSquadWithLogisticsFields() throws Exception {
		var created = ok(send(post("/organisations/" + orgId + "/events"), admin, """
				{
				  "name": "Logistics Day",
				  "startsOn": "2030-08-17",
				  "groups": [{"name": "North Branch"}],
				  "games": [{"discipline": "oware", "name": "Oware"}]
				}
				"""), 201);
		var repCode = created.at("/links/reps/0/url").asString().split("code=")[1];
		var gameId = created.at("/games/0/id").asString();

		// Open MyTeam workspace with zero sign-in
		var ws = ok(mvc.perform(get("/events/reps/" + repCode + "/workspace")), 200);
		assertThat(ws.at("/group/name").asString()).isEqualTo("North Branch");

		// Add person with shirtSize, mealNote, jerseyNumber
		var added = ok(mvc.perform(post("/events/reps/" + repCode + "/people").contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"people":[{"name":"Esi Boateng","shirtSize":"M","mealNote":"No peanuts","jerseyNumber":"10"}]}
					""")), 200);
		assertThat(added.at("/people").size()).isEqualTo(1);
		var personId = added.at("/people/0/id").asString();
		assertThat(added.at("/people/0/shirtSize").asString()).isEqualTo("M");
		assertThat(added.at("/people/0/mealNote").asString()).isEqualTo("No peanuts");
		assertThat(added.at("/people/0/jerseyNumber").asString()).isEqualTo("10");

		// Update logistics
		var updated = ok(mvc.perform(patch("/events/reps/" + repCode + "/people/" + personId).contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\":\"Esi Boateng\",\"shirtSize\":\"L\",\"mealNote\":\"Vegetarian\",\"jerseyNumber\":\"7\"}")), 200);
		assertThat(updated.at("/people/0/shirtSize").asString()).isEqualTo("L");

		// Enter person into game via rep link
		var entered = ok(mvc.perform(post("/events/reps/" + repCode + "/games/" + gameId + "/entries")
			.contentType(MediaType.APPLICATION_JSON).content("{\"personIds\":[\"" + personId + "\"]}")), 200);
		assertThat(entered.at("/games/0/entries").size()).isEqualTo(1);
		var entryId = entered.at("/games/0/entries/0/id").asString();

		// Remove entry and person
		var removedEntry = ok(mvc.perform(delete("/events/reps/" + repCode + "/games/" + gameId + "/entries/" + entryId)), 200);
		assertThat(removedEntry.at("/games/0/entries").size()).isZero();
		var removedPerson = ok(mvc.perform(delete("/events/reps/" + repCode + "/people/" + personId)), 200);
		assertThat(removedPerson.at("/people").size()).isZero();
	}

	private ResultActions send(MockHttpServletRequestBuilder request, Cookie session, String body) throws Exception {
		request.cookie(session);
		if (body != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(body);
		}
		return mvc.perform(request);
	}

	private JsonNode ok(ResultActions result, int status) throws Exception {
		var response = result.andReturn().getResponse();
		assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
		return json.readTree(response.getContentAsString());
	}

}
