package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.client;
import static com.osrsbestinslot.export.TestPlugins.container;
import static com.osrsbestinslot.export.TestPlugins.groundTakeAt;
import static com.osrsbestinslot.export.TestPlugins.menu;
import static com.osrsbestinslot.export.TestPlugins.onConfig;
import static com.osrsbestinslot.export.TestPlugins.setInventory;
import static com.osrsbestinslot.export.TestPlugins.tick;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.InventoryID;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.Player;
import net.runelite.api.Varbits;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.MenuOptionClicked;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class NarrowRuleProbeTest
{
	private static final int COINS = 995;
	private static final int POT = 1931;
	private static final int TILE_X = 3210;
	private static final int TILE_Y = 3420;

	@Test
	public void f1_singleTakeLargerUnrelatedGainReportsUnknown() throws Exception
	{
		assertEquals("F1: a 1,500-coin sale is not a 1,200-coin pile (single click)",
			"unknown", singleTakeThenGain(1500));
	}

	@Test
	public void f1b_singleTakeExactDoubleGainReportsUnknown() throws Exception
	{
		assertEquals("F1b: 2,400 is not one 1,200-coin pile", "unknown", singleTakeThenGain(2400));
	}

	@Test
	public void f1_control_smallerUnrelatedGainReportsUnknown() throws Exception
	{
		assertEquals("control: 700 is refused", "unknown", singleTakeThenGain(700));
	}

	@Test
	public void f1_control_theExactPileSizeStillAttributes() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 1200);
		dropItemAt(plugin, COINS, 1200, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		tick(plugin, 151);
		plugin.onItemDespawned(despawn(COINS, 1200, TILE_X, TILE_Y, 0));
		tick(plugin, 153);
		setInventory(plugin, COINS, 1200);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 165);
		plugin.onGameTick(null);
		assertEquals("an exact-size recovery on a lone Take is still ours",
			"self_pickup", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	private static String singleTakeThenGain(int gain) throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 1200);
		dropItemAt(plugin, COINS, 1200, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		tick(plugin, 151);
		plugin.onItemDespawned(despawn(COINS, 1200, TILE_X, TILE_Y, 0));
		tick(plugin, 153);
		setInventory(plugin, COINS, gain);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 165);
		plugin.onGameTick(null);
		return String.valueOf(onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void f2_sixTickWalkReportsUnknown() throws Exception
	{
		assertEquals("walk 6", "unknown", walkAndRecover(6));
	}

	@Test
	public void f2_control_fiveTickWalkIsSelfPickup() throws Exception
	{
		assertEquals("walk 5", "self_pickup", walkAndRecover(5));
	}

	private static String walkAndRecover(int walk) throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 150 + walk);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 150 + walk + 10);
		plugin.onGameTick(null);
		return String.valueOf(onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void f2b_containerChangeDuringWalkMustNotPublishOwnRecoveryAsRemovedEarly() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 156);
		setInventory(plugin, COINS, 5);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 158);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, COINS, 5, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 170);
		plugin.onGameTick(null);

		assertEquals("F2b: our own recovery is never `somebody else took it`",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
		assertEquals("F2b: no pickup row may be fabricated from an expired Take",
			0, eventsOfType(plugin, "pickup").size());
	}

	@Test
	public void f3_staleSameTileTakeReportsUnknown() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 200);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 203);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 215);
		plugin.onGameTick(null);

		assertEquals("F3: two armed Takes cannot prove which one landed",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void f3_control_freshTakeAloneIsSelfPickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 200);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 203);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 215);
		plugin.onGameTick(null);

		assertEquals("control", "self_pickup", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void f3b_staleTakeFabricatesNoPickupRowFromALaterUnrelatedGain() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 1000);
		dropItemAt(plugin, COINS, 1000, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		tick(plugin, 405);
		plugin.onItemDespawned(despawn(COINS, 1000, TILE_X, TILE_Y, 0));
		tick(plugin, 420);
		plugin.onGameTick(null);
		tick(plugin, 900);
		setInventory(plugin, COINS, 250);
		plugin.onItemContainerChanged(invChanged(plugin));

		assertEquals("F3b: no pickup happened, so no pickup row may exist",
			0, eventsOfType(plugin, "pickup").size());
		assertEquals("F3b: a Take of ours named this pile, so its timer expiry is not assertable",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void f5_staleMergedRecordNeverLabelsAnotherPlayersLaterCollection() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 1200);
		standAt(plugin, TILE_X, TILE_Y);
		tick(plugin, 100);
		plugin.onMenuOptionClicked(menu("Drop", "", COINS));
		setInventory(plugin, COINS, 200);
		plugin.onItemSpawned(new net.runelite.api.events.ItemSpawned(
			tile(TILE_X, TILE_Y, 0), tileItem(COINS, 1000, 400)));
		tick(plugin, 101);
		plugin.onMenuOptionClicked(menu("Drop", "", COINS));
		setInventory(plugin);
		plugin.onItemQuantityChanged(new net.runelite.api.events.ItemQuantityChanged(
			tileItem(COINS, 1200, 401), tile(TILE_X, TILE_Y, 0), 1000, 1200));
		assertEquals("one real stack is tracked twice", 2, plugin.piles.groundDrops.size());

		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		tick(plugin, 152);
		plugin.onItemDespawned(despawn(COINS, 1200, TILE_X, TILE_Y, 0));
		setInventory(plugin, COINS, 1200);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 160);
		plugin.onGameTick(null);
		assertEquals("first removal is unattributable", "unknown",
			onlyEvent(plugin, "ground_removed").get("cause"));

		tick(plugin, 550);
		plugin.onMenuOptionClicked(menu("Drop", "", COINS));
		setInventory(plugin, COINS, 400);
		plugin.onItemSpawned(new net.runelite.api.events.ItemSpawned(
			tile(TILE_X, TILE_Y, 0), tileItem(COINS, 800, 850)));
		tick(plugin, 560);
		plugin.onItemDespawned(despawn(COINS, 800, TILE_X, TILE_Y, 0));
		tick(plugin, 570);
		plugin.onGameTick(null);

		List<Map<String, Object>> all = eventsOfType(plugin, "ground_removed");
		Map<String, Object> second = all.get(all.size() - 1);
		assertNotEquals("F5: another player's collection 10 ticks after the drop is not a timer expiry",
			"despawn_timer", second.get("cause"));
		assertEquals("F5: nor is it ours", "unknown", second.get("cause"));
	}

	@Test
	public void f6_sameTileOtherPlayerFirstThenOurs_bothUnknown() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 2);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 101, 401, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 151);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 152);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 170);
		plugin.onGameTick(null);
		List<Map<String, Object>> all = eventsOfType(plugin, "ground_removed");
		assertEquals(2, all.size());
		for (Map<String, Object> r : all)
		{
			assertEquals("F6: two piles on one tile are both unknown: " + all,
				"unknown", r.get("cause"));
		}
	}

	@Test
	public void aGainThatLandsWhileThePileStaysOnTheGroundIsNeverASelfPickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 0);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 152);
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 160);
		plugin.onGameTick(null);
		assertEquals("the pile is still on the ground, so nothing was recovered",
			1, plugin.piles.groundDrops.size());
		tick(plugin, 350);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 360);
		plugin.onGameTick(null);
		assertEquals("a pile collected 198 ticks after the gain is unknown, never ours",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aPileThatOutlivesAProvisionalMarkAndTimesOutIsNeverASelfPickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 0);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 152);
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 400);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 410);
		Map<String, Object> row = onlyEvent(plugin, "ground_removed");
		assertNotEquals("a pile that lived its full timer was not recovered by us",
			"self_pickup", row.get("cause"));
		assertEquals("nor can we say nobody took it: a matching gain did land in the window",
			"unknown", row.get("cause"));
	}

	@Test
	public void aRecoveryWhoseDespawnLandsInTheSameTickStillAttributes() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 0);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 152);
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 160);
		plugin.onGameTick(null);
		assertEquals("control: the ordinary recovery still attributes",
			"self_pickup", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aPileThatReachesItsOwnDeadlineRecoversItsTimerEvidence() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 0);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(widgetTake("Pot", POT));
		tick(plugin, 160);
		setInventory(plugin, COINS, 5);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 400);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 410);
		plugin.onGameTick(null);
		assertEquals("300 ticks on the ground with the Take long gone is a timer expiry",
			"despawn_timer", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aTakeThatExpiredWithThePileStillOnTheGroundStaysUnknown() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 0);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 160);
		setInventory(plugin, COINS, 5);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 250);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 260);
		plugin.onGameTick(null);
		assertEquals("a removal before the deadline stays unknown, never removed_early",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void controlAnEarlyRemovalWithNoTakeOfOursStillReadsEarly() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 0);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 250);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 260);
		plugin.onGameTick(null);
		assertEquals("control: the early-removal label still works",
			"removed_early", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aLiveTakeAtTheDeadlineStillCostsTheTimerEvidence() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 0);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 398);
		plugin.onMenuOptionClicked(widgetTake("Pot", POT));
		tick(plugin, 400);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		for (int t = 401; t <= 410; t++)
		{
			tick(plugin, t);
			plugin.onGameTick(null);
		}
		assertEquals("a Take still in flight at the deadline leaves the pile unknown",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void theTimerFloorStillRefusesAnImplausiblyFastExpiry() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 0);
		dropItemAt(plugin, POT, 1, 100, 110, TILE_X, TILE_Y);
		tick(plugin, 101);
		plugin.onMenuOptionClicked(widgetTake("Pot", POT));
		tick(plugin, 108);
		setInventory(plugin, COINS, 5);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 110);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 120);
		plugin.onGameTick(null);
		assertEquals("ten ticks on the ground is not a three hundred tick timer",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aWrongSizeGainInsideTheWindowLeavesThePileUnknownButStillLogsThePickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 1200);
		dropItemAt(plugin, COINS, 1200, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		tick(plugin, 151);
		plugin.onItemDespawned(despawn(COINS, 1200, TILE_X, TILE_Y, 0));
		tick(plugin, 153);
		setInventory(plugin, COINS, 700);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 165);
		plugin.onGameTick(null);
		assertEquals("the other player's pile is never ours",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
		assertEquals("the pickup row records the gain that really arrived",
			1, eventsOfType(plugin, "pickup").size());
		assertEquals("and carries its true size",
			Long.valueOf(700), eventsOfType(plugin, "pickup").get(0).get("qty"));
	}

	@Test
	public void aRecoveryAfterASevenTickWalkAtTheDeadlineIsNeverATimerExpiry() throws Exception
	{
		assertEquals("we took it after a long walk; 'nobody took it' is false",
			"unknown", walkThenRecoverAt(391, 398));
	}

	@Test
	public void aRecoveryAfterASixTickWalkAtTheDeadlineIsNeverATimerExpiry() throws Exception
	{
		assertEquals("unknown", walkThenRecoverAt(392, 398));
	}

	@Test
	public void aRecoveryAfterALongWalkExactlyOnTheDeadlineIsNeverATimerExpiry() throws Exception
	{
		assertEquals("unknown", walkThenRecoverAt(393, 400));
	}

	@Test
	public void aRecoveryAfterAShortWalkAtTheDeadlineStillAttributes() throws Exception
	{
		assertEquals("self_pickup", walkThenRecoverAt(393, 398));
	}

	private static String walkThenRecoverAt(int clickTick, int removeTick) throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 0);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, clickTick);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, removeTick);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		for (int t = removeTick + 1; t <= removeTick + 12; t++)
		{
			tick(plugin, t);
			plugin.onGameTick(null);
		}
		return String.valueOf(onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aTakePrunedInsideTheParkedWindowStillCostsTheTimerEvidence() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 0);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 396);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 398);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 402);
		setInventory(plugin, COINS, 5);
		plugin.onItemContainerChanged(invChanged(plugin));
		for (int t = 403; t <= 410; t++)
		{
			tick(plugin, t);
			plugin.onGameTick(null);
		}
		assertEquals("a Take clicked two ticks before the collection still explains the removal",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aBackwardsTickCounterWithdrawsAProvisionalMark() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 0);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 152);
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 160);
		plugin.onGameTick(null);
		assertEquals("the pile really is still on the ground", 1, plugin.piles.groundDrops.size());
		tick(plugin, 120);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 121);
		plugin.onGameTick(null);
		assertEquals("the pile outlived the gain; a backwards clock must not keep the claim",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void docACollectionOneTickAfterAProvisionalMarkStillReadsSelfPickup() throws Exception
	{
		assertEquals("pinned as current behaviour, not endorsed as certain",
			"self_pickup", markThenRemoveAt(153));
	}

	@Test
	public void docACollectionTwoTicksAfterAProvisionalMarkStillReadsSelfPickup() throws Exception
	{
		assertEquals("self_pickup", markThenRemoveAt(154));
	}

	@Test
	public void aCollectionThreeTicksAfterAProvisionalMarkIsWithdrawn() throws Exception
	{
		assertEquals("unknown", markThenRemoveAt(155));
	}

	private static String markThenRemoveAt(int removeTick) throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 0);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 152);
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, removeTick);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, removeTick + 10);
		plugin.onGameTick(null);
		return String.valueOf(onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void docASecondRecoveryAfterAWithdrawnMarkReadsUnknown() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 0);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 152);
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 200);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 201);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, POT, 2);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 210);
		plugin.onGameTick(null);
		Map<String, Object> row = onlyEvent(plugin, "ground_removed");
		assertNotEquals("never names somebody else", "removed_early", row.get("cause"));
		assertNotEquals("never claims nobody took it", "despawn_timer", row.get("cause"));
		assertEquals("a lost label, pinned as current behaviour", "unknown", row.get("cause"));
	}

	private static MenuOptionClicked widgetTake(String name, int itemId)
	{
		MenuOptionClicked m = mock(MenuOptionClicked.class);
		when(m.getMenuOption()).thenReturn("Take");
		when(m.getMenuTarget()).thenReturn("<col=ff9040>" + name);
		when(m.getItemId()).thenReturn(itemId);
		when(m.getId()).thenReturn(3);
		when(m.getMenuAction()).thenReturn(net.runelite.api.MenuAction.CC_OP);
		return m;
	}

	private static void standAt(AccountConnectPlugin plugin, int x, int y) throws Exception
	{
		when(client(plugin).getLocalPlayer().getWorldLocation()).thenReturn(new WorldPoint(x, y, 0));
	}

	private static void dropItemAt(AccountConnectPlugin plugin, int item, int qty, int atTick,
		int despawnTick, int x, int y, int... remaining) throws Exception
	{
		standAt(plugin, x, y);
		tick(plugin, atTick);
		plugin.onMenuOptionClicked(menu("Drop", "", item));
		setInventory(plugin, remaining);
		plugin.onItemSpawned(new net.runelite.api.events.ItemSpawned(
			tile(x, y, 0), tileItem(item, qty, despawnTick)));
	}

	private static net.runelite.api.events.ItemDespawned despawn(int item, int qty, int x, int y, int plane)
	{
		return new net.runelite.api.events.ItemDespawned(tile(x, y, plane), tileItem(item, qty, 0));
	}

	private static net.runelite.api.Tile tile(int x, int y, int plane)
	{
		net.runelite.api.Tile t = mock(net.runelite.api.Tile.class);
		when(t.getWorldLocation()).thenReturn(new WorldPoint(x, y, plane));
		return t;
	}

	private static net.runelite.api.TileItem tileItem(int id, int qty, int despawnTick)
	{
		net.runelite.api.TileItem it = mock(net.runelite.api.TileItem.class);
		when(it.getId()).thenReturn(id);
		when(it.getQuantity()).thenReturn(qty);
		when(it.getDespawnTime()).thenReturn(despawnTick);
		when(it.getOwnership()).thenReturn(net.runelite.api.TileItem.OWNERSHIP_SELF);
		return it;
	}

	private static AccountConnectPlugin newPlugin(int... idQtyPairs) throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		Player player = mock(Player.class);
		ItemContainer inv0 = container(idQtyPairs);
		when(client.getItemContainer(InventoryID.INVENTORY)).thenReturn(inv0);
		when(client.getVarbitValue(Varbits.IN_WILDERNESS)).thenReturn(0);
		when(client.getTickCount()).thenReturn(100);
		net.runelite.api.WorldView wv = mock(net.runelite.api.WorldView.class);
		when(wv.getBaseX()).thenReturn(0);
		when(wv.getBaseY()).thenReturn(0);
		when(client.getTopLevelWorldView()).thenReturn(wv);
		when(client.getLocalPlayer()).thenReturn(player);
		when(player.getWorldLocation()).thenReturn(new WorldPoint(TILE_X, TILE_Y, 0));
		inject(plugin, "client", client);
		return plugin;
	}

	private static net.runelite.api.events.ItemContainerChanged invChanged(AccountConnectPlugin plugin)
		throws Exception
	{
		ItemContainer inv = client(plugin).getItemContainer(InventoryID.INVENTORY);
		return new net.runelite.api.events.ItemContainerChanged(InventoryID.INVENTORY.getId(), inv);
	}

	private static List<Map<String, Object>> eventsOfType(AccountConnectPlugin plugin, String type)
	{
		List<Map<String, Object>> out = new ArrayList<>();
		for (Map<String, Object> e : plugin.events.pendingEvents)
		{
			if (type.equals(e.get("type")))
			{
				out.add(e);
			}
		}
		return out;
	}

	private static Map<String, Object> onlyEvent(AccountConnectPlugin plugin, String type)
	{
		List<Map<String, Object>> all = eventsOfType(plugin, type);
		assertEquals("expected exactly one " + type + " event, got " + all, 1, all.size());
		return all.get(0);
	}

	private static void inject(Object target, String field, Object value) throws Exception
	{
		Field f = AccountConnectPlugin.class.getDeclaredField(field);
		f.setAccessible(true);
		f.set(target, value);
	}
}
