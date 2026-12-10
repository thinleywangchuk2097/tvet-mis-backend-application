package com.moesd.tvet.mis.backend.application.serviceimpl;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import com.moesd.tvet.mis.backend.application.dto.AuthenticationRequest;
import com.moesd.tvet.mis.backend.application.exception.NdiIntegrationException;
import com.moesd.tvet.mis.backend.application.model.BhutanNDIToken;
import com.moesd.tvet.mis.backend.application.repository.BhutanNDIRepository;
import com.moesd.tvet.mis.backend.application.repository.UserRepository;
import com.moesd.tvet.mis.backend.application.service.AuthenticationService;
import com.moesd.tvet.mis.backend.application.service.BhutanNDIService;
import io.nats.client.AuthHandler;
import io.nats.client.Connection;
import io.nats.client.Dispatcher;
import io.nats.client.ErrorListener;
import io.nats.client.Message;
import io.nats.client.NKey;
import io.nats.client.Nats;
import io.nats.client.Options;
import jakarta.annotation.PreDestroy;
import jakarta.persistence.Tuple;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.MissingNode;

@Slf4j
@Service
@RequiredArgsConstructor
public class BhutanNDIServiceImpl implements BhutanNDIService {

	private static final String MESSAGE = "message";
	private static final String ERROR = "error";
	private static final String DENIED = "denied";
	private static final String PROOF_REJECTED_TYPE = "present-proof/rejected";
	private static final String PROOF_VALIDATED = "ProofValidated";
	private static final String USER_DECLINED = "The user has declined the request to share proof.";
	private static final String MISSING_ID_NUMBER = "NDI response missing ID Number";
	private static final String USER_NOT_REGISTERED = "User is not registered yet. Please contact the administrator.";
	private static final String PROOF_FAILED = "The Bhutan NDI proof was declined or could not be verified.";
	private static final String START_AGAIN = "Please start the Bhutan NDI login again.";
	private static final String AUTH_DENIED = "AUTH_DENIED";
	private static final String AUTH_FAILED = "AUTH_FAILED";
	/** how long the presentation may stay "processing" before the proof counts as unfinished */
	private static final long PRESENTATION_WAIT_MS = 30_000;

	// NDI proof attribute names
	private static final String ATTR_ID_NUMBER = "ID Number";
	private static final String ATTR_FULL_NAME = "Full Name";
	private static final String ATTR_GENDER = "Gender";
	private static final String ATTR_DATE_OF_BIRTH = "Date of Birth";

	private final BhutanNDIRepository bhutanNDIRepository;
	private final AuthenticationService authenticationService;
	private final UserRepository userRepository;

	@Value("${ndi.token-api-url}")
	private String tokenApiUrl;

	@Value("${ndi.client-id}")
	private String clientId;

	@Value("${ndi.client-secret}")
	private String clientSecret;

	@Value("${ndi.grant-type}")
	private String grantType;

	@Value("${ndi.create-proof-request-url}")
	private String createProofRequestUrl;

	@Value("${ndi.schema-name-url}")
	private String schemaNameUrl;

	@Value("${ndi.nats.url}")
	private String natsUrl;

	@Value("${ndi.nats.seed}")
	private String natsSeed;

	/** Return page for deep-link auto-redirection (must be registered with Bhutan NDI); blank = off */
	@Value("${app.frontend-url:}/auth/login-ndi-qrcode")
	private String redirectUri;

	private final RestTemplate restTemplate = new RestTemplate();
	private final ObjectMapper objectMapper = new ObjectMapper();

	private final Map<String, Connection> activeNatsConnections = new ConcurrentHashMap<>();
	private final Map<String, Dispatcher> activeNatsDispatchers = new ConcurrentHashMap<>();
	private final Map<String, Object> natsAuthResults = new ConcurrentHashMap<>();
	// redirect logins whose proof finished: value = when the presentation was first asked for
	private final Map<String, Long> presentationWaitSince = new ConcurrentHashMap<>();
	private final Object authResultLock = new Object();

	// ==================== Token ====================

	@Override
	public BhutanNDIToken getValidToken() {
		BhutanNDIToken existingToken = bhutanNDIRepository.findTopByOrderByExpirationDateDesc().orElse(null);

		if (existingToken != null && existingToken.getExpirationDate().isAfter(LocalDateTime.now())) {
			return existingToken;
		}

		Map<String, Object> tokenResponse = generateNewToken();

		String accessToken = (String) tokenResponse.get("access_token");
		Integer expiresIn = (Integer) tokenResponse.get("expires_in");
		String tokenType = (String) tokenResponse.get("token_type");

		BhutanNDIToken newToken = BhutanNDIToken.builder().accessToken(accessToken)
				.expirationDate(LocalDateTime.now().plusSeconds(expiresIn)).tokenType(tokenType).build();

		return bhutanNDIRepository.save(newToken);
	}

