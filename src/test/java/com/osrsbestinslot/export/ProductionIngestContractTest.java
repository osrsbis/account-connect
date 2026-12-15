package com.osrsbestinslot.export;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class ProductionIngestContractTest
{
	private static final String PROD = "https://www.osrsbestinslot.com/wp-json/osrsbis/v1";
	private static final String UNOWNED_TOKEN = "0123456789abcdef0123456789abcdef";

	private AccountConnectPlugin plugin;
	private MockWebServer proxy;

	private static boolean enabled()
	{
		return "true".equals(System.getenv("RUN_PROD_CONTRACT"));
	}

	private static void requireEnabled()
	{
		if (!enabled())
		{
			throw new IllegalStateException("prod contract test ran without RUN_PROD_CONTRACT=true");
		}
	}

	@Before
	public void setUp() throws Exception
	{
		plugin = new AccountConnectPlugin();
		inject("gson", new Gson());
		inject("okHttpClient", new OkHttpClient.Builder()
			.connectTimeout(10, TimeUnit.SECONDS)
			.readTimeout(10, TimeUnit.SECONDS)
			.build());
	}

	@After
	public void tearDown() throws Exception
	{
		if (proxy != null)
		{
			proxy.shutdown();
		}
	}

	private void inject(String fieldName, Object value) throws Exception
	{
		Field f = AccountConnectPlugin.class.getDeclaredField(fieldName);
		f.setAccessible(true);
		f.set(plugin, value);
	}

	private void pointAt(String baseUrl)
	{
		AccountConnectConfig config = mock(AccountConnectConfig.class);
		when(config.linkToken()).thenReturn(UNOWNED_TOKEN);
		when(config.apiBaseUrl()).thenReturn(baseUrl);
		try
		{
			inject("config", config);
		}
		catch (Exception e)
		{
			throw new RuntimeException(e);
		}
	}

	private void seed(String type, Map<String, Object> fields)
	{
		Map<String, Object> ev = new LinkedHashMap<>();
		ev.put("type", type);
		ev.put("ts", System.currentTimeMillis());
		ev.putAll(fields);
		synchronized (plugin.events.pendingEvents)
		{
			plugin.events.pendingEvents.add(ev);
		}
	}

	@Test
	public void productionAcceptsTheNew074TradePayload() throws Exception
	{
		if (!enabled())
		{
			return;
		}
		requireEnabled();
		pointAt(PROD);
		Map<String, Object> fields = new LinkedHashMap<>();
		List<Map<String, Object>> given = new ArrayList<>();
		Map<String, Object> g = new LinkedHashMap<>();
		g.put("id", 995);
		g.put("qty", 1_000_000);
		given.add(g);
		List<Map<String, Object>> received = new ArrayList<>();
		Map<String, Object> r = new LinkedHashMap<>();
		r.put("id", 4151);
		r.put("qty", 1);
		received.add(r);
		fields.put("given", given);
		fields.put("received", received);
		fields.put("counterparty", "ZZZ_CONTRACT_TEST");
		seed("trade", fields);

		plugin.events.flushEvents();
		Thread.sleep(4000);

		synchronized (plugin.events.pendingEvents)
		{
			assertTrue("a 2xx from production must drain the buffer — if this fails the payload was "
				+ "rejected and requeued", plugin.events.pendingEvents.isEmpty());
		}
		assertEquals("a successful upload resets the backoff ladder", 0L, plugin.events.eventRetryBackoffMs);
	}

	@Test
	public void productionAcceptsTheMergedStorePayload() throws Exception
	{
		if (!enabled())
		{
			return;
		}
		requireEnabled();
		pointAt(PROD);
		Map<String, Object> fields = StoreTools.buildStoreTxFields(
			"store_buy", 453, 20, 1_000_000L, 998_000L, false, true);
		assertEquals(2_000L, fields.get("gp_total"));
		assertTrue("merged qty must carry no unit price", !fields.containsKey("unit_price_gp"));
		seed("store_buy", fields);

		plugin.events.flushEvents();
		Thread.sleep(4000);

		synchronized (plugin.events.pendingEvents)
		{
			assertTrue("production must accept the merged store payload", plugin.events.pendingEvents.isEmpty());
		}
	}

	@Test
	public void forced429InFrontOfProductionRetriesAndLandsExactlyOnce() throws Exception
	{
		if (!enabled())
		{
			return;
		}
		requireEnabled();
		final AtomicInteger attempts = new AtomicInteger();
		final List<String> bodies = new ArrayList<>();
		proxy = new MockWebServer();
		proxy.setDispatcher(new Dispatcher()
		{
			@Override
			public MockResponse dispatch(RecordedRequest request)
			{
				int n = attempts.incrementAndGet();
				synchronized (bodies)
				{
					bodies.add(request.getBody().readUtf8());
				}
				if (n == 1)
				{
					return new MockResponse().setResponseCode(429).setHeader("Retry-After", "1");
				}
				try
				{
					String body;
					synchronized (bodies)
					{
						body = bodies.get(bodies.size() - 1);
					}
					okhttp3.OkHttpClient c = new okhttp3.OkHttpClient();
					okhttp3.Request fwd = new okhttp3.Request.Builder()
						.url(PROD + "/event-ingest")
						.post(okhttp3.RequestBody.create(
							okhttp3.MediaType.parse("application/json"), body))
						.build();
					try (okhttp3.Response resp = c.newCall(fwd).execute())
					{
						String payload = resp.body() == null ? "" : resp.body().string();
						return new MockResponse().setResponseCode(resp.code()).setBody(payload);
					}
				}
				catch (Exception e)
				{
					return new MockResponse().setResponseCode(500);
				}
			}
		});
		proxy.start();
		pointAt(proxy.url("/api").toString().replaceAll("/+$", ""));

		Map<String, Object> fields = new LinkedHashMap<>();
		fields.put("skill", "Attack");
		fields.put("level", 99);
		seed("level_up", fields);

		plugin.events.flushEvents();
		Thread.sleep(2000);
		synchronized (plugin.events.pendingEvents)
		{
			assertEquals("the batch must survive the 429", 1, plugin.events.pendingEvents.size());
		}
		assertTrue("the 429 must arm the backoff", plugin.events.eventRetryBackoffUntilMs > 0);

		plugin.events.eventRetryBackoffUntilMs = 0L;
		plugin.events.flushEvents();
		Thread.sleep(5000);

		synchronized (plugin.events.pendingEvents)
		{
			assertTrue("production accepted the retry, so the buffer must be empty",
				plugin.events.pendingEvents.isEmpty());
		}
		assertEquals("exactly two attempts: the refused one and the accepted one", 2, attempts.get());
		synchronized (bodies)
		{
			assertNotNull(bodies.get(0));
			assertEquals("both attempts must carry the same single event", bodies.get(0), bodies.get(1));
		}
	}
}
