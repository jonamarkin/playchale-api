package com.playchale.api.users.web;

import java.time.Duration;
import java.util.UUID;

import com.playchale.api.shared.security.CurrentUser;
import com.playchale.api.users.api.UserSummary;
import com.playchale.api.users.internal.service.PlayerPhotoService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/** A player's own photo: put up and taken down by them, seen by anyone. */
@RestController
class PhotoController {

	private final PlayerPhotoService photos;

	PhotoController(PlayerPhotoService photos) {
		this.photos = photos;
	}

	/** profiles.setPhoto: the image itself as the body, already squared and shrunk by the app. */
	@PutMapping(value = "/me/photo", consumes = MediaType.ALL_VALUE)
	UserSummary set(CurrentUser me, @RequestBody byte[] image, @RequestHeader(HttpHeaders.CONTENT_TYPE) String contentType) {
		return photos.set(me.id(), image, contentType, ServletUriComponentsBuilder.fromCurrentContextPath().toUriString());
	}

	/** profiles.removePhoto */
	@DeleteMapping("/me/photo")
	UserSummary remove(CurrentUser me) {
		return photos.remove(me.id());
	}

	/**
	 * The photo. Public, like their profile: its URL carries the version, so it's cached for good and a
	 * new photo is a new URL.
	 */
	@GetMapping("/users/{id}/photo")
	ResponseEntity<byte[]> photo(@PathVariable UUID id) {
		return photos.photo(id)
			.map(photo -> ResponseEntity.ok()
				.contentType(MediaType.parseMediaType(photo.contentType()))
				.cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
				.eTag(String.valueOf(photo.version().toEpochMilli()))
				.body(photo.image()))
			.orElseGet(() -> ResponseEntity.notFound().build());
	}

}
