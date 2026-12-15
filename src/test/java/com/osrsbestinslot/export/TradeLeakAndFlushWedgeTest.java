package com.osrsbestinslot.export;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import okhttp3.OkHttpClient;
import org.junit.Before;
import org.junit.Test;

public class TradeLeakAndFlushWedgeTest
{
	private static final String TOKEN = "0123456789abcdef0123456789abcdef";
	private static final int TRADE_MAIN_GROUP_ID = 335;

	private AccountConnectPlugin plugin;

	@Before
	public void setUp() throws Exception
	{
		plugin = new AccountConnectPlugin();
		inject("gson", new Gson());
		inject("okHttpClient", new OkHttpClient());
	}

	private void inject(String name, Object value) throws Exception
	{
		Field f = AccountConnectPlugin.class.getDeclaredField(name);
		f.setAccessible(true);
		f.set(plugin, value);
	}

	private void configWith(String apiBaseUrl) throws Exception
	{
		AccountConnectConfig config = mock(AccountConnectConfig.class);
		when(config.linkToken()).thenReturn(TOKEN);
		when(config.apiBaseUrl()).thenReturn(apiBaseUrl);
		inject("config", config);
	}

	@Test
	public void a335LoadClearsStalePendingsFromAnAbandonedTrade() throws Exception
	{
		configWith("https://example.invalid/api");

		List<Map<String, Object>> bobsOffer = new ArrayList<>();
		Map<String, Object> bandos = new LinkedHashMap<>();
		bandos.put("id", 11832);
		bandos.put("qty", 1);
		bobsOffer.add(bandos);
		plugin.trade.pendingCounterparty = "Bob";
		plugin.trade.pendingTradeReceived = bobsOffer;
		plugin.trade.pendingReceivedText = "Bandos chestplate x 1";

		plugin.handleActivityWidgetLoaded(TRADE_MAIN_GROUP_ID);

		assertNull("counterparty from the abandoned trade must not survive", plugin.trade.pendingCounterparty);
		assertNull("received items must not survive — this is the field the release exists to fix",
			plugin.trade.pendingTradeReceived);
		assertNull("the text fallback must not survive either", plugin.trade.pendingReceivedText);
		assertTrue("polling must still be armed for the new trade", plugin.trade.tradeMainOpen);
	}

	@Test
	public void repeatedAbandonedTradesNeverAccumulateResidue() throws Exception
	{
		configWith("https://example.invalid/api");
		for (int i = 0; i < 3; i++)
		{
			plugin.trade.pendingCounterparty = "Ghost" + i;
			List<Map<String, Object>> junk = new ArrayList<>();
			Map<String, Object> it = new LinkedHashMap<>();
			it.put("id", 4151 + i);
			it.put("qty", 1);
			junk.add(it);
			plugin.trade.pendingTradeReceived = junk;

			plugin.handleActivityWidgetLoaded(TRADE_MAIN_GROUP_ID);

			assertNull("each new trade starts clean", plugin.trade.pendingCounterparty);
			assertNull(plugin.trade.pendingTradeReceived);
		}
	}

	@Test
	public void aMalformedApiUrlRequeuesTheBatchAndDoesNotWedgeSending() throws Exception
	{
		configWith("not a url at all");

		Map<String, Object> ev = new LinkedHashMap<>();
		ev.put("type", "trade");
		synchronized (plugin.events.pendingEvents)
		{
			plugin.events.pendingEvents.add(ev);
		}

		plugin.events.flushEvents();

		synchronized (plugin.events.pendingEvents)
		{
			assertEquals("the batch must be preserved, not destroyed by the throw",
				1, plugin.events.pendingEvents.size());
		}
		assertFalse("the in-flight flag MUST be cleared, or every later flush early-returns forever",
			plugin.events.eventPostInFlight);
		assertTrue("the failure must arm the backoff like any other", plugin.events.eventRetryBackoffUntilMs > 0);
	}

	@Test
	public void sendingResumesOnceTheUrlIsCorrected() throws Exception
	{
		configWith("not a url at all");
		Map<String, Object> ev = new LinkedHashMap<>();
		ev.put("type", "trade");
		synchronized (plugin.events.pendingEvents)
		{
			plugin.events.pendingEvents.add(ev);
		}
		plugin.events.flushEvents();
		assertFalse(plugin.events.eventPostInFlight);

		configWith("http://127.0.0.1:1/api");
		plugin.events.eventRetryBackoffUntilMs = 0L;
		plugin.events.flushEvents();

		Thread.sleep(500);
		assertFalse("sending must not be permanently wedged after a corrected config",
			plugin.events.eventPostInFlight);
	}
}
