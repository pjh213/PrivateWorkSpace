package com.pjh213.privateworkspace.global;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ApiExceptionHandlerTests {

	private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new TestController())
			.setControllerAdvice(new ApiExceptionHandler()).build();

	@Test
	void wrapsSuccessfulData() throws Exception {
		mvc.perform(post("/test").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"PC\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.data.name").value("PC"))
				.andExpect(jsonPath("$.error").doesNotExist());
	}

	@Test
	void rejectsInvalidInputAndMalformedJson() throws Exception {
		for (String body : new String[]{"{\"name\":\" \"}", "{"}) {
			mvc.perform(post("/test").contentType(MediaType.APPLICATION_JSON).content(body))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.success").value(false))
					.andExpect(jsonPath("$.error").value("BAD_REQUEST"));
		}
	}

	@Test
	void preservesAllowedMethods() throws Exception {
		mvc.perform(get("/test"))
				.andExpect(status().isMethodNotAllowed())
				.andExpect(header().string("Allow", "POST"))
				.andExpect(jsonPath("$.error").value("METHOD_NOT_ALLOWED"));
	}

	@Test
	void hidesInternalErrorDetails() throws Exception {
		mvc.perform(get("/failure"))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.error").value("INTERNAL_SERVER_ERROR"))
				.andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private detail"))));
	}

	record Input(@NotBlank String name) {}

	@RestController
	static class TestController {

		@PostMapping("/test")
		ApiResponse<Input> echo(@Valid @RequestBody Input input) {
			return ApiResponse.ok(input);
		}

		@GetMapping("/failure")
		void fail() {
			throw new IllegalStateException("private detail");
		}
	}
}