	private Map<String, Object> generateNewToken() {

		Map<String, String> requestBody = new HashMap<>();
		requestBody.put("client_id", clientId);
		requestBody.put("client_secret", clientSecret);
		requestBody.put("grant_type", grantType);

		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(MediaType.APPLICATION_JSON);

		HttpEntity<Map<String, String>> requestEntity = new HttpEntity<>(requestBody, headers);

		ResponseEntity<Map<String, Object>> response = restTemplate.exchange(tokenApiUrl, HttpMethod.POST,
				requestEntity, new ParameterizedTypeReference<Map<String, Object>>() {
				});

		if (response.getBody() == null) {
			throw new NdiIntegrationException("Failed to fetch NDI token");
		}

		return response.getBody();
	}

	// ==================== Proof request ====================

	@Override
	public Map<String, Object> createProofRequest(BhutanNDIToken token) {

		Map<String, Object> payload = new HashMap<>();
		payload.put("purpose", "login");
		payload.put("proofName", "Tvet Mis System Foundational ID");

		List<Map<String, Object>> proofAttributes = new ArrayList<>();
		for (String attribute : List.of(ATTR_ID_NUMBER, ATTR_FULL_NAME, ATTR_GENDER, ATTR_DATE_OF_BIRTH)) {
			proofAttributes.add(Map.of("name", attribute, "restrictions", List.of(Map.of("schema_name", schemaNameUrl))));
		}

		payload.put("proofAttributes", proofAttributes);
		if (!isBlank(redirectUri)) {
			// the wallet returns the user here (deep link only; the QR code is unaffected)
			payload.put("redirectUri", redirectUri);
		}

		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(MediaType.APPLICATION_JSON);
		headers.set("Authorization", "Bearer " + token.getAccessToken());

		HttpEntity<Map<String, Object>> requestEntity = new HttpEntity<>(payload, headers);

		ResponseEntity<Map<String, Object>> response = restTemplate.exchange(createProofRequestUrl, HttpMethod.POST,
				requestEntity, new ParameterizedTypeReference<Map<String, Object>>() {
				});

		return response.getBody();
	}

	// ==================== Backend NATS auth processing ====================

	@Override
	public ResponseEntity<?> processAuthNatsResponse(JsonNode payload) {
		try {
			ResponseEntity<?> invalid = payloadError(payload);
			if (invalid != null) {
				return invalid;
			}

			JsonNode revealedAttrs = revealedAttributes(payload);
			String idNumber = safeRevealedValue(revealedAttrs, ATTR_ID_NUMBER);
			if (idNumber == null || idNumber.isBlank()) {
				log.warn("NDI proof has no ID Number");
				return error(HttpStatus.BAD_REQUEST, MISSING_ID_NUMBER);
			}
			return login(idNumber);

		} catch (Exception e) {
			log.error("Failed to process NDI auth response", e);
			return error(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to process NDI response");
		}
	}

	/** Logs in an existing user; NDI does not create accounts. */
	private ResponseEntity<?> login(String idNumber) {
		List<Tuple> user = userRepository.findNDIByUserId(idNumber, 1);
		if (user == null || user.isEmpty()) {
			log.info("NDI login refused: no active user for the shared ID");
			return error(HttpStatus.NOT_FOUND, USER_NOT_REGISTERED);
		}
		AuthenticationRequest data = new AuthenticationRequest();
		data.setUsername(idNumber);
		return authenticationService.authByBhutanNDI(data);
	}

	/**
	 * Error response for an empty, declined or malformed NDI payload; null when the payload
	 * carries revealed attributes.
	 */
	private static ResponseEntity<?> payloadError(JsonNode payload) {
		if (payload == null || payload.isNull()) {
			return error(HttpStatus.BAD_REQUEST, "Empty NDI response");
		}
		if (payload.isString()) {
			if (isDenied(payload.asString(""))) {
				return error(HttpStatus.UNAUTHORIZED, USER_DECLINED);
			}
			return error(HttpStatus.BAD_REQUEST, "Unexpected NDI response");
		}
		if (payload.has(MESSAGE) && isDenied(payload.path(MESSAGE).asString(""))) {
			return error(HttpStatus.UNAUTHORIZED, USER_DECLINED);
		}
		JsonNode proof = proofBody(payload);
		if (PROOF_REJECTED_TYPE.equals(proof.path("type").asString(""))) {
			return error(HttpStatus.UNAUTHORIZED, USER_DECLINED);
		}
		String verification = proof.path("verification_result").asString("");
		if (!verification.isEmpty() && !PROOF_VALIDATED.equalsIgnoreCase(verification)) {
			log.warn("NDI proof not validated: {}", verification);
			return error(HttpStatus.UNAUTHORIZED, "Bhutan NDI could not validate the shared proof");
		}
		if (isAbsent(revealedAttributes(payload))) {
			log.warn("NDI proof has no revealed attributes");
			return error(HttpStatus.BAD_REQUEST, "Missing attributes in NDI response");
		}
		return null;
	}

	private static JsonNode revealedAttributes(JsonNode payload) {
		return proofBody(payload).path("requested_presentation").path("revealed_attrs");
	}

	/**
	 * The proof itself: the agent wraps it as {"pattern": threadId, "data": {...}};
	 * the documented format has it at the top level.
	 */
	private static JsonNode proofBody(JsonNode payload) {
		JsonNode data = payload.path("data");
		return data.isObject() && !payload.has("requested_presentation") ? data : payload;
	}

	private static boolean isDenied(String text) {
		return text.toLowerCase().contains(DENIED);
	}

	private static boolean isAbsent(JsonNode node) {
		return node.isMissingNode() || node.isNull();
	}

	private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
		return ResponseEntity.status(status).body(Map.of(MESSAGE, message));
	}

