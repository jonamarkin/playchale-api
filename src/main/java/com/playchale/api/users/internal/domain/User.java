package com.playchale.api.users.internal.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import com.playchale.api.catalog.api.RoleOption;
import com.playchale.api.catalog.api.SportCatalog;
import com.playchale.api.market.Market;
import com.playchale.api.shared.error.BusinessException;
import com.playchale.api.shared.persistence.AuditableEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

/** A player. Registered the first time a phone number signs in, then filled in by onboarding. */
@Entity
@Table(name = "users")
public class User extends AuditableEntity {

	/** Colours behind a new player's initials until they add a photo. Same palette as the web app. */
	public static final List<String> TINTS = List.of("#b7d3c9", "#a9c4f2", "#f2d4a9", "#d9b8e8", "#f5c9b3", "#c9a1d8", "#e8e8e4");

	/** A navii face's seed, as the web app makes them (utils/faces.ts). */
	private static final Pattern FACE_SEED = Pattern.compile("^[A-Za-z0-9_-]{1,40}$");

	/** Lower-case letters, digits and _, 3 to 20 of them. The web app's handle field allows the same. */
	private static final Pattern HANDLE = Pattern.compile("^[a-z0-9_]{3,20}$");

	/** Deliberately loose: something@something.something. The provider's receipt is the real test. */
	private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

	/** UUID version 7 starts with a timestamp, so new rows land at the end of the index. */
	@Id
	@UuidGenerator(style = UuidGenerator.Style.VERSION_7)
	private UUID id;

	/** E.164, e.g. +233241234567. How they sign in if they signed up by phone; null if by email. Never changes. */
	private String phone;

	/**
	 * The email they sign in with, if they signed up by email: proven by a code and never changed from
	 * the profile. Not the same as {@link #email}, which is only where receipts go.
	 */
	private String signInEmail;

	/** ISO 3166-1 alpha-2 of the market they signed up in, e.g. GH. The column is char(2). */
	@JdbcTypeCode(SqlTypes.CHAR)
	@Column(length = 2)
	private String country;

	private String name = "";

	/** Public profile slug. Empty until onboarding picks one. */
	private String handle = "";

	private String tint;

	private String avatarUrl;

	/** The face they picked with Shuffle; null for the one from their id. See {@link #pickFace}. */
	private String avatarSeed;

	/** Their main place: the first of {@link #areas}, kept for anything that reads one. */
	private String area;

	/** Where they usually play, main one first, up to three. A Postgres text[] column. */
	@JdbcTypeCode(SqlTypes.ARRAY)
	private List<String> areas = new ArrayList<>();

	/** A Postgres text[] column, read and written whole. */
	@JdbcTypeCode(SqlTypes.ARRAY)
	private List<String> sports = new ArrayList<>();

	/**
	 * Positions (or events) per sport, from the sport catalogue. Replaced whole on every change, so
	 * Hibernate rewrites the player's rows rather than patching them.
	 */
	@ElementCollection
	@CollectionTable(name = "player_roles", joinColumns = @JoinColumn(name = "user_id"))
	private List<PlayerRole> roles = new ArrayList<>();

	/** Where money reaches them (E.164). Never used to charge them. */
	private String payoutPhone;

	private boolean onboarded;

	/** Set when they deleted their account; everything personal is gone by then. */
	private Instant deletedAt;

	/** Where payment receipts go. Asked for the first time they pay. */
	private String email;

	/** Their Google account's ID, once they've signed in with Google. */
	private String googleSub;

	/**
	 * A guest host: made to host a game without signing up, so it signs in nowhere (its device's
	 * session and a manage key are its way in). It stops being one the moment it can sign in.
	 */
	private boolean guest;

	/** A guest host's number as they typed it (E.164), unchecked: whoever signs in with it gets this account. */
	private String guestPhone;

	/** The Terms they agreed to ({@link com.playchale.api.users.api.Terms#CURRENT} at the time), and when. */
	private String termsVersion;

	private Instant termsAcceptedAt;

	protected User() {
	}

	/** A brand-new player, on their first sign-in by phone. */
	public User(String phone, String country, String tint) {
		this.phone = phone;
		this.country = country;
		this.tint = tint;
	}

