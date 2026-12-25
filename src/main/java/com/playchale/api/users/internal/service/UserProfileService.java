package com.playchale.api.users.internal.service;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.playchale.api.shared.error.BusinessException;
import com.playchale.api.users.api.AccountDeleted;
import com.playchale.api.users.api.AccountHolds;
import com.playchale.api.users.api.Terms;
import com.playchale.api.users.api.UserSummary;
import com.playchale.api.users.internal.domain.User;
import com.playchale.api.users.internal.repository.UserRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** A player editing their own profile, and finishing onboarding. */
@Service
public class UserProfileService {

	private static final String HANDLE_TAKEN = "That username is taken. Try another.";

	private final UserRepository users;

	private final List<AccountHolds> holds;

	private final ApplicationEventPublisher events;

	private final Clock clock;

	private final Handles handles;

	private final PlayerPhotoService photos;

	UserProfileService(UserRepository users, List<AccountHolds> holds, ApplicationEventPublisher events, Clock clock, Handles handles,
			PlayerPhotoService photos) {
		this.users = users;
		this.holds = holds;
		this.events = events;
		this.clock = clock;
		this.handles = handles;
		this.photos = photos;
	}

	/**
	 * profiles.deleteAccount: the player's personal details go now, and every module removes what it
	 * holds about them in the same transaction. Refused while someone else depends on them (a game
	 * they're hosting, say), with what to do first.
	 */
	@Transactional
	public void deleteAccount(UUID userId) {
		var user = load(userId);
		for (var hold : holds) {
			hold.reasonToWait(userId).ifPresent(reason -> {
				throw BusinessException.conflict(reason);
			});
		}
		var deleted = new AccountDeleted(userId, user.getPhone(), user.getSignInEmail());
		user.delete(clock.instant());
		photos.forget(userId);
		users.saveAndFlush(user);
		events.publishEvent(deleted);
	}

	/** profiles.update */
	@Transactional
	public UserSummary update(UUID userId, ProfileChanges changes) {
		var user = load(userId);
		apply(user, changes);
		return save(user);
	}

	/**
	 * profiles.completeOnboarding: the same changes, agreeing to the Terms, and then they're in. Signing
	 * up asks only for a name, so with no username given (and none yet) one is made from the name.
	 */
	@Transactional
	public UserSummary completeOnboarding(UUID userId, ProfileChanges changes, String termsVersion) {
		var user = load(userId);
		if ((changes.handle() == null || changes.handle().isBlank()) && user.getHandle().isBlank()) {
			changes = changes.withHandle(handles.forName(changes.name() != null ? changes.name() : user.getName(), userId));
		}
		apply(user, changes);
		user.finishOnboarding();
		user.acceptTerms(currentTerms(termsVersion), clock.instant());
		return save(user);
	}

	/** profiles.acceptTerms: agreeing to the Terms again, after they changed. */
	@Transactional
	public UserSummary acceptTerms(UUID userId, String termsVersion) {
		var user = load(userId);
		user.acceptTerms(currentTerms(termsVersion), clock.instant());
		return save(user);
	}

	/** Only the current Terms can be agreed to: an older page open in a tab is asked to reload. */
	private static String currentTerms(String version) {
		if (version == null || version.isBlank()) {
			throw BusinessException.invalid("Agree to the Terms and Privacy Policy to continue.");
		}
		if (!Terms.CURRENT.equals(version)) {
			throw BusinessException.invalid("The Terms have changed since this page loaded. Reload it and try again.");
		}
		return version;
	}

	/**
	 * profiles.isHandleAvailable: free for this player to take. Their own handle counts as free, so
	 * saving a profile without changing it isn't refused.
	 */
	@Transactional(readOnly = true)
	public boolean isHandleAvailable(String handle, Optional<UUID> viewer) {
		if (!User.isValidHandle(handle)) {
			return false;
		}
		return users.findByHandleIgnoreCase(User.normaliseHandle(handle))
			.map(owner -> viewer.isPresent() && owner.getId().equals(viewer.get()))
			.orElse(true);
	}

	/**
	 * The handle is checked first, before anything on the player changes: Hibernate writes pending
	 * changes before running a query, and the check is a query.
	 */
	private void apply(User user, ProfileChanges changes) {
		if (changes.handle() != null) {
			var handle = User.normaliseHandle(changes.handle());
			var taken = User.isValidHandle(handle)
					&& users.findByHandleIgnoreCase(handle).filter(owner -> !owner.getId().equals(user.getId())).isPresent();
			if (taken) {
				throw BusinessException.conflict(HANDLE_TAKEN);
			}
			user.changeHandle(handle);
		}
		if (changes.name() != null) {
			user.rename(changes.name());
		}
		if (changes.areas() != null) {
			user.moveTo(changes.areas());
		}
		else if (changes.area() != null) {
			user.moveTo(changes.area());
		}
		if (changes.sports() != null) {
			user.playSports(changes.sports());
		}
		// After sports: positions are only allowed for sports they play, including ones added just now.
		if (changes.roles() != null) {
			user.playRoles(changes.roles());
		}
		// Before the payout number, which is checked against their country.
		if (changes.country() != null) {
			user.liveIn(changes.country());
		}
		if (changes.payoutPhone() != null) {
			user.payTo(changes.payoutPhone());
		}
		if (changes.email() != null) {
			user.emailTo(changes.email());
		}
		if (changes.avatarSeed() != null) {
			user.pickFace(changes.avatarSeed());
		}
	}

	/**
	 * Writes now rather than at commit, so a handle someone else claimed a moment ago (the unique
	 * index catches it) becomes a clear "taken" instead of a failed request.
	 */
	private UserSummary save(User user) {
		try {
			return UserDirectoryService.summary(users.saveAndFlush(user));
		}
		catch (DataIntegrityViolationException e) {
			throw BusinessException.conflict(HANDLE_TAKEN);
		}
	}

	private User load(UUID userId) {
		return users.findById(userId).orElseThrow(() -> BusinessException.unauthenticated("Please sign in to continue."));
	}

}