	private String safeRevealedValue(JsonNode revealedAttrs, String attributeName) {
		JsonNode attr = revealedAttrs.path(attributeName);
		if (isAbsent(attr) || !attr.isArray() || attr.isEmpty()) {
			return null;
		}
		JsonNode first = attr.get(0);
		if (first == null || first.isNull()) {
			return null;
		}
		JsonNode value = first.path("value");
		if (isAbsent(value)) {
			return null;
		}
		return value.asString(null);
	}

	// ==================== NATS ====================

	@Override
	public void connectToNats(String threadId) {

		if (threadId == null || threadId.isBlank()) {
			log.error("Invalid thread ID provided to connectToNats");
			throw new IllegalArgumentException("Invalid thread ID");
		}

		if (activeNatsConnections.containsKey(threadId)) {
			log.warn("Already subscribed to threadId: {}", threadId);
			return;
		}

		try {
			Connection nc = createNatsConnection();
			activeNatsConnections.put(threadId, nc);
			log.info("Connected to NATS at {}", natsUrl);

			Dispatcher dispatcher = nc.createDispatcher(msg -> handleNatsMessage(threadId, msg));

			dispatcher.subscribe(threadId);
			log.info("Subscribed to NDI thread {}", threadId);

			activeNatsDispatchers.put(threadId, dispatcher);

		} catch (Exception e) {
			log.error("Error connecting to NATS for threadId: {}", threadId, e);
			cleanupNats(threadId);
			throw new NdiIntegrationException("Failed to connect to NATS: " + e.getMessage(), e);
		}
	}

	/** Processes one NDI proof message for a login thread and stores the result for polling. */
	private void handleNatsMessage(String threadId, Message msg) {
		try {
			String trimmed = new String(msg.getData(), StandardCharsets.UTF_8).trim();
			log.info("Received NDI proof message for thread {}", threadId);
			log.debug("NDI proof message for thread {}: {}", threadId, trimmed);
			if (trimmed.isEmpty()) {
				log.warn("Empty NDI message on thread {}: still waiting for the proof", threadId);
				return;
			}
			storeAuthResult(threadId, toJsonNode(trimmed));
		} catch (Exception e) {
			log.error("Error processing NATS message for threadId: {}", threadId, e);
			natsAuthResults.put(threadId, Map.of(ERROR, "PROCESSING_ERROR", MESSAGE,
					e.getMessage() != null ? e.getMessage() : "Processing error"));
			cleanupNats(threadId);
		}
	}

