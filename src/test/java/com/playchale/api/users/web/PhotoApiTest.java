package com.playchale.api.users.web;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import com.playchale.api.TestSignIn;
import com.playchale.api.TestcontainersConfiguration;
import com.playchale.api.users.api.Terms;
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
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A player putting up their own photo from the app, and everyone seeing it. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PhotoApiTest {

	/** A one-pixel PNG, as the app sends after squaring and shrinking a photo. */
	private static final byte[] PNG = Base64.getDecoder()
		.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ObjectMapper json;

	@BeforeEach
	void emptyTables() {
		jdbc.sql("TRUNCATE users, sign_in_codes, sessions CASCADE").update();
	}

	@Test
	void aPhotoGoesUpIsSeenByAnyoneAndComesDown() throws Exception {
		var kwame = onboarded("024 455 5123", "kwame");

		// Only something that really is the image it claims to be, and small.
		mvc.perform(put("/me/photo").contentType(MediaType.IMAGE_PNG).content(PNG)).andExpect(status().isUnauthorized());
		mvc.perform(put("/me/photo").cookie(kwame).contentType(MediaType.IMAGE_PNG).content("not an image".getBytes(StandardCharsets.UTF_8)))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.error.message").value("That file isn’t the image it claims to be."));
		mvc.perform(put("/me/photo").cookie(kwame).contentType(MediaType.APPLICATION_PDF).content(PNG))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.error.message").value("A photo has to be a PNG, JPEG or WebP image."));
		mvc.perform(put("/me/photo").cookie(kwame).contentType(MediaType.IMAGE_PNG).content(new byte[200 * 1024]))
			.andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.error.message").value("That photo is too big. Pick one under 128 KB."));

		var saved = json.readTree(mvc.perform(put("/me/photo").cookie(kwame).contentType(MediaType.IMAGE_PNG).content(PNG))
			.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		var avatar = saved.get("avatar").asString();
		var id = saved.get("id").asString();
		// A whole address, so the website (on another host) and the app both load it from the API.
		assertThat(avatar).startsWith("http://localhost/users/" + id + "/photo?v=");

		// On their public profile, and served to anyone, cached under an address that changes with it.
		mvc.perform(get("/profiles/kwame")).andExpect(jsonPath("$.user.avatar").value(avatar));
		mvc.perform(get("/users/" + id + "/photo"))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Type", MediaType.IMAGE_PNG_VALUE))
			.andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("immutable")))
			.andExpect(content().bytes(PNG));

		mvc.perform(delete("/me/photo").cookie(kwame))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.avatar").doesNotExist());
		mvc.perform(get("/users/" + id + "/photo")).andExpect(status().isNotFound());
	}

	@Test
	void thePhotoGoesWithTheAccount() throws Exception {
		var ama = onboarded("024 455 5124", "ama");
		var id = json.readTree(mvc.perform(put("/me/photo").cookie(ama).contentType(MediaType.IMAGE_PNG).content(PNG))
			.andReturn().getResponse().getContentAsString()).get("id").asString();

		mvc.perform(delete("/me").cookie(ama)).andExpect(status().isNoContent());

		mvc.perform(get("/users/" + id + "/photo")).andExpect(status().isNotFound());
	}

	private Cookie onboarded(String phone, String handle) throws Exception {
		var cookie = TestSignIn.as(mvc, phone);
		mvc.perform(post("/me/onboarding").cookie(cookie).contentType(MediaType.APPLICATION_JSON)
			.content("{\"name\":\"%s\",\"handle\":\"%s\",\"termsVersion\":\"%s\"}".formatted(handle, handle, Terms.CURRENT)))
			.andExpect(status().isOk());
		return cookie;
	}

}
