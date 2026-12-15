package com.osrsbestinslot.export;

import java.lang.reflect.Field;
import java.util.Map;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class StoreResetTimerTest
{
	private static final long P = 60_000L;

	@Test
	public void countdownIsAPhaseNotAPerItemDuration()
	{
		long anchor = 1_000_000L;
		assertEquals("1s after a reset -> 59s left", 59_000L, StoreTools.msUntilNextReset(anchor, anchor + 1_000L));
		assertEquals("30s in -> 30s left", 30_000L, StoreTools.msUntilNextReset(anchor, anchor + 30_000L));
		assertEquals("58s in -> 2s left", 2_000L, StoreTools.msUntilNextReset(anchor, anchor + 58_000L));
	}

	@Test
	public void oneAnchorSurvivesManyCycles()
	{
		long anchor = 5_000_000L;
		assertEquals("into the 5th cycle, 40s elapsed", 20_000L,
			StoreTools.msUntilNextReset(anchor, anchor + (4 * P) + 40_000L));
		assertEquals("an hour later the phase still holds", 45_000L,
			StoreTools.msUntilNextReset(anchor, anchor + (60 * P) + 15_000L));
	}

	@Test
	public void exactTickYieldsAFullPeriodNotZero()
	{
		long anchor = 2_000_000L;
		assertEquals(P, StoreTools.msUntilNextReset(anchor, anchor));
		assertEquals(P, StoreTools.msUntilNextReset(anchor, anchor + P));
		assertEquals(P, StoreTools.msUntilNextReset(anchor, anchor + (7 * P)));
	}

	@Test
	public void unknownPhaseShowsNothing()
	{
		assertEquals("no anchor yet", 0L, StoreTools.msUntilNextReset(0L, 9_999_999L));
		assertEquals("negative anchor is not an anchor", 0L, StoreTools.msUntilNextReset(-1L, 9_999_999L));
		assertEquals("clock went backwards", 0L, StoreTools.msUntilNextReset(5_000L, 4_000L));
		assertFalse(StoreTools.resetPhaseKnown(0L));
		assertTrue(StoreTools.resetPhaseKnown(1L));
	}

	@Test
	public void theProbeIsFixedAtTheFirstSellAndNotReArmed() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		plugin.store.shopOpen = true;
		net.runelite.api.Client client = org.mockito.Mockito.mock(net.runelite.api.Client.class);
		inject(plugin, "client", client);

		plugin.onMenuOptionClicked(sellClick(111));
		plugin.onMenuOptionClicked(sellClick(999));

		assertEquals("the probe must remain the FIRST item sold", 111, probeItem(plugin));
	}



	@Test
	public void theTickReArmsTheCountdownWhenThePhaseIsKnownAndNoTimerIsUp() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		plugin.store.shopOpen = true;
		plugin.store.storeResetAnchorMs = System.currentTimeMillis();
		inject(plugin, "infoBoxManager", null);
		plugin.store.resetTimer = null;

		plugin.onGameTick(new net.runelite.api.events.GameTick());

		assertTrue("phase must still be known after the tick", StoreTools.resetPhaseKnown(plugin.store.storeResetAnchorMs));
		assertTrue("the tick must have attempted a re-arm", plugin.store.reArmAttempts > 0);
	}

	@Test
	public void theTickDoesNotReArmWhileACountdownIsAlreadyUp() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		plugin.store.shopOpen = true;
		plugin.store.storeResetAnchorMs = System.currentTimeMillis();
		plugin.store.resetTimer = org.mockito.Mockito.mock(
			net.runelite.client.ui.overlay.infobox.Timer.class);

		plugin.onGameTick(new net.runelite.api.events.GameTick());

		assertEquals("must not re-arm over a live countdown", 0, plugin.store.reArmAttempts);
	}

	@Test
	public void theTickDoesNotReArmOutsideAShopOrWithAnUnknownPhase() throws Exception
	{
		AccountConnectPlugin outside = plugin();
		outside.store.shopOpen = false;
		outside.store.storeResetAnchorMs = System.currentTimeMillis();
		outside.onGameTick(new net.runelite.api.events.GameTick());
		assertEquals("no re-arm outside a shop", 0, outside.store.reArmAttempts);

		AccountConnectPlugin unknown = plugin();
		unknown.store.shopOpen = true;
		unknown.store.storeResetAnchorMs = 0L;
		unknown.onGameTick(new net.runelite.api.events.GameTick());
		assertEquals("no re-arm with an unknown phase", 0, unknown.store.reArmAttempts);
	}

	@Test
	public void theItemWeSoldReachingZeroAnchorsTheClock() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		plugin.grants.serverStoreToolsEnabled = true;
		seedVisitWithProbe(plugin, 1191, new int[][]{{1191, 1}});
		long before = System.currentTimeMillis();

		plugin.store.handleShopStockChanged(shop(new int[][]{{550, 5}}));

		assertTrue("the sold item vanishing must anchor", anchor(plugin) >= before);
	}

	@Test
	public void theShopAbsorbingItsOwnDefaultStockDoesNotAnchor() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		plugin.grants.serverStoreToolsEnabled = true;
		seedVisit(plugin, new int[][]{{1931, 6}});

		plugin.store.handleShopStockChanged(shop(new int[][]{{1931, 5}}));

		assertEquals("6->5 is the shop normalising, not a tick", 0L, anchor(plugin));
	}

	@Test
	public void anotherPlayerBuyingOutALaterItemDoesNotAnchor() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		plugin.grants.serverStoreToolsEnabled = true;
		seedVisitWithProbe(plugin, 111, new int[][]{{111, 1}, {999, 3}});

		plugin.store.handleShopStockChanged(shop(new int[][]{{111, 1}}));

		assertEquals("another player clearing a later item is not a store tick", 0L, anchor(plugin));
	}

	@Test
	public void theProbeReachingZeroStillAnchorsInAMultiItemVisit() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		plugin.grants.serverStoreToolsEnabled = true;
		seedVisitWithProbe(plugin, 111, new int[][]{{111, 1}, {999, 3}});
		long before = System.currentTimeMillis();

		plugin.store.handleShopStockChanged(shop(new int[][]{{999, 3}}));

		assertTrue("the probe vanishing is still the tick", anchor(plugin) >= before);
	}

	@Test
	public void noProbeRecordedMeansNoAnchorFromAVanishingItem() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		plugin.grants.serverStoreToolsEnabled = true;
		seedVisitWithProbe(plugin, 0, new int[][]{{999, 3}});

		plugin.store.handleShopStockChanged(shop(new int[][]{{550, 5}}));

		assertEquals("no probe means no tick can be read from a vanishing item", 0L, anchor(plugin));
	}

	@Test
	public void anItemWeDidNotSellVanishingDoesNotAnchor() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		plugin.grants.serverStoreToolsEnabled = true;
		seedVisit(plugin, new int[][]{{1191, 1}});
		Field f = StoreTools.class.getDeclaredField("shopStock");
		f.setAccessible(true);
		@SuppressWarnings("unchecked")
		Map<Integer, Integer> st = (Map<Integer, Integer>) f.get(plugin.store);
		st.put(9999, 1);

		plugin.store.handleShopStockChanged(shop(new int[][]{{1191, 1}}));

		assertEquals("only our own sold item may anchor", 0L, anchor(plugin));
	}

	@Test
	public void anItemThatWasNeverInStockCannotVanish() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		plugin.grants.serverStoreToolsEnabled = true;
		seedVisit(plugin, new int[][]{{1191, 0}});

		plugin.store.handleShopStockChanged(shop(new int[][]{{550, 5}}));

		assertEquals("0->0 is not a disappearance", 0L, anchor(plugin));
	}

	@Test
	public void twoChangesOnePeriodApartAnchorTheClock()
	{
		long t = 1_000_000L;
		assertTrue(StoreTools.isPeriodAgreement(t, t + 60_000L));
	}

	@Test
	public void theToleranceCoversRealJitterAndNoMore()
	{
		long t = 1_000_000L;
		long tol = StoreTools.PERIOD_TOLERANCE_MS;
		assertTrue("at the edge, inside", StoreTools.isPeriodAgreement(t, t + 60_000L + tol));
		assertTrue("at the edge, early", StoreTools.isPeriodAgreement(t, t + 60_000L - tol));
		assertFalse("one ms past the edge", StoreTools.isPeriodAgreement(t, t + 60_000L + tol + 1));
		assertFalse("one ms early past the edge", StoreTools.isPeriodAgreement(t, t + 60_000L - tol - 1));
	}

	@Test
	public void ordinaryShopTrafficDoesNotAnchor()
	{
		long t = 1_000_000L;
		for (long gap : new long[]{600L, 1_800L, 2_400L, 9_000L, 15_000L, 30_000L, 45_000L, 120_000L})
		{
			assertFalse("a " + gap + "ms gap must not anchor",
				StoreTools.isPeriodAgreement(t, t + gap));
		}
	}

	@Test
	public void theFirstChangeOfAVisitCannotAnchor()
	{
		assertFalse(StoreTools.isPeriodAgreement(0L, 1_000_000L));
		assertFalse(StoreTools.isPeriodAgreement(-1L, 1_000_000L));
	}

	@Test
	public void aClockGoingBackwardsNeverAnchors()
	{
		assertFalse(StoreTools.isPeriodAgreement(2_000_000L, 1_000_000L));
		assertFalse("identical timestamps are not a period",
			StoreTools.isPeriodAgreement(1_000_000L, 1_000_000L));
	}

	@Test
	public void twoPeriodsIsNotOnePeriod()
	{
		long t = 1_000_000L;
		assertFalse(StoreTools.isPeriodAgreement(t, t + 120_000L));
		assertFalse(StoreTools.isPeriodAgreement(t, t + 180_000L));
	}

	@Test
	public void theContainerPathAnchorsOnlyOnPeriodAgreement() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		plugin.grants.serverStoreToolsEnabled = true;
		plugin.store.shopOpen = true;
		inject(plugin, "shopStock", new java.util.LinkedHashMap<Integer, Integer>());
		inject(plugin, "soldThisVisit", new java.util.LinkedHashSet<Integer>());

		plugin.store.handleShopStockChanged(shop(new int[][]{{1115, 10}, {1191, 2}}));
		assertEquals("the first reading must not anchor", 0L, anchor(plugin));

		plugin.store.handleShopStockChanged(shop(new int[][]{{1115, 9}, {1191, 1}}));
		assertEquals("one change is not a period", 0L, anchor(plugin));

		plugin.store.lastStockChangeMs = System.currentTimeMillis() - 60_000L;
		plugin.store.handleShopStockChanged(shop(new int[][]{{1115, 8}, {1191, 1}}));
		assertTrue("two changes one period apart must anchor", anchor(plugin) > 0);
	}

	@Test
	public void anUnchangedContainerIsNotAChangeAtAll() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		plugin.grants.serverStoreToolsEnabled = true;
		plugin.store.shopOpen = true;
		inject(plugin, "shopStock", new java.util.LinkedHashMap<Integer, Integer>());
		inject(plugin, "soldThisVisit", new java.util.LinkedHashSet<Integer>());
		plugin.store.handleShopStockChanged(shop(new int[][]{{1115, 10}}));

		long marker = System.currentTimeMillis() - 60_000L;
		plugin.store.lastStockChangeMs = marker;
		plugin.store.handleShopStockChanged(shop(new int[][]{{1115, 10}}));
		Field f = StoreTools.class.getDeclaredField("lastStockChangeMs");
		f.setAccessible(true);
		assertEquals("an unchanged read must not touch the chain", marker, f.getLong(plugin.store));
		assertEquals("and must not anchor", 0L, anchor(plugin));
	}

	private static net.runelite.api.events.MenuOptionClicked sellClick(int itemId)
	{
		net.runelite.api.events.MenuOptionClicked e =
			org.mockito.Mockito.mock(net.runelite.api.events.MenuOptionClicked.class);
		org.mockito.Mockito.when(e.getMenuOption()).thenReturn("Sell 1");
		org.mockito.Mockito.when(e.getItemId()).thenReturn(itemId);
		return e;
	}

	private static int probeItem(AccountConnectPlugin p) throws Exception
	{
		Field f = StoreTools.class.getDeclaredField("storeProbeItem");
		f.setAccessible(true);
		return f.getInt(p.store);
	}

	@Test
	public void everyExitPathRemovesTheTimer() throws Exception
	{
		for (String path : new String[]{"shutdown", "hop", "logout", "connection-lost"})
		{
			AccountConnectPlugin plugin = plugin();
			java.util.List<Object> boxes = new java.util.ArrayList<>();
			installInfoBoxManager(plugin, boxes);
			plugin.grants.serverStoreToolsEnabled = true;
			seedVisit(plugin, new int[][]{{111, 1}, {222, 1}});
			plugin.store.lastStockChangeMs = System.currentTimeMillis() - 60_000L;
			plugin.store.handleShopStockChanged(shop(new int[][]{{111, 0}, {222, 1}}));
			assertEquals(path + ": a reset should show the countdown", 1, boxes.size());

			switch (path)
			{
				case "shutdown":
					plugin.shutDown();
					break;
				default:
					net.runelite.api.events.GameStateChanged ev = new net.runelite.api.events.GameStateChanged();
					ev.setGameState("hop".equals(path) ? net.runelite.api.GameState.HOPPING
						: "logout".equals(path) ? net.runelite.api.GameState.LOGIN_SCREEN
						: net.runelite.api.GameState.CONNECTION_LOST);
					plugin.onGameStateChanged(ev);
					break;
			}
			assertEquals(path + ": the countdown must be removed", 0, boxes.size());
			assertEquals(path + ": the phase must be dropped too", 0L, anchor(plugin));
		}
	}

	@Test
	public void repeatedResetsDoNotAccumulateBoxes() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		java.util.List<Object> boxes = new java.util.ArrayList<>();
		installInfoBoxManager(plugin, boxes);
		plugin.grants.serverStoreToolsEnabled = true;
		for (int i = 0; i < 4; i++)
		{
			seedVisit(plugin, new int[][]{{111, 1}, {222, 1}});
			plugin.store.lastStockChangeMs = System.currentTimeMillis() - 60_000L;
			plugin.store.handleShopStockChanged(shop(new int[][]{{111, 0}, {222, 1}}));
		}
		assertEquals("four resets must leave exactly one box", 1, boxes.size());
	}

	@Test
	public void anUngrantedTokenGetsNoCountdown() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		java.util.List<Object> boxes = new java.util.ArrayList<>();
		installInfoBoxManager(plugin, boxes);
		seedVisit(plugin, new int[][]{{111, 1}, {222, 1}});
		plugin.store.lastStockChangeMs = System.currentTimeMillis() - 60_000L;

		plugin.store.handleShopStockChanged(shop(new int[][]{{111, 0}, {222, 1}}));

		assertEquals("an ungranted token must see no countdown", 0, boxes.size());
		assertTrue("but the phase is still tracked for when it IS granted", anchor(plugin) > 0);
	}

	@Test
	public void revokingTheGrantRemovesALiveCountdown() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		java.util.List<Object> boxes = new java.util.ArrayList<>();
		installInfoBoxManager(plugin, boxes);
		plugin.grants.serverStoreToolsEnabled = true;
		seedVisit(plugin, new int[][]{{111, 1}, {222, 1}});
		plugin.store.lastStockChangeMs = System.currentTimeMillis() - 60_000L;
		plugin.store.handleShopStockChanged(shop(new int[][]{{111, 0}, {222, 1}}));
		assertEquals("granted: countdown shows", 1, boxes.size());

		plugin.grants.applyServerPolicy(policyResponse("off"));

		assertEquals("revoked: countdown must be cleared", 0, boxes.size());
	}

	@Test
	public void theServerHeaderGrantsAndRevokesTheFeature() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		assertFalse("default is OFF", plugin.grants.storeToolsEnabled());
		plugin.grants.applyServerPolicy(policyResponse("on"));
		assertTrue("header on grants the feature", plugin.grants.storeToolsEnabled());
		plugin.grants.applyServerPolicy(policyResponse("off"));
		assertFalse("header off revokes it", plugin.grants.storeToolsEnabled());
	}

	@Test
	public void unrecognisedHeaderValuesDoNotGrantTheFeature() throws Exception
	{
		for (String v : new String[]{"", " ", "maybe", "allow", "yes", "2", "OFF"})
		{
			AccountConnectPlugin plugin = plugin();
			plugin.grants.applyServerPolicy(policyResponse(v));
			assertFalse("'" + v + "' must not grant store tools", plugin.grants.storeToolsEnabled());
		}
	}

	@Test
	public void anAbsentHeaderLeavesTheCurrentGrantAlone() throws Exception
	{
		AccountConnectPlugin plugin = plugin();
		plugin.grants.applyServerPolicy(policyResponse("on"));
		assertTrue(plugin.grants.storeToolsEnabled());
		plugin.grants.applyServerPolicy(policyResponse(null));
		assertTrue("an absent header must not silently revoke", plugin.grants.storeToolsEnabled());
	}

	@Test
	public void theGrantNeedsTheOfficialEndpointAndEndsWithTheLink() throws Exception
	{
		AccountConnectPlugin custom = new AccountConnectPlugin();
		inject(custom, "config", new AccountConnectConfig()
		{
			@Override public String linkToken() { return "0123456789abcdef0123456789abcdef"; }
			@Override public String apiBaseUrl() { return "https://example.invalid/api"; }
		});
		custom.grants.applyServerPolicy(policyResponse("on"));
		assertFalse("a custom API base cannot turn the overlays on", custom.grants.storeToolsEnabled());

		AccountConnectPlugin plugin = plugin();
		plugin.grants.applyServerPolicy(policyResponse("on"));
		assertTrue(plugin.grants.storeToolsEnabled());
		net.runelite.client.events.ConfigChanged change = new net.runelite.client.events.ConfigChanged();
		change.setGroup(AccountConnectPlugin.CONFIG_GROUP); change.setKey("linkToken");
		change.setOldValue("0123456789abcdef0123456789abcdef"); change.setNewValue("ffffffffffffffffffffffffffffffff");
		plugin.onConfigChanged(change);
		assertFalse("another link does not inherit the grant", plugin.grants.storeToolsEnabled());
	}

	private static okhttp3.Response policyResponse(String storeTools)
	{
		okhttp3.Response.Builder b = new okhttp3.Response.Builder()
			.request(new okhttp3.Request.Builder().url("https://example.invalid/x").build())
			.protocol(okhttp3.Protocol.HTTP_1_1)
			.code(200)
			.message("OK");
		if (storeTools != null)
		{
			b.header("X-Store-Tools", storeTools);
		}
		return b.build();
	}

	private static void installInfoBoxManager(AccountConnectPlugin plugin, java.util.List<Object> boxes) throws Exception
	{
		net.runelite.client.ui.overlay.infobox.InfoBoxManager m =
			org.mockito.Mockito.mock(net.runelite.client.ui.overlay.infobox.InfoBoxManager.class);
		org.mockito.Mockito.doAnswer(inv -> { boxes.add(inv.getArgument(0)); return null; })
			.when(m).addInfoBox(org.mockito.Mockito.any());
		org.mockito.Mockito.doAnswer(inv -> { boxes.remove(inv.getArgument(0)); return null; })
			.when(m).removeInfoBox(org.mockito.Mockito.any());
		inject(plugin, "infoBoxManager", m);
	}

	private static AccountConnectPlugin plugin() throws Exception
	{
		AccountConnectPlugin p = new AccountConnectPlugin();
		inject(p, "config", new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return "0123456789abcdef0123456789abcdef";
			}
		});
		return p;
	}

	private static void seedVisitWithProbe(AccountConnectPlugin p, int probe, int[][] stock) throws Exception
	{
		seedVisit(p, stock);
		p.store.storeProbeItem = probe;
	}

	private static void seedVisit(AccountConnectPlugin p, int[][] stock) throws Exception
	{
		java.util.Set<Integer> sold = new java.util.LinkedHashSet<>();
		java.util.Map<Integer, Integer> base = new java.util.LinkedHashMap<>();
		for (int[] pair : stock)
		{
			sold.add(pair[0]);
			base.put(pair[0], pair[1]);
		}
		inject(p, "soldThisVisit", sold);
		inject(p, "shopStock", base);
	}

	private static net.runelite.api.ItemContainer shop(int[][] pairs)
	{
		net.runelite.api.ItemContainer c = org.mockito.Mockito.mock(net.runelite.api.ItemContainer.class);
		net.runelite.api.Item[] items = new net.runelite.api.Item[pairs.length];
		for (int i = 0; i < pairs.length; i++)
		{
			items[i] = new net.runelite.api.Item(pairs[i][0], pairs[i][1]);
		}
		org.mockito.Mockito.when(c.getItems()).thenReturn(items);
		return c;
	}

	private static long anchor(AccountConnectPlugin p) throws Exception
	{
		Field f = StoreTools.class.getDeclaredField("storeResetAnchorMs");
		f.setAccessible(true);
		return f.getLong(p.store);
	}

	private static void inject(AccountConnectPlugin plugin, String name, Object value) throws Exception
	{
		Object on = plugin;
		Field f;
		try
		{
			f = AccountConnectPlugin.class.getDeclaredField(name);
		}
		catch (NoSuchFieldException moved)
		{
			f = StoreTools.class.getDeclaredField(name);
			on = plugin.store;
		}
		f.setAccessible(true);
		f.set(on, value);
	}
}