	/** Logs in from an NDI proof payload, stores the result for polling and closes NATS. */
	private void storeAuthResult(String threadId, JsonNode payload) {
		synchronized (authResultLock) {
			if (natsAuthResults.containsKey(threadId)) {
				return; // NATS and the redirect return page can both deliver the proof: process it once
			}
			var response = processAuthNatsResponse(payload);
			if (response.getStatusCode().is2xxSuccessful()) {
				log.info("Authentication succeeded for threadId: {}", threadId);
				natsAuthResults.put(threadId, response.getBody());
			} else {
				HttpStatusCode code = response.getStatusCode();
				String errCode = (code.value() == 401) ? AUTH_DENIED : AUTH_FAILED;
				String message = failureMessage(response.getBody());
				log.warn("Authentication not completed for threadId: {} — status {} — {}", threadId, code, message);
				natsAuthResults.put(threadId, Map.of(ERROR, errCode, MESSAGE, message));
			}
			cleanupNats(threadId);
		}
	}

	/** JSON objects/arrays are parsed; anything else (e.g. "denied") becomes a text node. */
	private JsonNode toJsonNode(String payload) {
		if (payload.startsWith("{") || payload.startsWith("[")) {
			return objectMapper.readTree(payload);
		}
		return objectMapper.getNodeFactory().stringNode(payload);
	}

	private static String failureMessage(Object body) {
		if (body instanceof Map<?, ?> m && m.get(MESSAGE) != null) {
			return m.get(MESSAGE).toString();
		}
		return body != null ? body.toString() : "Authentication failed";
	}

	private Connection createNatsConnection() throws Exception {
		NKey nkey = NKey.fromSeed(natsSeed.toCharArray());

		AuthHandler authHandler = new AuthHandler() {
			@Override
			public char[] getID() {
				try {
					return nkey.getPublicKey();
				} catch (Exception e) {
					log.error("Failed to get public key from NKey", e);
					return null;
				}
			}

			@Override
			public byte[] sign(byte[] nonce) {
				try {
					return nkey.sign(nonce);
				} catch (Exception e) {
					log.error("Failed to sign nonce with NKey", e);
					return null;
				}
			}

			@Override
			public char[] getJWT() {
				return null;
			}
		};

		// errorListener: logs why a connection failed (the client otherwise only says "Unable to connect")
		Options options = new Options.Builder().server(natsUrl).authHandler(authHandler)
				.errorListener(new ErrorListener() {
					@Override
					public void exceptionOccurred(Connection conn, Exception exp) {
						log.warn("NATS connection problem ({}): {}", natsUrl, exp.toString(), exp);
					}
				}).build();
		return Nats.connect(options);
	}

	private void cleanupNats(String threadId) {
		presentationWaitSince.remove(threadId);

		Dispatcher dispatcher = activeNatsDispatchers.remove(threadId);
		if (dispatcher != null) {
			try {
				dispatcher.unsubscribe(threadId);
			} catch (Exception e) {
				log.warn("Error unsubscribing from NDI thread {}", threadId, e);
			}
		}

		Connection connection = activeNatsConnections.remove(threadId);
		if (connection != null) {
			try {
				connection.close();
				log.info("Closed NATS connection for threadId: {}", threadId);
			} catch (Exception e) {
				log.warn("Error closing NATS connection for threadId: {}", threadId, e);
			}
		}

		CompletableFuture.delayedExecutor(5, TimeUnit.MINUTES).execute(() -> natsAuthResults.remove(threadId));
	}

	// ==================== Deep-link auto-redirection ====================

	/**
	 * Result for a user the wallet sent back with a one-time response code. Null while still
	 * pending (the page polls again); otherwise the same result map as the NATS flow.
	 */
	@Override
	public Object getRedirectAuthResult(String responseCode, String threadId) {
		if (isBlank(responseCode) || isBlank(threadId)) {
			return Map.of(ERROR, AUTH_FAILED, MESSAGE, "Invalid Bhutan NDI return link. " + START_AGAIN);
		}
		Object done = natsAuthResults.get(threadId);
		if (done != null) {
			return done; // already finished (NATS or an earlier poll)
		}
		if (!presentationWaitSince.containsKey(threadId) && !checkProofResult(responseCode, threadId)) {
			return natsAuthResults.get(threadId); // null = pending, or the failure just stored
		}
		return fetchPresentation(threadId);
	}

