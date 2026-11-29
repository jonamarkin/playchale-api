package com.playchale.api.notifications.internal.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.playchale.api.games.api.GameEvents;
import com.playchale.api.integration.email.Email;
import com.playchale.api.integration.email.EmailSender;
import com.playchale.api.integration.sms.SmsSender;
import com.playchale.api.shared.config.PlaychaleProperties;
import com.playchale.api.users.api.UserDirectory;
import com.playchale.api.users.api.UserSummary;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class EmailDispatchAndGameTextsTest {

	private static final PlaychaleProperties PROPS = new PlaychaleProperties(List.of("https://playchale.com"), "secret", "", true, false);

	private static final PushQueue INLINE = Runnable::run;

	@SuppressWarnings("unchecked")
	private static <T> ObjectProvider<T> providerOf(T bean) {
		ObjectProvider<T> provider = mock(ObjectProvider.class);
		when(provider.getIfAvailable()).thenReturn(bean);
		return provider;
	}

	@Test
	void emailDispatchSendsForServiceNotificationsAndRespectsMuteAndReservedDomains() {
		var emailService = mock(EmailService.class);
		var sent = new ArrayList<Email>();
		EmailSender sender = sent::add;
		var dispatch = new EmailDispatch(emailService, providerOf(sender), PROPS, INLINE);

		var user = UUID.randomUUID();
		var gameId = UUID.randomUUID();
		when(emailService.addressFor(user, "game-cancelled")).thenReturn("kwame@playchale.test");
		when(emailService.addressFor(user, "payment-reminder")).thenReturn(null);
		when(emailService.addressFor(user, "event")).thenReturn("demo@example.com");

		dispatch.on(new NotificationSaved(UUID.randomUUID(), user, "game-cancelled", "Saturday 5s is off",
			"Kwame called off the game, Sat 6:00 pm. “Pitch flooded”", "/games/" + gameId));
		// Muted category (addressFor returns null) -> skipped
		dispatch.on(new NotificationSaved(UUID.randomUUID(), user, "payment-reminder", "Pay GHS 25", "Kwame is collecting.", "/games/" + gameId));
		// Reserved @example.com address -> skipped
		dispatch.on(new NotificationSaved(UUID.randomUUID(), user, "event", "Draw is out", "First up: 9:00 am.", "/events/" + gameId));
		// Chat & nearby -> skipped
		dispatch.on(new NotificationSaved(UUID.randomUUID(), user, "game-message", "Kojo said something", "Running 5 mins late", "/games/" + gameId));
		dispatch.on(new NotificationSaved(UUID.randomUUID(), user, "nearby", "Games near you", "2 games this weekend", "/games"));

		assertThat(sent).singleElement().satisfies(mail -> {
			assertThat(mail.to()).isEqualTo("kwame@playchale.test");
			assertThat(mail.subject()).isEqualTo("PlayChale: Saturday 5s is off");
			assertThat(mail.text()).contains("Saturday 5s is off", "https://playchale.com/games/" + gameId);
			assertThat(mail.html()).contains("Games", "Saturday 5s is off", "https://playchale.com/games/" + gameId, "#0c3a3a", "#7cf0c8");
		});
	}

	@Test
	void emailDispatchEscapesHtmlInNotificationTitleAndBody() {
		var dispatch = new EmailDispatch(mock(EmailService.class), providerOf(mail -> {
		}), PROPS, INLINE);

		var mail = dispatch.message("ama@playchale.test",
			new NotificationSaved(UUID.randomUUID(), UUID.randomUUID(), "event", "<b>Final</b>", "<script>alert(1)</script>", "/events/123"));

		assertThat(mail.html()).doesNotContain("<script>").contains("&lt;script&gt;alert(1)&lt;/script&gt;");
	}

	@Test
	void gameTextsSendsUrgentSmsForCancellationsAndMovesToGhanaianNumbersAndGuests() {
		var users = mock(UserDirectory.class);
		var texts = mock(TextSettings.class);
		var sent = new ArrayList<String>();
		var lastMessage = new String[1];
		SmsSender sms = (phone, message) -> {
			sent.add(phone);
			lastMessage[0] = message;
		};
		var gameTexts = new GameTexts(users, texts, providerOf(sms), PROPS, INLINE, true);

		var kojo = UUID.randomUUID();
		var ama = UUID.randomUUID();
		var chidi = UUID.randomUUID();
		when(users.findAll(List.of(kojo, ama, chidi))).thenReturn(Map.of(
			kojo, summary(kojo, "+233244555602", false, null),
			ama, summary(ama, "+233244555603", false, null),
			chidi, summary(chidi, "+447700900123", false, null)));
		when(texts.remindsByText(kojo)).thenReturn(true);
		when(texts.remindsByText(ama)).thenReturn(false);
		when(texts.remindsByText(chidi)).thenReturn(true);

		var game = new GameEvents.GameInfo(UUID.randomUUID(), "Saturday 5s", Instant.parse("2026-10-17T18:00:00Z"), UUID.randomUUID(),
			"Legon Park", "GH", "Africa/Accra");

		// Cost-only change -> no SMS
		gameTexts.on(new GameEvents.GameChanged(game, false, false, true, 3000, List.of(kojo, ama, chidi), null, null, null,
			List.of("+233244555199")));
		assertThat(sent).isEmpty();

		// Game cancelled -> Kojo + Ghanaian guest, not Ama (opted out), not Chidi (UK)
		gameTexts.on(new GameEvents.GameCalledOff(game, List.of(kojo, ama, chidi), "Rain", null, null, null,
			List.of("+233244555199", "+447700900999")));
		assertThat(sent).containsExactlyInAnyOrder("+233244555602", "+233244555199");
		assertThat(lastMessage[0]).contains("Saturday 5s", "is off", "playchale.com/games/" + game.gameId());
		assertThat(lastMessage[0].length()).isLessThanOrEqualTo(SmsText.LENGTH);

		// Game moved -> same recipients, moved text
		sent.clear();
		gameTexts.on(new GameEvents.GameMoved(game, Instant.parse("2026-10-17T16:00:00Z"), "Pitch A", "Pitch B",
			List.of(kojo, ama, chidi), List.of("+233244555199")));
		assertThat(sent).containsExactlyInAnyOrder("+233244555602", "+233244555199");
		assertThat(lastMessage[0]).contains("Saturday 5s moved to", "Legon Park");
		assertThat(lastMessage[0].length()).isLessThanOrEqualTo(SmsText.LENGTH);
	}

	@Test
	void urgentSmsTextsFitOnePlainSmsEvenWithLongNames() {
		var game = new GameEvents.GameInfo(UUID.fromString("3f2b8c1e-6a7d-4e2f-9b1a-0c5d7e8f9a10"),
			"Kwame’s “Friday Night” 7-a-side — staff vs management, everyone welcome",
			Instant.parse("2026-10-17T18:00:00Z"), UUID.randomUUID(),
			"Accra Sports Stadium training pitch behind the main stand, Osu – Accra", "GH", "Africa/Accra");

		var off = GameTexts.cancelledText(game, "https://playchale.com");
		var moved = GameTexts.movedText(game, "https://playchale.com");

		assertThat(off).hasSizeLessThanOrEqualTo(SmsText.LENGTH).matches("[A-Za-z0-9 .,:;!?'\"()&@#%*+=/_\\-]+");
		assertThat(moved).hasSizeLessThanOrEqualTo(SmsText.LENGTH).matches("[A-Za-z0-9 .,:;!?'\"()&@#%*+=/_\\-]+");
	}

	private static UserSummary summary(UUID id, String phone, boolean guestHost, String guestPhone) {
		return new UserSummary(id, phone, "Player", null, null, null, null, null, List.of(), List.of(), Map.of(),
			Instant.parse("2026-01-01T00:00:00Z"), true, null, null, null, "GH", null, null, guestHost, guestPhone);
	}

}
