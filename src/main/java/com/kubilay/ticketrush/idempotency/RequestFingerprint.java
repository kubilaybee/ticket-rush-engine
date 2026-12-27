package com.kubilay.ticketrush.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.TreeMap;

import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * SHA-256 of the user and the request body in canonical JSON: keys are sorted and equal amounts such
 * as 100 and 100.00 match.
 */
final class RequestFingerprint {

	/**
	 * Separate from the application's mapper, because changing that one must not change the hashes of
	 * stored keys.
	 */
	private static final ObjectMapper CANONICAL_MAPPER = JsonMapper.builder()
		.enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
		.enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
		.enable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
		.build();

	private RequestFingerprint() {
	}

	static String of(String userId, Object body) {
		TreeMap<String, Object> request = new TreeMap<>();
		request.put("userId", userId);
		request.put("body", CANONICAL_MAPPER.valueToTree(body));
		return sha256(CANONICAL_MAPPER.writeValueAsString(request));
	}

	private static String sha256(String value) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

}
