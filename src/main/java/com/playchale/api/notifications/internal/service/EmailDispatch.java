package com.playchale.api.notifications.internal.service;

import java.net.URI;
import java.util.Map;
import java.util.Set;

import com.playchale.api.integration.email.BulkEmailProperties;
import com.playchale.api.integration.email.Email;
import com.playchale.api.integration.email.EmailLayout;
import com.playchale.api.integration.email.EmailSender;
import com.playchale.api.shared.config.PlaychaleProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Sends a service email once a notification is committed, unless the player has muted that category
 * in their email settings or has no deliverable address. Runs off the request thread on
 * {@link PushQueue}, so an email outage never holds up or rolls back the action that triggered it.
 *
 * <p>Chat messages ({@code game-message}) stay in-app and push only; weekend discovery nudges
 * ({@code nearby}) already send their own marketing email when opted in.
 */
@Component
class EmailDispatch {

	private static final Logger log = LoggerFactory.getLogger("email");

	/** Kinds that stay in-app / push (or have their own mailout) rather than sending a transactional email. */
	private static final Set<String> SKIPPED = Set.of("game-message", "nearby");

	private final EmailService email;

	private final ObjectProvider<EmailSender> sender;

	private final PlaychaleProperties properties;

	private final PushQueue queue;

	EmailDispatch(EmailService email, ObjectProvider<EmailSender> sender, PlaychaleProperties properties, PushQueue queue) {
		this.email = email;
		this.sender = sender;
		this.properties = properties;
		this.queue = queue;
	}

	@TransactionalEventListener(fallbackExecution = true)
	void on(NotificationSaved saved) {
		if (!shouldEmail(saved.kind()) || sender.getIfAvailable() == null) {
			return;
		}
		queue.submit(() -> deliver(saved));
	}

	void deliver(NotificationSaved saved) {
		var post = sender.getIfAvailable();
		if (post == null || !shouldEmail(saved.kind())) {
			return;
		}
		var address = email.addressFor(saved.userId(), saved.kind());
		if (!BulkEmailProperties.deliverable(address)) {
			return;
		}
		try {
			post.send(message(address, saved));
		}
		catch (RuntimeException failed) {
			log.warn("Couldn’t email notification {} ({}) to user {}: {}", saved.id(), saved.kind(), saved.userId(), failed.toString());
		}
	}

	static boolean shouldEmail(String kind) {
		return kind != null && !SKIPPED.contains(kind);
	}

	Email message(String address, NotificationSaved saved) {
		var webApp = properties.webApp().replaceAll("/+$", "");
		var link = saved.link() == null || saved.link().isBlank() ? "/me/notifications" : saved.link();
		var actionUrl = link.startsWith("http://") || link.startsWith("https://") ? link : webApp + (link.startsWith("/") ? link : "/" + link);
		var title = saved.title() == null ? "Update on PlayChale" : saved.title();
		var body = saved.body() == null ? "" : saved.body();
		var label = labelFor(saved.kind());
		var subject = title.startsWith("PlayChale") ? title : "PlayChale: " + title;
		var host = URI.create(webApp).getHost();
		var footer = "You get this because you’re part of it on PlayChale. Manage your email settings at " + host + "/me/notifications.";
		var html = EmailLayout.render(webApp, "notification", subject, body.isBlank() ? title : body, footer, Map.of(
			"label", label,
			"heading", title,
			"body", body,
			"action", actionFor(saved.kind()),
			"actionUrl", actionUrl));
		var text = "%s%s\n\nOpen on PlayChale: %s\n\n%s".formatted(title, body.isBlank() ? "" : "\n\n" + body, actionUrl, footer);
		return new Email(address, subject, text, html);
	}

	private static String labelFor(String kind) {
		if ("event".equals(kind)) {
			return "Events";
		}
		var category = EmailCategories.of(kind);
		if (category == null) {
			return "PlayChale";
		}
		return switch (category) {
			case "games" -> "Games";
			case "payments" -> "Payments";
			case "results" -> "Results";
			case "teams" -> "Teams";
			case "bookings" -> "Venue bookings";
			case "competitions" -> "Competitions";
			default -> "PlayChale";
		};
	}

	private static String actionFor(String kind) {
		return switch (kind) {
			case "payment-reminder" -> "Pay your share";
			case "game-invite" -> "View invite";
			case "event" -> "Open event";
			case "booking", "venue-review" -> "Manage venue";
			default -> "Open on PlayChale";
		};
	}

}
