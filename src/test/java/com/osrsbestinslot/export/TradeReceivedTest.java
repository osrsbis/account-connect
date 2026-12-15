package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.field;
import static com.osrsbestinslot.export.TestPlugins.inject;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.widgets.Widget;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class TradeReceivedTest
{
	private static final String TEST_TOKEN = "0123456789abcdef0123456789abcdef";
	private static final int RECEIVE_COMPONENT = 21889048;

	private static AccountConnectConfig onConfig()
	{
		return new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return TEST_TOKEN;
			}
		};
	}

	@Test
	public void tradeEventCarriesStructuredReceivedItems() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		plugin.trade.pendingTradeGiven = itemList(20997, 1);
		plugin.trade.pendingCounterparty = "Bob";
		plugin.trade.pendingTradeReceived = itemList(995, 5000);

		plugin.trade.emitTradeEvent();

		Map<String, Object> ev = plugin.events.pendingEvents.get(0);
		assertEquals("trade", ev.get("type"));
		assertNull("partner name is excluded from the public event", ev.get("counterparty"));
		assertTrue("given present", ev.containsKey("given"));
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> received = (List<Map<String, Object>>) ev.get("received");
		assertEquals(1, received.size());
		assertEquals(995, received.get(0).get("id"));
		assertEquals(5000, received.get(0).get("qty"));
		assertFalse("no text fallback when structured items exist", ev.containsKey("received_text"));
	}

	@Test
	public void tradeEventOmitsUnstructuredReceivedText() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		plugin.trade.pendingTradeGiven = itemList(20997, 1);
		plugin.trade.pendingTradeReceived = new ArrayList<Map<String, Object>>();
		plugin.trade.pendingReceivedText = "Blood rune x 100";

		plugin.trade.emitTradeEvent();

		Map<String, Object> ev = plugin.events.pendingEvents.get(0);
		assertNull("unstructured trade text is excluded", ev.get("received_text"));
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> received = (List<Map<String, Object>>) ev.get("received");
		assertTrue("received[] present but empty", received.isEmpty());
	}

	@Test
	public void tradeEventReceivedDefaultsToEmptyList() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		plugin.trade.pendingTradeGiven = itemList(20997, 1);

		plugin.trade.emitTradeEvent();

		Map<String, Object> ev = plugin.events.pendingEvents.get(0);
		assertTrue(ev.containsKey("received"));
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> received = (List<Map<String, Object>>) ev.get("received");
		assertTrue(received.isEmpty());
		assertFalse(ev.containsKey("received_text"));
	}

	@Test
	public void readReceivedOfferReadsItemChildren() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		Client client = mock(Client.class);
		Widget root = mock(Widget.class);
		Widget slotA = mock(Widget.class);
		Widget slotB = mock(Widget.class);
		Widget blank = mock(Widget.class);
		when(client.getWidget(RECEIVE_COMPONENT)).thenReturn(root);
		when(root.getChildren()).thenReturn(new Widget[]{slotA, slotB, blank});
		when(slotA.getItemId()).thenReturn(995);
		when(slotA.getItemQuantity()).thenReturn(5000);
		when(slotB.getItemId()).thenReturn(560);
		when(slotB.getItemQuantity()).thenReturn(100);
		when(blank.getItemId()).thenReturn(-1);
		inject(plugin, "client", client);

		List<Map<String, Object>> got = plugin.trade.readReceivedOffer();
		assertEquals(2, got.size());
		assertEquals(995, got.get(0).get("id"));
		assertEquals(5000, got.get(0).get("qty"));
		assertEquals(560, got.get(1).get("id"));
		assertEquals(100, got.get(1).get("qty"));
	}

	@Test
	public void readReceivedOfferFallsToDynamicChildren() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		Client client = mock(Client.class);
		Widget root = mock(Widget.class);
		Widget slot = mock(Widget.class);
		when(client.getWidget(RECEIVE_COMPONENT)).thenReturn(root);
		when(root.getChildren()).thenReturn(new Widget[0]);
		when(root.getDynamicChildren()).thenReturn(new Widget[]{slot});
		when(slot.getItemId()).thenReturn(4151);
		when(slot.getItemQuantity()).thenReturn(1);
		inject(plugin, "client", client);

		List<Map<String, Object>> got = plugin.trade.readReceivedOffer();
		assertEquals(1, got.size());
		assertEquals(4151, got.get(0).get("id"));
	}

	@Test
	public void readReceivedTextCapturesRawSummary() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		Client client = mock(Client.class);
		Widget root = mock(Widget.class);
		when(client.getWidget(RECEIVE_COMPONENT)).thenReturn(root);
		when(root.getText()).thenReturn("Blood rune x 100<br>Coins x 5,000");
		inject(plugin, "client", client);

		String text = plugin.trade.readReceivedText();
		assertEquals("Blood rune x 100<br>Coins x 5,000", text);
		assertTrue(plugin.trade.readReceivedOffer().isEmpty());
	}

	@Test
	public void readReceivedNullSafeWhenWidgetAbsent() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		Client client = mock(Client.class);
		when(client.getWidget(RECEIVE_COMPONENT)).thenReturn(null);
		inject(plugin, "client", client);

		assertTrue("no widget → empty structured read", plugin.trade.readReceivedOffer().isEmpty());
		assertNull("no widget → null text", plugin.trade.readReceivedText());
	}

	@Test
	public void readReceivedNullSafeWhenClientNull() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		assertTrue(plugin.trade.readReceivedOffer().isEmpty());
		assertNull(plugin.trade.readReceivedText());
	}

	@Test
	public void resetTradeStateClearsReceived() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		plugin.trade.pendingTradeReceived = itemList(995, 1);
		plugin.trade.pendingReceivedText = "something";
		invokeReset(plugin);
		assertNull(plugin.trade.pendingTradeReceived);
		assertNull(plugin.trade.pendingReceivedText);
	}

	private static List<Map<String, Object>> itemList(int id, int qty)
	{
		List<Map<String, Object>> l = new ArrayList<>();
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("id", id);
		m.put("qty", qty);
		l.add(m);
		return l;
	}

	private static void invokeReset(AccountConnectPlugin plugin) throws Exception
	{
		plugin.trade.resetTradeState();
	}
}
