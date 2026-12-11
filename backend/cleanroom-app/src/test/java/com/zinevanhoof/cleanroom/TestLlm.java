package com.zinevanhoof.cleanroom;

import org.jspecify.annotations.Nullable;

/**
 * A real LLM for the tests that import one as a bean (ScanWithLlmTests): any OpenAI-compatible server, given by the
 * environment variable {@value #VARIABLE} (e.g. {@code http://localhost:8090/v1} for llama-server, see "LLM use" in the
 * repository's README.md). Without it those tests are skipped and every other test keeps the closed port.
 *
 * @param baseUrl with the {@code /v1}
 */
public record TestLlm(String baseUrl) {

	public static final String VARIABLE = "CLEANROOM_TEST_LLM_URL";

	public static @Nullable TestLlm fromEnvironment() {
		String url = System.getenv(VARIABLE);
		return url == null || url.isBlank() ? null : new TestLlm(url);
	}

	/** For {@code @EnabledIf}. */
	public static boolean configured() {
		return fromEnvironment() != null;
	}

}
