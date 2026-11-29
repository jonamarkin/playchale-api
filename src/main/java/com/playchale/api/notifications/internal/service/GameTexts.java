package com.playchale.api.notifications.internal.service;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import com.playchale.api.games.api.GameEvents;
import com.playchale.api.integration.sms.SmsSender;
import com.playchale.api.shared.config.PlaychaleProperties;
import com.playchale.api.users.api.UserDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Urgent texts for games that are called off or moved (time or place): one plain SMS (≤ 160 chars)
 * to every Ghanaian number in the game — including guests, who have no account or push channel and
 * would otherwise turn up to an empty pitch.
 *
 * <p>Cost-only edits are never texted. Members who turned off Texts in their settings are skipped;
 * guest hosts and guests are always texted because SMS is the only way they hear. Runs off the
 * request thread after commit on {@link PushQueue}; {@code PLAYCHALE_REMINDERS=false} stops it.
 */
@Component
class GameTexts {

	private static final Logger log = LoggerFactory.getLogger(GameTexts.class);

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH);

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mma", Locale.ENGLISH);

	private final UserDirectory users;

	private final TextSettings texts;

	private final ObjectProvider<SmsSender> sms;

	private final PlaychaleProperties properties;

	private final PushQueue queue;

	private final boolean enabled;

	GameTexts(UserDirectory users, TextSettings texts, ObjectProvider<SmsSender> sms, PlaychaleProperties properties, PushQueue queue,
			@Value("${playchale.reminders:true}") boolean enabled) {
		this.users = users;
		this.texts = texts;
		this.sms = sms;
		this.properties = properties;
		this.queue = queue;
		this.enabled = enabled;
	}

	@TransactionalEventListener(fallbackExecution = true)
	void on(GameEvents.GameCalledOff e) {
		sendLater(e.game(), e.playerIds(), e.guestPhones(), cancelledText(e.game(), properties.webApp()));
	}

	@TransactionalEventListener(fallbackExecution = true)
	void on(GameEvents.GameTakenDown e) {
		sendLater(e.game(), e.peopleIds(), e.guestPhones(), cancelledText(e.game(), properties.webApp()));
	}

	@TransactionalEventListener(fallbackExecution = true)
	void on(GameEvents.GameChanged e) {
		if (!e.time() && !e.place()) {
			return;
		}
		sendLater(e.game(), e.playerIds(), e.guestPhones(), movedText(e.game(), properties.webApp()));
	}

	@TransactionalEventListener(fallbackExecution = true)
	void on(GameEvents.GameMoved e) {
		sendLater(e.game(), e.playerIds(), e.guestPhones(), movedText(e.game(), properties.webApp()));
	}

	private void sendLater(GameEvents.GameInfo game, List<UUID> userIds, List<String> guestPhones, String message) {
		if (!enabled || sms.getIfAvailable() == null) {
			return;
		}
		queue.submit(() -> deliver(game.gameId(), userIds, guestPhones, message));
	}

	void deliver(UUID gameId, List<UUID> userIds, List<String> guestPhones, String message) {
		var sender = sms.getIfAvailable();
		if (!enabled || sender == null) {
			return;
		}
		var numbers = collectNumbers(userIds, guestPhones);
		for (var phone : numbers) {
			try {
				sender.send(phone, message);
			}
			catch (RuntimeException failed) {
				log.warn("Couldn’t text urgent update for game {}: {}", gameId, failed.toString());
			}
		}
	}

	private Set<String> collectNumbers(List<UUID> userIds, List<String> guestPhones) {
		var numbers = new LinkedHashSet<String>();
		if (userIds != null && !userIds.isEmpty()) {
			var people = users.findAll(userIds);
			for (var id : userIds) {
				var person = people.get(id);
				if (person == null) {
					continue;
				}
				if (Boolean.TRUE.equals(person.guestHost())) {
					add(numbers, person.guestPhone());
				}
				else if (texts.remindsByText(id)) {
					add(numbers, person.phone());
				}
			}
		}
		if (guestPhones != null) {
			guestPhones.forEach(phone -> add(numbers, phone));
		}
		return numbers;
	}

	private static void add(Set<String> numbers, String phone) {
		if (TextSettings.texted(phone)) {
			numbers.add(phone);
		}
	}

	/** "PlayChale: Saturday 5s (Sat 6:00pm) at Legon Park is off. Details: playchale.com/games/…", one SMS. */
	static String cancelledText(GameEvents.GameInfo game, String webApp) {
		var when = when(game);
		var link = SmsText.link(webApp + "/games/" + game.gameId());
		return SmsText.fit("PlayChale: %s (" + when + ") at %s is off. Details: " + link, game.title(), game.venueName());
	}

	/** "PlayChale: Saturday 5s moved to Sat 7:00pm at Legon Park. Details: playchale.com/games/…", one SMS. */
	static String movedText(GameEvents.GameInfo game, String webApp) {
		var when = when(game);
		var link = SmsText.link(webApp + "/games/" + game.gameId());
		return SmsText.fit("PlayChale: %s moved to " + when + " at %s. Details: " + link, game.title(), game.venueName());
	}

	private static String when(GameEvents.GameInfo game) {
		var at = game.startsAt().atZone(ZoneId.of(game.timezone()));
		return DAY.format(at) + " " + TIME.format(at).toLowerCase(Locale.ENGLISH);
	}

}
