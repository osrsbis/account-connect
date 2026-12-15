package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.inject;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ArrayList;
import net.runelite.api.ChatMessageType;
import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GrandExchangeOfferChanged;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.events.WidgetClosed;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class EventLogTest
{
	private static void resolveStorePendingOnInventoryChange(StoreTools store, long coinsAfter, int currentTick)
	{
		resolveStorePendingOnInventoryChange(store, coinsAfter, StoreTools.UNKNOWN_ITEM_COUNT, currentTick);
	}

	private static void resolveStorePendingOnInventoryChange(StoreTools store, long coinsAfter, long itemAfter, int currentTick)
	{
		store.resolveStorePendingsOnInventoryChange(coinsAfter, id -> itemAfter, currentTick);
	}

	private static StoreTools.StorePending storePending(String type, int item, int qty, long coinsBefore, int tick,
		boolean ambiguous)
	{
		return new StoreTools.StorePending(type, item, qty, coinsBefore, StoreTools.UNKNOWN_ITEM_COUNT, tick, ambiguous, false);
	}

	private static StoreTools.StorePending storePending(String type, int item, int qty, long coinsBefore, long itemBefore,
		int tick, boolean ambiguous, boolean qtyMerged)
	{
		return new StoreTools.StorePending(type, item, qty, coinsBefore, itemBefore, tick, ambiguous, qtyMerged);
	}

	private static final String TEST_TOKEN = "0123456789abcdef0123456789abcdef";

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
	public void noTokenEmitIsNoOp() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", new AccountConnectConfig() {
});
		plugin.events.emitEvent("login", null);
		assertTrue("no token must buffer nothing", plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void emitBuffersOwnAccountEvent() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		inject(plugin, "activeRsn", "Player One");
		inject(plugin, "activeHash", "12345");
		plugin.events.emitEvent("login", null);

		assertEquals(1, plugin.events.pendingEvents.size());
		Map<String, Object> ev = plugin.events.pendingEvents.get(0);
		assertEquals("login", ev.get("type"));
		assertEquals("Player One", ev.get("rsn"));
		assertEquals("12345", ev.get("account_hash"));
		assertTrue("ts must be stamped", ((Long) ev.get("ts")) > 0L);
	}

	@Test
	public void emitMergesExtraFields() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Map<String, Object> fields = new LinkedHashMap<>();
		fields.put("session_ms", 4200L);
		plugin.events.emitEvent("logout", fields);
		assertEquals(4200L, plugin.events.pendingEvents.get(0).get("session_ms"));
	}

	@Test
	public void trackLogoutEmitsDurationAndEndsSession() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		inject(plugin, "activeRsn", "Player Two");
		inject(plugin, "activeHash", "999");
		plugin.session.sessionActive = true;
		plugin.session.sessionStartMillis = System.currentTimeMillis() - 1500L;

		plugin.session.trackLogout();
		assertEquals(1, plugin.events.pendingEvents.size());
		Map<String, Object> ev = plugin.events.pendingEvents.get(0);
		assertEquals("logout", ev.get("type"));
		assertEquals("Player Two", ev.get("rsn"));
		assertTrue("session_ms should be >= elapsed", ((Long) ev.get("session_ms")) >= 1500L);

		plugin.session.trackLogout();
		assertEquals("logout must fire once per session", 1, plugin.events.pendingEvents.size());
	}

	@Test
	public void bufferIsBounded() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		for (int i = 0; i < 600; i++)
		{
			plugin.events.emitEvent("level_up", null);
		}
		assertEquals("buffer must be capped at MAX_PENDING_EVENTS", 500, plugin.events.pendingEvents.size());
	}

	@Test
	public void gameMessageEmitsNothing() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		ChatMessage ev = mock(ChatMessage.class);
		when(ev.getType()).thenReturn(ChatMessageType.GAMEMESSAGE);
		when(ev.getMessage()).thenReturn("Oh dear, you are dead!");
		plugin.onChatMessage(ev);
		assertTrue("game chat must no longer be captured at all", plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void spamMessageEmitsNothing() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		ChatMessage ev = mock(ChatMessage.class);
		when(ev.getType()).thenReturn(ChatMessageType.SPAM);
		when(ev.getMessage()).thenReturn("You catch a harpoonfish!");
		plugin.onChatMessage(ev);
		assertTrue("spam chat must no longer be captured at all", plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void publicChatStillEmitsNothing() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		ChatMessage ev = mock(ChatMessage.class);
		when(ev.getType()).thenReturn(ChatMessageType.PUBLICCHAT);
		when(ev.getMessage()).thenReturn("buying gf");
		plugin.onChatMessage(ev);
		assertTrue("public/other-player chat must not be captured", plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void acceptedTradeStillEmitsTradeEventThroughOnChatMessage() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		inject(plugin, "client", mock(net.runelite.api.Client.class));
		inject(plugin, "drawManager", mock(net.runelite.client.ui.DrawManager.class));
		injectPendingTrade(plugin, "Bob");
		ChatMessage ev = mock(ChatMessage.class);
		when(ev.getType()).thenReturn(ChatMessageType.TRADE);
		when(ev.getMessage()).thenReturn("Accepted trade.");
		plugin.onChatMessage(ev);
		assertEquals("the accepted trade must still emit exactly one event", 1, plugin.events.pendingEvents.size());
		assertEquals("trade", plugin.events.pendingEvents.get(0).get("type"));
		assertNull(plugin.events.pendingEvents.get(0).get("counterparty"));
	}

	@Test
	public void declinedTradeChatEmitsNothing() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		ChatMessage ev = mock(ChatMessage.class);
		when(ev.getType()).thenReturn(ChatMessageType.TRADE);
		when(ev.getMessage()).thenReturn("Other player declined trade.");
		plugin.onChatMessage(ev);
		assertTrue("a declined trade emits no event", plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void jagexDropBroadcastEmitsNothing() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		ChatMessage ev = mock(ChatMessage.class);
		when(ev.getType()).thenReturn(ChatMessageType.GAMEMESSAGE);
		when(ev.getMessage()).thenReturn("SomeOtherPlayer received a drop: Abyssal lantern");
		plugin.onChatMessage(ev);
		assertTrue("other players' names must not be captured via broadcasts", plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void geFillEmitsOncePerTransition() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		GrandExchangeOffer offer = mock(GrandExchangeOffer.class);
		when(offer.getState()).thenReturn(GrandExchangeOfferState.BOUGHT);
		when(offer.getItemId()).thenReturn(20997);
		when(offer.getQuantitySold()).thenReturn(3);
		when(offer.getTotalQuantity()).thenReturn(3);
		when(offer.getPrice()).thenReturn(100L);
		when(offer.getSpent()).thenReturn(300L);
		GrandExchangeOfferChanged ev = mock(GrandExchangeOfferChanged.class);
		when(ev.getOffer()).thenReturn(offer);
		when(ev.getSlot()).thenReturn(2);

		plugin.onGrandExchangeOfferChanged(ev);
		plugin.onGrandExchangeOfferChanged(ev);

		assertEquals("GE terminal state should emit exactly once", 1, plugin.events.pendingEvents.size());
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("ge_buy", e.get("type"));
		assertEquals(Integer.valueOf(20997), e.get("item"));
	}

	@Test
	public void parseTrailingQtyParses()
	{
		assertEquals(10, OffBookPendings.parseTrailingQty("Sell 10"));
		assertEquals(50, OffBookPendings.parseTrailingQty("Buy 50"));
		assertEquals(1, OffBookPendings.parseTrailingQty("Buy"));
	}

	@Test
	public void storeClickArmsPendingAndDefersEmit() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		MenuOptionClicked ev = mock(MenuOptionClicked.class);
		when(ev.getMenuOption()).thenReturn("Sell 10");
		when(ev.getItemId()).thenReturn(1391);

		plugin.onMenuOptionClicked(ev);
		assertNull("no pending when shop closed", storePending(plugin));
		assertTrue("no store event when shop closed", plugin.events.pendingEvents.isEmpty());

		plugin.store.shopOpen = true;
		plugin.onMenuOptionClicked(ev);
		assertTrue("store click must defer emit to the inventory-change resolve", plugin.events.pendingEvents.isEmpty());
		StoreTools.StorePending p = storePending(plugin);
		assertNotNull("store click must arm a pending", p);
		assertEquals("store_sell", p.type);
		assertEquals(1391, p.item);
		assertEquals(10, p.qty);
	}

	@Test
	public void unresolvableItemIdArmsNothing() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		plugin.store.shopOpen = true;
		MenuOptionClicked ev = mock(MenuOptionClicked.class);
		when(ev.getMenuOption()).thenReturn("Buy 1");
		when(ev.getItemId()).thenReturn(-1);

		plugin.onMenuOptionClicked(ev);
		assertNull("an itemless store click must not arm a pending", storePending(plugin));
		assertTrue("an itemless store click must emit nothing", plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void unresolvableItemIdDoesNotClobberAnArmedPending() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		plugin.store.shopOpen = true;
		arm(plugin, storePending("store_buy", 4151, 1, 1000L, 5, false));
		MenuOptionClicked ev = mock(MenuOptionClicked.class);
		when(ev.getMenuOption()).thenReturn("Buy 1");
		when(ev.getItemId()).thenReturn(-1);

		plugin.onMenuOptionClicked(ev);
		StoreTools.StorePending p = storePending(plugin);
		assertNotNull("the real armed pending must survive an itemless click", p);
		assertEquals("the surviving pending must be the original", 4151, p.item);
	}

	@Test
	public void shopCloseFlushesAnUnresolvedPendingRatherThanDroppingIt() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		arm(plugin, storePending("store_buy", 4151, 1, 1000L, 5, false));

		plugin.onWidgetClosed(new WidgetClosed(300, 0, false));

		assertEquals("the transaction must still be reported", 1, plugin.events.pendingEvents.size());
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("store_buy", e.get("type"));
		assertEquals(4151, e.get("item"));
		assertEquals(1, e.get("qty"));
		assertFalse("a zero delta must never be reported as a price", e.containsKey("gp_total"));
		assertNull("pending consumed", storePending(plugin));
	}

	@Test
	public void shopCloseWithNoPendingEmitsNothing() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		plugin.store.flushStorePendingOnShopClose();
		assertEquals("no pending -> no event", 0, plugin.events.pendingEvents.size());
	}

	@Test
	public void resolveEmitsBuyWithExactDelta() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		arm(plugin, storePending("store_buy", 4151, 1, 1000L, 5, false));
		resolveStorePendingOnInventoryChange(plugin.store,700L, 6);
		assertEquals(1, plugin.events.pendingEvents.size());
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("store_buy", e.get("type"));
		assertEquals(4151, e.get("item"));
		assertEquals(1, e.get("qty"));
		assertEquals(300L, e.get("gp_total"));
		assertFalse("no unit average for a single item", e.containsKey("unit_price_gp"));
		assertNull("pending consumed after resolve", storePending(plugin));
	}

	@Test
	public void resolveEmitsSellWithUnitAverageWhenTheExecutedQuantityConfirmsTheClick() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		arm(plugin, storePending(
			"store_sell", 1391, 5, 200L, 5L, 5, false, false));
		resolveStorePendingOnInventoryChange(plugin.store,950L, 0L, 5);
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("store_sell", e.get("type"));
		assertEquals(750L, e.get("gp_total"));
		assertEquals(150L, e.get("unit_price_gp"));
	}

	@Test
	public void resolveOmitsUnitPriceWhenTheExecutedQuantityCannotBeMeasured() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		arm(plugin, storePending("store_sell", 1391, 5, 200L, 5, false));
		resolveStorePendingOnInventoryChange(plugin.store,950L, 5);
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals(750L, e.get("gp_total"));
		assertNull("no evidence is not confirmation", e.get("unit_price_gp"));
	}

	@Test
	public void singleClickPartialFillIsLabelledNotPriced() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		arm(plugin, storePending(
			"store_buy", 22660, 50, 26_207_203L, 0L, 5, false, false));
		resolveStorePendingOnInventoryChange(plugin.store,26_203_278L, 5L, 5);

		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("the measured coin movement, exact as always", 3_925L, e.get("gp_total"));
		assertEquals("the click's own quantity, for continuity with every historical row", 50, e.get("qty"));
		assertEquals("what the server actually moved", 5L, e.get("qty_executed"));
		assertEquals(Boolean.TRUE, e.get("qty_partial"));
		assertNull("78 gp/item was the fabrication this test exists to prevent", e.get("unit_price_gp"));
	}

	@Test
	public void resolvePartialFillUsesActualCoinsNotQtyGuess() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		arm(plugin, storePending("store_buy", 4151, 50, 100000L, 5, false));
		resolveStorePendingOnInventoryChange(plugin.store,97000L, 6);
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("gp_total must be the coins that actually moved", 3000L, e.get("gp_total"));
	}

	@Test
	public void stalePendingExpiresWithoutEmitting() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		arm(plugin, storePending("store_buy", 4151, 1, 1000L, 10, false));
		resolveStorePendingOnInventoryChange(plugin.store,50000L, 15);
		assertTrue("stale pending must emit nothing", plugin.events.pendingEvents.isEmpty());
		assertNull("stale pending must be cleared", storePending(plugin));
	}

	@Test
	public void shopCloseClearsStorePending() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		arm(plugin, storePending("store_buy", 4151, 1, 1000L, 5, false));
		WidgetClosed wc = new WidgetClosed(300, 0, false);
		plugin.onWidgetClosed(wc);
		assertNull("closing the shop must drop any armed pending", storePending(plugin));
	}

	@Test
	public void wrongSignDeltaOmitsPriceButKeepsItemQty() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		arm(plugin, storePending("store_buy", 4151, 1, 1000L, 5, false));
		resolveStorePendingOnInventoryChange(plugin.store,1200L, 6);
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals(4151, e.get("item"));
		assertEquals(1, e.get("qty"));
		assertFalse("must not emit a wrong-sign price", e.containsKey("gp_total"));
	}

	@Test
	public void ambiguousBatchedClicksOmitPrice() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		arm(plugin, storePending("store_buy", 4151, 1, 1000L, 5, true));
		resolveStorePendingOnInventoryChange(plugin.store,700L, 5);
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertFalse("same-tick batched clicks must omit gp_total", e.containsKey("gp_total"));
	}

	private static StoreTools.StorePending storePending(AccountConnectPlugin plugin)
	{
		assertTrue(plugin.store.storePendings.size() <= 1);
		return plugin.store.storePendings.isEmpty() ? null : plugin.store.storePendings.values().iterator().next();
	}

	private static void arm(AccountConnectPlugin plugin, StoreTools.StorePending p)
	{
		plugin.store.storePendings.put(p.item, p);
	}

	@Test
	public void tradeCounterpartyExcludedRegardlessOfGrant() throws Exception
	{
		AccountConnectPlugin pub = new AccountConnectPlugin();
		inject(pub, "config", onConfig());
		injectPendingTrade(pub, "Bob");
		pub.trade.emitTradeEvent();
		Map<String, Object> pe = pub.events.pendingEvents.get(0);
		assertEquals("trade", pe.get("type"));
		assertTrue("given items present", pe.containsKey("given"));
		assertNull("public artifact excludes the partner", pe.get("counterparty"));

		AccountConnectPlugin other = new AccountConnectPlugin();
		inject(other, "config", new AccountConnectConfig()
		{
			@Override public String linkToken() { return TEST_TOKEN; }
			@Override public String apiBaseUrl() { return "https://other.internal/api"; }
		});
		injectPendingTrade(other, "Bob");
		other.trade.emitTradeEvent();
		assertNull("another backend cannot widen this artifact", other.events.pendingEvents.get(0).get("counterparty"));
	}

	private static void injectPendingTrade(AccountConnectPlugin plugin, String counterparty) throws Exception
	{
		java.util.List<Map<String, Object>> given = new ArrayList<>();
		Map<String, Object> item = new LinkedHashMap<>();
		item.put("id", 20997);
		item.put("qty", 1);
		given.add(item);
		plugin.trade.pendingTradeGiven = given;
		plugin.trade.pendingCounterparty = counterparty;
	}
}
