package com.playchale.api.users.internal.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import com.playchale.api.shared.error.BusinessException;
import com.playchale.api.users.api.UserSummary;
import com.playchale.api.users.internal.domain.User;
import com.playchale.api.users.internal.repository.UserRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A player's own photo: put up from the app (already squared and shrunk on the phone), taken down,
 * and served. The bytes live in user_photos, read only when the photo is shown; the player's
 * avatar points at them with the version in the address, so a new photo is never cached over.
 */
@Service
public class PlayerPhotoService {

	private final UserRepository users;

	private final JdbcClient jdbc;

	private final Clock clock;

	PlayerPhotoService(UserRepository users, JdbcClient jdbc, Clock clock) {
		this.users = users;
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/**
	 * profiles.setPhoto. {@code base} is the API's own address as the player reached it (behind the
	 * proxy, its public one), so the website and the app both load the photo from here.
	 */
	@Transactional
	public UserSummary set(UUID userId, byte[] image, String contentType, String base) {
		var user = load(userId);
		var type = User.checkPhoto(image, contentType);
		var version = clock.instant();
		jdbc.sql("""
				INSERT INTO user_photos (user_id, image, content_type, version) VALUES (:id, :image, :type, :version)
				ON CONFLICT (user_id) DO UPDATE SET image = excluded.image, content_type = excluded.content_type, version = excluded.version
				""")
			.param("id", userId).param("image", image).param("type", type).param("version", version.atOffset(ZoneOffset.UTC))
			.update();
		user.wearPhoto("%s/users/%s/photo?v=%d".formatted(base.replaceAll("/+$", ""), userId, version.toEpochMilli()));
		return UserDirectoryService.summary(users.saveAndFlush(user));
	}

	/** profiles.removePhoto: back to their face. Also clears a photo that came from elsewhere. */
	@Transactional
	public UserSummary remove(UUID userId) {
		var user = load(userId);
		forget(userId);
		user.dropPhoto();
		return UserDirectoryService.summary(users.saveAndFlush(user));
	}

	/** The photo goes with the account. */
	@Transactional
	public void forget(UUID userId) {
		jdbc.sql("DELETE FROM user_photos WHERE user_id = :id").param("id", userId).update();
	}

	/** The photo itself, for showing: public, as their face and name are on their profile. */
	@Transactional(readOnly = true)
	public Optional<Photo> photo(UUID userId) {
		return jdbc.sql("SELECT image, content_type, version FROM user_photos WHERE user_id = :id").param("id", userId)
			.query((rs, n) -> new Photo(rs.getBytes(1), rs.getString(2), rs.getTimestamp(3).toInstant()))
			.optional();
	}

	/** A photo as it's served: the bytes, what they are, and when they last changed. */
	public record Photo(byte[] image, String contentType, Instant version) {
	}

	private User load(UUID userId) {
		return users.findById(userId).orElseThrow(() -> BusinessException.unauthenticated("Please sign in to continue."));
	}

}