	/** Someone hosting a game without an account: their name, and the number they gave. They agreed to the Terms. */
	public static User guestHost(String name, String phone, String country, String tint, String termsVersion, Instant now) {
		var user = new User(null, country, tint);
		user.rename(name);
		user.guest = true;
		user.guestPhone = phone;
		user.acceptTerms(termsVersion, now);
		return user;
	}

	/**
	 * A guest host who can sign in now (a phone, email or Google account was just set on them): an
	 * ordinary account from here, still with their name and games, and not yet set up (no username).
	 */
	public void stopBeingGuest() {
		guest = false;
		guestPhone = null;
	}

	/** A brand-new player, on their first sign-in by email. Receipts go to the same address to start with. */
	public static User signedUpByEmail(String email, String country, String tint) {
		var user = new User(null, country, tint);
		user.signInEmail = email;
		user.email = email;
		return user;
	}

	/** The name other players see. */
	public void rename(String name) {
		var trimmed = name.strip();
		if (trimmed.isEmpty()) {
			throw BusinessException.invalid("Tell us your name.");
		}
		if (trimmed.length() > 60) {
			throw BusinessException.invalid("Keep your name under 60 characters.");
		}
		this.name = trimmed;
	}

	/**
	 * The public @handle, stored lower-case. Whether someone else has it is the service's check,
	 * since that needs the other players.
	 */
	public void changeHandle(String handle) {
		var normalised = normaliseHandle(handle);
		if (!HANDLE.matcher(normalised).matches()) {
			throw BusinessException.invalid("Use 3 to 20 characters: letters, numbers or _.");
		}
		this.handle = normalised;
	}

	/** Where they usually play, e.g. "East Legon". Blank clears it. */
	public void moveTo(String area) {
		var place = optional(area, 80, "Keep the area under 80 characters.");
		moveTo(place == null ? List.of() : List.of(place));
	}

	/** Up to three places they play, main one first. Blanks are dropped, and the same place twice is kept once. */
	public void moveTo(List<String> places) {
		var kept = new ArrayList<String>();
		for (var place : places) {
			var clean = optional(place == null ? null : place.replaceAll("\\s+", " "), 80, "Keep each place under 80 characters.");
			if (clean != null && kept.stream().noneMatch(k -> k.equalsIgnoreCase(clean))) {
				kept.add(clean);
			}
		}
		if (kept.size() > 3) {
			throw BusinessException.invalid("Pick up to 3 places.");
		}
		this.areas = kept;
		this.area = kept.isEmpty() ? null : kept.getFirst();
	}

	/** Only sports PlayChale supports, each once, in the order picked. */
	public void playSports(List<String> sports) {
		if (sports.stream().anyMatch(sport -> sport == null || !SportCatalog.exists(sport))) {
			throw BusinessException.invalid("Pick sports from the list.");
		}
		this.sports = new ArrayList<>(sports.stream().distinct().toList());
		// Positions only make sense for sports they still play.
		roles.removeIf(role -> !this.sports.contains(role.sport()));
	}

	/**
	 * Their positions (or events), per sport, replacing all of them: a sport left out has none
	 * afterwards. Each sport's list comes from the catalogue: only
	 * its own choices, no more than its maximum, the first being the main one. Every message is built
	 * from the catalogue, so a new sport (athletics, with events) needs nothing here.
	 */
	public void playRoles(Map<String, List<String>> bySport) {
		var next = new ArrayList<PlayerRole>();
		for (var entry : bySport.entrySet()) {
			var sport = SportCatalog.find(entry.getKey()).orElseThrow(() -> BusinessException.invalid("Pick sports from the list."));
			var picked = entry.getValue() == null ? List.<String>of() : entry.getValue().stream().distinct().toList();
			if (picked.isEmpty()) {
				continue;
			}
			if (!sports.contains(sport.id())) {
				throw BusinessException.invalid("Add %s to your sports first.".formatted(sport.label()));
			}
			var options = sport.roles();
			if (options == null) {
				throw BusinessException.invalid("%s doesn’t have positions to pick.".formatted(sport.label()));
			}
			if (picked.stream().anyMatch(id -> id == null || options.find(id).isEmpty())) {
				throw BusinessException.invalid("Pick %s from the list.".formatted(options.plural()));
			}
			if (picked.size() > options.max()) {
				throw BusinessException.invalid("Pick up to %d %s for %s.".formatted(options.max(), options.plural(), sport.label()));
			}
			var exclusive = picked.stream().map(id -> options.find(id).orElseThrow()).filter(RoleOption::exclusive).findFirst();
			if (exclusive.isPresent() && picked.size() > 1) {
				throw BusinessException.invalid("%s can’t go with other %s.".formatted(exclusive.get().label(), options.plural()));
			}
			for (int rank = 0; rank < picked.size(); rank++) {
				next.add(new PlayerRole(sport.id(), picked.get(rank), rank));
			}
		}
		roles.clear();
		roles.addAll(next);
	}

