package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.field;
import static com.osrsbestinslot.export.TestPlugins.inject;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Arrays;
import java.util.EnumSet;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.WorldType;
import net.runelite.api.events.GameTick;
import net.runelite.api.widgets.Widget;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class TradeOtherOfferCaptureTest
{
	private static final String TEST_TOKEN = "0123456789abcdef0123456789abcdef";
	private static final int MAIN_OTHER_OFFER = 21954588;
	private static final int TRADE_TITLE = 21954591;
	private static final int CONFIRM_RECEIVE = 21889048;
	private static final int TRADE_MAIN_GROUP = 335;
	private static final int TRADE_CONFIRM_GROUP = 334;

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

	private static Widget gridOf(int[]... items)
	{
		Widget root = mock(Widget.class);
		when(root.getItemId()).thenReturn(-1);
		Widget[] kids = new Widget[items.length];
		for (int i = 0; i < items.length; i++)
		{
			Widget k = mock(Widget.class);
			when(k.getItemId()).thenReturn(items[i][0]);
			when(k.getItemQuantity()).thenReturn(items[i][1]);
			kids[i] = k;
		}
		when(root.getChildren()).thenReturn(kids);
		return root;
	}

	private static Widget titleOf(String text)
	{
		Widget w = mock(Widget.class);
		when(w.getText()).thenReturn(text);
		return w;
	}

	@Test
	public void capturesReceivedItemsWithoutCounterpartyFromMainScreen() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		Widget grid = gridOf(new int[]{20997, 3}, new int[]{22486, 1});
		Widget title = titleOf("Trading With: Partner Two");
		when(client.getWidget(MAIN_OTHER_OFFER)).thenReturn(grid);
		when(client.getWidget(TRADE_TITLE)).thenReturn(title);
		inject(plugin, "client", client);

		plugin.trade.captureOtherOfferWhileMainOpen();

		@SuppressWarnings("unchecked")
		List<Map<String, Object>> recv = (List<Map<String, Object>>) plugin.trade.pendingTradeReceived;
		assertEquals(2, recv.size());
		assertEquals(20997, recv.get(0).get("id"));
		assertEquals(3, recv.get(0).get("qty"));
		assertEquals(22486, recv.get(1).get("id"));
		assertNull("partner title is never read", plugin.trade.pendingCounterparty);
	}

	@Test
	public void aTradeAddsObservedCombatAndWorldContext() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		Player self = mock(Player.class);
		Player partner = mock(Player.class);
		when(client.getLocalPlayer()).thenReturn(self);
		when(client.getPlayers()).thenReturn(Arrays.asList(self, partner));
		when(partner.getName()).thenReturn("Level Three");
		when(partner.getCombatLevel()).thenReturn(3);
		Widget emptyGrid = gridOf();
		Widget tradeTitle = titleOf("Trading With: Level Three");
		when(client.getWidget(MAIN_OTHER_OFFER)).thenReturn(emptyGrid);
		when(client.getWidget(TRADE_TITLE)).thenReturn(tradeTitle);
		when(client.getWorld()).thenReturn(380);
		when(client.getWorldType()).thenReturn(EnumSet.noneOf(WorldType.class));
		inject(plugin, "client", client);

		plugin.trade.captureOtherOfferWhileMainOpen();
		plugin.trade.pendingTradeGiven = itemList(995, 50_000_000);
		plugin.trade.emitTradeEvent();

		Map<String, Object> ev = plugin.events.pendingEvents.get(0);
		assertNull(ev.get("counterparty"));
		assertNull(ev.get("counterparty_combat_level"));
		assertEquals(380, ev.get("world"));
		assertEquals(false, ev.get("world_members"));
	}

	@Test
	public void combatLevelMatchNormalizesNbspAndUnderscore() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		Player self = mock(Player.class);
		Player partner = mock(Player.class);
		when(client.getLocalPlayer()).thenReturn(self);
		when(client.getPlayers()).thenReturn(Arrays.asList(self, partner));
		when(partner.getName()).thenReturn("Space\u00A0Name");
		when(partner.getCombatLevel()).thenReturn(77);
		inject(plugin, "client", client);

		assertNull("public build does not collect target combat level", plugin.trade.visibleCounterpartyCombatLevel("Space_Name"));
	}

	@Test
	public void combatLevelIsNotAddedWithoutExtendedCaptureGrant() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		Player self = mock(Player.class);
		Player partner = mock(Player.class);
		when(client.getLocalPlayer()).thenReturn(self);
		when(client.getPlayers()).thenReturn(Arrays.asList(self, partner));
		when(partner.getName()).thenReturn("Partner");
		when(partner.getCombatLevel()).thenReturn(126);
		Widget emptyGrid = gridOf();
		Widget tradeTitle = titleOf("Trading With: Partner");
		when(client.getWidget(MAIN_OTHER_OFFER)).thenReturn(emptyGrid);
		when(client.getWidget(TRADE_TITLE)).thenReturn(tradeTitle);
		inject(plugin, "client", client);

		plugin.trade.captureOtherOfferWhileMainOpen();
		assertNull(plugin.trade.pendingCounterpartyCombatLevel);
	}

	@Test
	public void gameTickPollsOnlyWhileMainScreenOpen() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		Widget grid = gridOf(new int[]{995, 5000});
		Widget title = titleOf("Trading With: Bob");
		when(client.getWidget(MAIN_OTHER_OFFER)).thenReturn(grid);
		when(client.getWidget(TRADE_TITLE)).thenReturn(title);
		inject(plugin, "client", client);

		plugin.onGameTick(mock(GameTick.class));
		assertNull("no capture while main screen closed", plugin.trade.pendingTradeReceived);

		plugin.trade.tradeMainOpen = true;
		plugin.onGameTick(mock(GameTick.class));
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> recv = (List<Map<String, Object>>) plugin.trade.pendingTradeReceived;
		assertEquals(1, recv.size());
		assertEquals(995, recv.get(0).get("id"));
	}

	@Test
	public void mainScreenCaptureNotOverwrittenByConfirmTextSummary() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		plugin.trade.tradeMainOpen = true;
		plugin.trade.pendingTradeReceived = itemList(20997, 3);
		plugin.trade.pendingCounterparty = "Partner Two";
		Client client = mock(Client.class);
		Widget textOnly = mock(Widget.class);
		when(textOnly.getItemId()).thenReturn(-1);
		when(textOnly.getText()).thenReturn("Lots!");
		when(client.getWidget(CONFIRM_RECEIVE)).thenReturn(textOnly);
		when(client.getItemContainer(90)).thenReturn(null);
		inject(plugin, "client", client);

		plugin.handleActivityWidgetLoaded(TRADE_CONFIRM_GROUP);

		assertFalse("polling stopped at confirm", (boolean) plugin.trade.tradeMainOpen);
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> recv = (List<Map<String, Object>>) plugin.trade.pendingTradeReceived;
		assertEquals("main-screen items preserved", 1, recv.size());
		assertEquals(20997, recv.get(0).get("id"));
		assertNull("partner title is never read", plugin.trade.pendingCounterparty);
		assertNull("no text fallback when items already captured", plugin.trade.pendingReceivedText);
	}

	@Test
	public void lastPollOfTheGridWinsAndAMissingGridReadsNothing() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		plugin.trade.tradeMainOpen = true;
		Client client = mock(Client.class);
		Widget title = titleOf("Trading With: Bob");
		Widget empty1 = gridOf();
		Widget full = gridOf(new int[]{11832, 1});
		when(client.getWidget(TRADE_TITLE)).thenReturn(title);
		when(client.getWidget(MAIN_OTHER_OFFER))
			.thenReturn(empty1)
			.thenReturn(full)
			.thenReturn(null);
		inject(plugin, "client", client);

		plugin.trade.captureOtherOfferWhileMainOpen();
		assertEquals("an empty grid is an empty offer", List.of(), plugin.trade.pendingTradeReceived);
		plugin.trade.captureOtherOfferWhileMainOpen();
		plugin.trade.captureOtherOfferWhileMainOpen();
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> recv = (List<Map<String, Object>>) plugin.trade.pendingTradeReceived;
		assertEquals("a missing grid keeps the last read", 1, recv.size());
		assertEquals(11832, recv.get(0).get("id"));
	}

	@Test
	public void anOfferTakenBackBeforeConfirmIsNotReceived() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		Widget full = gridOf(new int[]{11832, 1}, new int[]{995, 5000});
		Widget smaller = gridOf(new int[]{995, 5000});
		Widget empty = gridOf();
		when(client.getWidget(MAIN_OTHER_OFFER)).thenReturn(full).thenReturn(smaller).thenReturn(empty);
		when(client.getItemContainer(90)).thenReturn(null);
		inject(plugin, "client", client);

		plugin.handleActivityWidgetLoaded(TRADE_MAIN_GROUP);
		plugin.trade.captureOtherOfferWhileMainOpen();
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> recv = (List<Map<String, Object>>) plugin.trade.pendingTradeReceived;
		assertEquals(1, recv.size());
		assertEquals(995, recv.get(0).get("id"));
		plugin.trade.captureOtherOfferWhileMainOpen();
		plugin.handleActivityWidgetLoaded(TRADE_CONFIRM_GROUP);
		plugin.trade.pendingTradeGiven = itemList(995, 1);
		plugin.trade.emitTradeEvent();

		assertEquals("received[] is the offer at confirm", List.of(), plugin.events.pendingEvents.get(0).get("received"));
	}

	@Test
	public void resetClearsTradeMainOpen() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		plugin.trade.tradeMainOpen = true;
		plugin.trade.resetTradeState();
		assertFalse((boolean) plugin.trade.tradeMainOpen);
	}

	private static List<Map<String, Object>> itemList(int id, int qty)
	{
		List<Map<String, Object>> l = new ArrayList<>();
		Map<String, Object> mm = new java.util.LinkedHashMap<>();
		mm.put("id", id);
		mm.put("qty", qty);
		l.add(mm);
		return l;
	}
}