	/**
	 * Reads GET /proof-result (one final read per code). True when the proof finished for this
	 * thread and the presentation can be fetched.
	 */
	private boolean checkProofResult(String responseCode, String threadId) {
		URI url = UriComponentsBuilder.fromUriString(verifierBaseUrl()).path("/proof-result")
				.queryParam("response_code", responseCode).build().encode().toUri();
		AgentReply reply = getFromAgent(url, false);
		if (reply.status() == 410) {
			// code unknown, expired or already used: the presentation by thread id is the documented fallback
			presentationWaitSince.putIfAbsent(threadId, System.currentTimeMillis());
			return true;
		}
		String status = reply.body().path("status").asString("");
		if (reply.status() != 200 || "pending".equals(status)) {
			return false; // still pending, or temporarily unavailable: polled again
		}
		if (!threadId.equals(reply.body().path("threadId").asString(""))) {
			log.warn("NDI response code does not belong to thread {}", threadId);
			fail(threadId, AUTH_FAILED, "This Bhutan NDI response does not belong to your login. " + START_AGAIN);
			return false;
		}
		if ("failed".equals(status)) {
			fail(threadId, AUTH_DENIED, PROOF_FAILED);
			return false;
		}
		presentationWaitSince.putIfAbsent(threadId, System.currentTimeMillis());
		return true;
	}

	/** GET /proof-request/{threadId}/presentation: logs in on an accepted proof. Null = poll again. */
	private Object fetchPresentation(String threadId) {
		URI url = UriComponentsBuilder.fromUriString(verifierBaseUrl())
				.pathSegment("proof-request", threadId, "presentation").build().encode().toUri();
		AgentReply reply = getFromAgent(url, true);
		int code = reply.status();
		if (code == 200) {
			storeAuthResult(threadId, reply.body()); // accepted -> login; present-proof/rejected -> denied
			return natsAuthResults.get(threadId);
		}
		if (code == 409 && "blocked".equals(reply.body().path("data").path("status").asString(""))) {
			log.warn("NDI withheld the proof result for thread {}", threadId);
			return fail(threadId, AUTH_FAILED, "Bhutan NDI withheld this result. Please contact the administrator.");
		}
		if (code == 404) {
			return fail(threadId, AUTH_FAILED, "Unknown Bhutan NDI login request. " + START_AGAIN);
		}
		Long since = presentationWaitSince.get(threadId);
		if (code == 409 && since != null && System.currentTimeMillis() - since > PRESENTATION_WAIT_MS) {
			return fail(threadId, AUTH_FAILED, "The Bhutan NDI proof was not finished. " + START_AGAIN);
		}
		return null; // 409 processing or 503: polled again
	}

	/** Stores a final failure for the thread (kept if a result already exists) and closes NATS. */
	private Object fail(String threadId, String errorCode, String message) {
		natsAuthResults.putIfAbsent(threadId, Map.of(ERROR, errorCode, MESSAGE, message));
		cleanupNats(threadId);
		return natsAuthResults.get(threadId);
	}

	/** HTTP status and JSON body of an NDI verifier call; error statuses are returned, not thrown. */
	private record AgentReply(int status, JsonNode body) {
	}

	private AgentReply getFromAgent(URI url, boolean withToken) {
		HttpHeaders headers = new HttpHeaders();
		headers.setAccept(List.of(MediaType.APPLICATION_JSON));
		if (withToken) {
			headers.setBearerAuth(getValidToken().getAccessToken());
		}
		try {
			ResponseEntity<String> reply = restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers),
					String.class);
			return new AgentReply(reply.getStatusCode().value(), readJson(reply.getBody()));
		} catch (HttpStatusCodeException e) {
			return new AgentReply(e.getStatusCode().value(), readJson(e.getResponseBodyAsString()));
		} catch (RestClientException e) {
			log.warn("NDI verifier call failed ({}): {}", url.getPath(), e.getMessage());
			return new AgentReply(503, MissingNode.getInstance()); // treated as temporary
		}
	}

	private JsonNode readJson(String body) {
		if (isBlank(body)) {
			return MissingNode.getInstance();
		}
		try {
			return objectMapper.readTree(body);
		} catch (JacksonException e) {
			return MissingNode.getInstance();
		}
	}

	/** Verifier base URL, e.g. https://…/verifier: the proof-request URL without its last segment. */
	private String verifierBaseUrl() {
		return createProofRequestUrl.substring(0, createProofRequestUrl.lastIndexOf('/'));
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	@Override
	public Object getNatsAuthResult(String threadId) {
		return natsAuthResults.get(threadId);
	}

	@PreDestroy
	public void shutdownNats() {
		log.info("Shutting down all NATS connections...");
		activeNatsConnections.keySet().forEach(this::cleanupNats);
	}
}