	/** Image types a photo may be, and what each one's first bytes look like (as a team's crest). */
	private static final Map<String, byte[]> PHOTO_TYPES = Map.of(
			"image/webp", new byte[] { 'R', 'I', 'F', 'F' },
			"image/png", new byte[] { (byte) 0x89, 'P', 'N', 'G' },
			"image/jpeg", new byte[] { (byte) 0xff, (byte) 0xd8, (byte) 0xff });

	/** A photo is squared and shrunk on the phone first, so anything this big is a mistake or an attack. */
	public static final int MAX_PHOTO_BYTES = 128 * 1024;

	/**
	 * Checks a photo they're putting up: the bytes have to be an image of the type they claim, so a
	 * file renamed to .png can't be served back to someone's browser as one. Returns the type to
	 * store it as. Storing the bytes is the caller's; {@link #wearPhoto} then points at them.
	 */
	public static String checkPhoto(byte[] image, String contentType) {
		var type = contentType == null ? "" : contentType.split(";")[0].strip().toLowerCase(Locale.ROOT);
		var magic = PHOTO_TYPES.get(type);
		if (magic == null) {
			throw BusinessException.invalid("A photo has to be a PNG, JPEG or WebP image.");
		}
		if (image == null || image.length == 0) {
			throw BusinessException.invalid("That file is empty.");
		}
		if (image.length > MAX_PHOTO_BYTES) {
			throw BusinessException.invalid("That photo is too big. Pick one under %d KB.".formatted(MAX_PHOTO_BYTES / 1024));
		}
		if (image.length < magic.length || !Arrays.equals(Arrays.copyOf(image, magic.length), magic)) {
			throw BusinessException.invalid("That file isn’t the image it claims to be.");
		}
		return type;
	}

	/** Their photo, at the address it's served from (a new address each time it changes). */
	public void wearPhoto(String url) {
		this.avatarUrl = url;
	}

	/** No photo: their face, or their initials, again. */
	public void dropPhoto() {
		this.avatarUrl = null;
	}

	/** The face shown when they have no photo, picked with Shuffle. Blank goes back to the one from their id. */
	public void pickFace(String seed) {
		if (seed.isBlank()) {
			this.avatarSeed = null;
			return;
		}
		if (!FACE_SEED.matcher(seed).matches()) {
			throw BusinessException.invalid("Pick a face with Shuffle.");
		}
		this.avatarSeed = seed;
	}

	/** The country they live in: their phone numbers, and what they see first, go by it. */
	public void liveIn(String country) {
		if (!Market.exists(country)) {
			throw BusinessException.invalid("Pick your country from the list.");
		}
		this.country = country.strip().toUpperCase(Locale.ROOT);
	}

	/** The mobile money number money should reach them on. Blank clears it. */
	public void payTo(String phone) {
		if (phone.isBlank()) {
			this.payoutPhone = null;
			return;
		}
		var market = Market.get(country);
		this.payoutPhone = market.normalisePhone(phone)
			.orElseThrow(() -> BusinessException.invalid("Enter a valid %s mobile number for payouts, e.g. %s.".formatted(market.countryName(), market.phoneExample())));
	}

	/** Where payment receipts go, stored lower-case. Blank clears it. */
	public void emailTo(String email) {
		var trimmed = email.strip().toLowerCase(Locale.ROOT);
		if (trimmed.isEmpty()) {
			this.email = null;
			return;
		}
		if (trimmed.length() > 254 || !EMAIL.matcher(trimmed).matches()) {
			throw BusinessException.invalid("Enter an email address like name@example.com.");
		}
		this.email = trimmed;
	}

