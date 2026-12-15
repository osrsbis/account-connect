package com.osrsbestinslot.export;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class EventUploadRetryTest
{
	private static final String TOKEN = "0123456789abcdef0123456789abcdef";
	private static final String OTHER_TOKEN = "fedcba9876543210fedcba9876543210";

	private MockWebServer server;
	private AccountConnectPlugin plugin;

	@Before
	public void setUp() throws Exception
	{
		server = new MockWebServer();
		server.start();
		plugin = new AccountConnectPlugin(); plugin.events.eventUploadIntervalMs = 0L;
		inject("gson", new Gson());
		inject("okHttpClient", new OkHttpClient.Builder()
			.connectTimeout(2, TimeUnit.SECONDS)
			.readTimeout(2, TimeUnit.SECONDS)
			.build());

		AccountConnectConfig config = mock(AccountConnectConfig.class);
		when(config.linkToken()).thenReturn(TOKEN);
		when(config.apiBaseUrl()).thenReturn(server.url("/api").toString().replaceAll("/+$", ""));
		inject("config", config);
	}

	@After
	public void tearDown() throws Exception
	{
		server.shutdown();
	}

	private void inject(String fieldName, Object value) throws Exception
	{
		Field field = AccountConnectPlugin.class.getDeclaredField(fieldName);
		field.setAccessible(true);
		field.set(plugin, value);
	}

	private void seed(String type)
	{
		Map<String, Object> ev = new LinkedHashMap<>();
		ev.put("type", "level_up");
		ev.put("skill", type);
		ev.put("ts", 1_700_000_000_000L);
		synchronized (plugin.events.pendingEvents)
		{
			plugin.events.pendingEvents.add(ev);
			while (plugin.events.pendingEvents.size() > 500)
			{
				plugin.events.pendingEvents.remove(0);
			}
		}
	}

	private int buffered()
	{
		synchronized (plugin.events.pendingEvents)
		{
			return plugin.events.pendingEvents.size();
		}
	}

	private void clearBackoff()
	{
		plugin.events.eventRetryBackoffUntilMs = 0L;
	}

	private void settled() throws Exception
	{
		for (int i = 0; i < 300 && plugin.events.eventPostInFlight; i++)
		{
			Thread.sleep(10);
		}
		assertFalse("the upload was answered", plugin.events.eventPostInFlight);
	}

	@Test
	public void aRegularBatchWaitsAMinuteFromTheLastUpload() throws Exception
	{
		plugin.events.eventUploadIntervalMs = EventQueue.EVENT_UPLOAD_INTERVAL_MS;
		server.enqueue(new MockResponse().setResponseCode(200));
		server.enqueue(new MockResponse().setResponseCode(200));
		seed("a");
		plugin.events.flushEvents();
		assertNotNull(server.takeRequest(2, TimeUnit.SECONDS));
		settled();

		seed("b");
		plugin.events.flushEvents();
		assertNull("inside the minute nothing is sent", server.takeRequest(300, TimeUnit.MILLISECONDS));
		assertEquals(1, buffered());

		plugin.events.lastEventUploadMs -= EventQueue.EVENT_UPLOAD_INTERVAL_MS;
		plugin.events.flushEvents();
		assertNotNull("after the minute the batch goes", server.takeRequest(2, TimeUnit.SECONDS));
	}

	@Test
	public void aLoginOrLogoutBatchAFullBatchAndACloseFlushGoAtOnce() throws Exception
	{
		plugin.events.eventUploadIntervalMs = EventQueue.EVENT_UPLOAD_INTERVAL_MS;
		for (String type : Arrays.asList("login", "logout"))
		{
			server.enqueue(new MockResponse().setResponseCode(200));
			plugin.events.lastEventUploadMs = plugin.nowMs();
			Map<String, Object> ev = new LinkedHashMap<>();
			ev.put("type", type);
			ev.put("ts", 1_700_000_000_000L);
			synchronized (plugin.events.pendingEvents)
			{
				plugin.events.pendingEvents.add(ev);
			}
			plugin.events.flushEvents();
			assertNotNull(type + " goes at once", server.takeRequest(2, TimeUnit.SECONDS));
			settled();
		}

		server.enqueue(new MockResponse().setResponseCode(200));
		plugin.events.lastEventUploadMs = plugin.nowMs();
		for (int i = 0; i < EventQueue.EVENT_BATCH_MAX_EVENTS; i++)
		{
			seed("full" + i);
		}
		plugin.events.flushEvents();
		assertNotNull("a full batch goes at once", server.takeRequest(2, TimeUnit.SECONDS));
		settled();

		server.enqueue(new MockResponse().setResponseCode(200));
		plugin.events.lastEventUploadMs = plugin.nowMs();
		seed("close");
		plugin.events.flushEventsNow();
		assertNotNull("a close flush goes at once", server.takeRequest(2, TimeUnit.SECONDS));
	}

	@Test
	public void internalTokenBindingNeverAppearsOnTheWire() throws Exception
	{
		server.enqueue(new MockResponse().setResponseCode(200));
		plugin.events.emitEvent("trade", new LinkedHashMap<>());
		plugin.events.flushEvents();
		RecordedRequest req = server.takeRequest(3, TimeUnit.SECONDS);
		assertNotNull(req);
		String body = req.getBody().readUtf8();
		assertTrue(body.contains("trade"));
		assertTrue("internal queue binding must never be uploaded", !body.contains("__upload_token_fp"));
	}

	@Test
	public void tokenSwitchDropsOldBoundEventsInsteadOfSendingThemUnderNewToken() throws Exception
	{
		plugin.events.emitEvent("trade", new LinkedHashMap<>());
		assertEquals(1, buffered());

		AccountConnectConfig switched = mock(AccountConnectConfig.class);
		when(switched.linkToken()).thenReturn(OTHER_TOKEN);
		when(switched.apiBaseUrl()).thenReturn(server.url("/api").toString().replaceAll("/+$", ""));
		inject("config", switched);

		plugin.events.flushEvents();
		assertEquals(0, buffered());
		assertNull("old-identity event must not POST under the new token", server.takeRequest(1, TimeUnit.SECONDS));
		assertEquals(1L, plugin.events.captureHealthSnapshot().get("events_lost_total"));
	}

	@Test
	public void staleBoundEventIsRejectedAtEmitBeforeItCanEnterTheQueue() throws Exception
	{
		String oldFingerprint = plugin.events.currentEventTokenFingerprint();
		AccountConnectConfig switched = mock(AccountConnectConfig.class);
		when(switched.linkToken()).thenReturn(OTHER_TOKEN);
		when(switched.apiBaseUrl()).thenReturn(server.url("/api").toString().replaceAll("/+$", ""));
		inject("config", switched);

		Method emitBound = EventQueue.class.getDeclaredMethod(
			"emitEventBound", String.class, Map.class, String.class);
		emitBound.setAccessible(true);
		emitBound.invoke(plugin.events, "trade", new LinkedHashMap<>(), oldFingerprint);

		assertEquals("stale callback must never enter the new identity queue", 0, buffered());
		assertEquals(1L, plugin.events.captureHealthSnapshot().get("events_lost_total"));
	}

	@Test
	public void serverErrorRequeuesTheBatchAndASubsequentFlushSendsItExactlyOnce() throws Exception
	{
		server.enqueue(new MockResponse().setResponseCode(503));
		server.enqueue(new MockResponse().setResponseCode(200));

		seed("trade");
		plugin.events.flushEvents();
		RecordedRequest first = server.takeRequest(3, TimeUnit.SECONDS);
		assertNotNull("the first POST should have been made", first);

		waitFor(() -> buffered() == 1, "batch requeued after 503");
		assertTrue("a failure must arm the backoff", plugin.events.eventRetryBackoffUntilMs > 0);

		clearBackoff();
		plugin.events.flushEvents();
		RecordedRequest second = server.takeRequest(3, TimeUnit.SECONDS);
		assertNotNull("the batch should have been retried", second);
		assertTrue("the retry must carry the same event", second.getBody().readUtf8().contains("trade"));

		waitFor(() -> buffered() == 0, "buffer drained after 200");
		plugin.events.flushEvents();
		assertNull("no third POST — an empty buffer must not resend",
			server.takeRequest(1, TimeUnit.SECONDS));
		assertEquals("exactly 2 requests total: the failure and the successful retry",
			2, server.getRequestCount());
	}

	@Test
	public void bankVisitEventsSurvive503And429AndAreSentOnceInOrder() throws Exception
	{
		server.enqueue(new MockResponse().setResponseCode(503));
		server.enqueue(new MockResponse().setResponseCode(429).setHeader("Retry-After", "1"));
		server.enqueue(new MockResponse().setResponseCode(200));

		seed("bank_visit_open");
		seed("bank_visit_manifest_chunk");
		seed("bank_visit_close");
		plugin.events.flushEvents();
		assertNotNull(server.takeRequest(3, TimeUnit.SECONDS));
		waitFor(() -> buffered() == 3, "bank visit batch requeued after 503");
		waitFor(() -> plugin.events.eventRetryBackoffUntilMs != 0L, "backoff armed after 503");

		clearBackoff();
		plugin.events.flushEvents();
		assertNotNull(server.takeRequest(3, TimeUnit.SECONDS));
		waitFor(() -> buffered() == 3, "bank visit batch requeued after 429");
		waitFor(() -> plugin.events.eventRetryBackoffUntilMs != 0L, "backoff armed after 429");

		clearBackoff();
		plugin.events.flushEvents();
		RecordedRequest ok = server.takeRequest(3, TimeUnit.SECONDS);
		assertNotNull(ok);
		String body = ok.getBody().readUtf8();
		int open = body.indexOf("bank_visit_open");
		int chunk = body.indexOf("bank_visit_manifest_chunk");
		int close = body.indexOf("bank_visit_close");
		assertTrue("all three in the sent batch, in order", open >= 0 && open < chunk && chunk < close);
		waitFor(() -> buffered() == 0, "buffer drained after 200");
		plugin.events.flushEvents();
		assertNull("sent exactly once", server.takeRequest(1, TimeUnit.SECONDS));
		assertEquals(3, server.getRequestCount());
	}

	@Test
	public void rateLimitRequeuesAndHonoursRetryAfter() throws Exception
	{
		server.enqueue(new MockResponse().setResponseCode(429).setHeader("Retry-After", "42"));

		seed("store_buy");
		plugin.events.flushEvents();
		assertNotNull(server.takeRequest(3, TimeUnit.SECONDS));

		waitFor(() -> buffered() == 1, "batch requeued after 429");
		waitFor(() -> plugin.events.eventRetryBackoffUntilMs != 0L, "backoff armed after 429");
		long waitMs = plugin.events.eventRetryBackoffUntilMs - plugin.nowMs();
		assertTrue("Retry-After should push the next attempt out to ~42s, got " + waitMs + "ms",
			waitMs > 30_000L && waitMs <= 42_000L);

		plugin.events.flushEvents();
		assertNull("no POST while backing off", server.takeRequest(1, TimeUnit.SECONDS));
		assertEquals(1, buffered());
	}

	@Test
	public void networkFailureRequeuesTheBatch() throws Exception
	{
		server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START));

		seed("ge_buy");
		plugin.events.flushEvents();

		waitFor(() -> buffered() == 1, "batch requeued after a network failure");
		assertTrue("a network failure must arm the backoff", plugin.events.eventRetryBackoffUntilMs > 0);
	}

	@Test
	public void requeuePreservesChronologicalOrderAgainstEventsLoggedDuringTheFlight() throws Exception
	{
		server.enqueue(new MockResponse().setResponseCode(500));

		seed("older");
		plugin.events.flushEvents();
		assertNotNull(server.takeRequest(3, TimeUnit.SECONDS));
		waitFor(() -> buffered() >= 1, "requeued");

		seed("newer");
		synchronized (plugin.events.pendingEvents)
		{
			assertEquals("the requeued (older) event must sit in FRONT of the newer one",
				"older", plugin.events.pendingEvents.get(0).get("skill"));
			assertEquals("newer", plugin.events.pendingEvents.get(1).get("skill"));
		}
	}

	@Test
	public void requeueIsBoundedByMaxPendingEventsSoAnOutageCannotGrowMemory() throws Exception
	{
		List<Map<String, Object>> big = new ArrayList<>();
		for (int i = 0; i < 600; i++)
		{
			Map<String, Object> ev = new LinkedHashMap<>();
			ev.put("type", "level_up");
			ev.put("skill", "e" + i);
			big.add(ev);
		}
		plugin.events.requeueEvents(big, 0L);

		assertEquals("requeue must respect MAX_PENDING_EVENTS (500)", 500, buffered());
		synchronized (plugin.events.pendingEvents)
		{
			assertEquals("the OLDEST should have been dropped, keeping the newest 500",
				"e100", plugin.events.pendingEvents.get(0).get("skill"));
			assertEquals("e599", plugin.events.pendingEvents.get(499).get("skill"));
		}
	}

	@Test
	public void backoffLadderDoublesAndIsCapped() throws Exception
	{
		List<Map<String, Object>> one = new ArrayList<>();
		one.add(new LinkedHashMap<>());

		plugin.events.requeueEvents(one, 0L);
		assertEquals("first rung is the 5s flush period", 5_000L, plugin.events.eventRetryBackoffMs);
		plugin.events.requeueEvents(one, 0L);
		assertEquals(10_000L, plugin.events.eventRetryBackoffMs);
		plugin.events.requeueEvents(one, 0L);
		assertEquals(20_000L, plugin.events.eventRetryBackoffMs);

		for (int i = 0; i < 20; i++)
		{
			plugin.events.requeueEvents(one, 0L);
		}
		assertEquals("the ladder must cap at 5 minutes", 300_000L, plugin.events.eventRetryBackoffMs);
	}

	@Test
	public void nonRetryableClientErrorDropsTheBatchRatherThanLoopingForever() throws Exception
	{
		server.enqueue(new MockResponse().setResponseCode(400));

		seed("trade");
		plugin.events.flushEvents();
		assertNotNull(server.takeRequest(3, TimeUnit.SECONDS));

		waitFor(() -> buffered() == 0, "a 400 drops the batch");
		assertEquals("a non-retryable failure must NOT arm the backoff", 0L, plugin.events.eventRetryBackoffUntilMs);
	}

	@Test
	public void successResetsTheBackoffLadder() throws Exception
	{
		server.enqueue(new MockResponse().setResponseCode(503));
		server.enqueue(new MockResponse().setResponseCode(200));

		seed("trade");
		plugin.events.flushEvents();
		assertNotNull(server.takeRequest(3, TimeUnit.SECONDS));
		waitFor(() -> plugin.events.eventRetryBackoffMs == 5_000L, "ladder armed");

		clearBackoff();
		plugin.events.flushEvents();
		assertNotNull(server.takeRequest(3, TimeUnit.SECONDS));
		waitFor(() -> plugin.events.eventRetryBackoffMs == 0L, "a successful send resets the ladder");
	}

	@Test
	public void aSuccessfulRetrySendsTheEventExactlyOnceAndNeverAgain() throws Exception
	{
		server.enqueue(new MockResponse().setResponseCode(503));
		server.enqueue(new MockResponse().setResponseCode(200));

		seed("trade_unique_marker");
		plugin.events.flushEvents();
		String firstBody = server.takeRequest(3, TimeUnit.SECONDS).getBody().readUtf8();
		waitFor(() -> buffered() == 1 && !plugin.events.eventPostInFlight, "requeued after 503");

		clearBackoff();
		plugin.events.flushEvents();
		String secondBody = server.takeRequest(3, TimeUnit.SECONDS).getBody().readUtf8();
		waitFor(() -> buffered() == 0, "sent");

		assertTrue("the refused attempt carried the event", firstBody.contains("trade_unique_marker"));
		assertTrue("the accepted attempt carried the event", secondBody.contains("trade_unique_marker"));
		assertEquals("one occurrence per request — never batched twice into one body",
			1, countOccurrences(secondBody, "trade_unique_marker"));

		clearBackoff();
		plugin.events.flushEvents();
		plugin.events.flushEvents();
		assertNull("no further send after success", server.takeRequest(1, TimeUnit.SECONDS));
		assertEquals("exactly 2 HTTP requests total for one event", 2, server.getRequestCount());
	}

	@Test
	public void sustainedOutageHoldsAtTheCapAndKeepsTheNewestEvents() throws Exception
	{
		for (int i = 0; i < 12; i++)
		{
			server.enqueue(new MockResponse().setResponseCode(503));
		}
		for (int i = 0; i < 480; i++)
		{
			seed("old" + i);
		}
		plugin.events.flushEvents();
		assertNotNull(server.takeRequest(3, TimeUnit.SECONDS));
		waitFor(() -> buffered() == 480, "batch requeued whole");

		for (int i = 0; i < 200; i++)
		{
			seed("new" + i);
		}
		synchronized (plugin.events.pendingEvents)
		{
			assertEquals("buffer must be capped, not unbounded", 500, plugin.events.pendingEvents.size());
			assertEquals("the NEWEST event must be retained",
				"new199", plugin.events.pendingEvents.get(499).get("skill"));
			assertTrue("the oldest events are the ones dropped",
				String.valueOf(plugin.events.pendingEvents.get(0).get("skill")).startsWith("old"));
		}
	}

	@Test
	public void unsentEventsAreMemoryOnlyAndDoNotSurviveARestart() throws Exception
	{
		seed("will_be_lost");
		assertEquals(1, buffered());

		AccountConnectPlugin restarted = new AccountConnectPlugin(); restarted.events.eventUploadIntervalMs = 0L;
		synchronized (restarted.events.pendingEvents)
		{
			assertTrue("a fresh instance has no spool — restart loss is a KNOWN, accepted limit",
				restarted.events.pendingEvents.isEmpty());
		}
	}

	private static int countOccurrences(String haystack, String needle)
	{
		int n = 0;
		for (int i = haystack.indexOf(needle); i >= 0; i = haystack.indexOf(needle, i + needle.length()))
		{
			n++;
		}
		return n;
	}

	private void waitFor(java.util.function.BooleanSupplier cond, String what) throws Exception
	{
		long deadline = System.currentTimeMillis() + 3_000L;
		while (System.currentTimeMillis() < deadline)
		{
			if (cond.getAsBoolean())
			{
				return;
			}
			Thread.sleep(10);
		}
		throw new AssertionError("timed out waiting for: " + what);
	}
}