	/** They now sign in with this number (E.164), in place of the one they had. It was checked with a code. */
	public void signInByPhone(String e164) {
		this.phone = e164;
	}

	/** They now sign in with this address (lower-case), in place of the one they had. It was checked with a code. */
	public void signInByEmail(String address) {
		this.signInEmail = address;
	}

	/** They sign in with this Google account too (its token's "sub"). Google checked it's theirs. */
	public void signInByGoogle(String sub) {
		this.googleSub = sub;
	}

	/** They stop signing in with their phone ("phone") or email ("email"), keeping another way in. */
	public void stopSigningInBy(String method) {
		var byPhone = "phone".equals(method);
		if (googleSub == null && (byPhone ? signInEmail == null : phone == null)) {
			throw BusinessException.invalid("Keep at least one way to sign in: add another before removing this one.");
		}
		if (byPhone) {
			phone = null;
		}
		else {
			signInEmail = null;
		}
	}

	/** They agreed to the Terms and Privacy Policy dated {@code version}. */
	public void acceptTerms(String version, Instant now) {
		this.termsVersion = version;
		this.termsAcceptedAt = now;
	}

	/** Onboarding is done once they have a name and a handle, which a public profile needs. */
	public void finishOnboarding() {
		if (name.isBlank() || handle.isBlank()) {
			throw BusinessException.invalid("Add your name and a username to finish.");
		}
		this.onboarded = true;
	}

	/**
	 * Deletes the account: every personal detail goes, and the player shows as "Deleted player" in the
	 * games and leagues they were part of, so those still add up.
	 */
	public void delete(Instant now) {
		name = "Deleted player";
		handle = "";
		phone = null;
		signInEmail = null;
		googleSub = null;
		guestPhone = null;
		email = null;
		payoutPhone = null;
		avatarUrl = null;
		avatarSeed = null;
		area = null;
		areas = new ArrayList<>();
		roles.clear();
		sports = new ArrayList<>();
		tint = "#d7ded9";
		deletedAt = now;
	}

	public boolean isDeleted() {
		return deletedAt != null;
	}

	/** How a handle is compared and stored: trimmed, lower-case, without a leading @. */
	public static String normaliseHandle(String handle) {
		var trimmed = handle.strip().toLowerCase(Locale.ROOT);
		return trimmed.startsWith("@") ? trimmed.substring(1) : trimmed;
	}

	public static boolean isValidHandle(String handle) {
		return HANDLE.matcher(normaliseHandle(handle)).matches();
	}

	private static String optional(String value, int max, String tooLong) {
		var trimmed = value.strip();
		if (trimmed.length() > max) {
			throw BusinessException.invalid(tooLong);
		}
		return trimmed.isEmpty() ? null : trimmed;
	}

	public UUID getId() {
		return id;
	}

	public String getPhone() {
		return phone;
	}

	public String getCountry() {
		return country;
	}

	public String getName() {
		return name;
	}

	public String getHandle() {
		return handle;
	}

	public String getTint() {
		return tint;
	}

	public String getAvatarUrl() {
		return avatarUrl;
	}

	public String getAvatarSeed() {
		return avatarSeed;
	}

	public String getArea() {
		return area;
	}

	public List<String> getAreas() {
		return areas;
	}

	public List<String> getSports() {
		return sports;
	}

	/** Positions per sport, in the order of their sports, each list main-first. Sports without any are left out. */
	public Map<String, List<String>> getRoles() {
		var bySport = new LinkedHashMap<String, List<String>>();
		for (var sport : sports) {
			var picked = roles.stream().filter(r -> r.sport().equals(sport)).sorted(Comparator.comparingInt(PlayerRole::rank))
				.map(PlayerRole::role).toList();
			if (!picked.isEmpty()) {
				bySport.put(sport, picked);
			}
		}
		return bySport;
	}

	public String getPayoutPhone() {
		return payoutPhone;
	}

	public String getSignInEmail() {
		return signInEmail;
	}

	public String getEmail() {
		return email;
	}

	public boolean isOnboarded() {
		return onboarded;
	}

	public String getTermsVersion() {
		return termsVersion;
	}

	public boolean signsInWithGoogle() {
		return googleSub != null;
	}

	public boolean isGuest() {
		return guest;
	}

	public String getGuestPhone() {
		return guestPhone;
	}

}
