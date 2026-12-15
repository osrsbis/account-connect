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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.GameState;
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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class GroundRemovalTest
{
	private static final int CHAPS = 2495;
	private static final int DIAMOND = 1617;
	private static final int COINS = 995;
	private static final int POT = 1931;
	private static final int TILE_X = 3210;
	private static final int TILE_Y = 3420;

	@Test
	public void droppedItemRemovedBeforeItsDeadlineIsEarlyAndNamesNobody() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, 300);
		assertEquals("the pile must be tracked", 1, plugin.piles.groundDrops.size());

		tick(plugin, 140);
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X, TILE_Y, 0));

		Map<String, Object> ev = onlyEvent(plugin, "ground_removed");
		assertEquals("removed_early", ev.get("cause"));
		assertEquals("UNKNOWN", ev.get("recipient"));
		assertEquals(CHAPS, ev.get("item"));
		assertEquals(40, ev.get("ticks_on_ground"));
		assertTrue("a removal must never name a taker",
			!String.valueOf(ev).toLowerCase().contains("counterparty"));
		assertEquals("the pile is no longer tracked", 0, plugin.piles.groundDrops.size());
	}

	@Test
	public void earlyRemovalRecordsWhoStoodOnThePile() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 25_000_000);
		dropItem(plugin, COINS, 25_000_000, 100, 300);
		Player onPile = mockPlayer("Taker", TILE_X, TILE_Y, 92);
		Player bystander = mockPlayer("Passer", TILE_X + 2, TILE_Y, 3);
		List<Player> players = new ArrayList<>();
		players.add(onPile);
		players.add(bystander);
		when(client(plugin).getPlayers()).thenReturn(players);

		tick(plugin, 103);
		plugin.onItemDespawned(despawn(COINS, 25_000_000, TILE_X, TILE_Y, 0));

		Map<String, Object> ev = onlyEvent(plugin, "ground_removed");
		assertEquals("removed_early", ev.get("cause"));
		assertEquals("the plugin still never names the taker", "UNKNOWN", ev.get("recipient"));
		assertNull("public event excludes other-player candidates", ev.get("taken_by_candidates"));
	}

	@Test
	public void earlyRemovalWithNobodyAroundCarriesNoCandidates() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, 300);
		tick(plugin, 140);
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X, TILE_Y, 0));
		Map<String, Object> ev = onlyEvent(plugin, "ground_removed");
		assertEquals("removed_early", ev.get("cause"));
		assertNull(ev.get("taken_by_candidates"));
	}

	@Test
	public void timerRemovalNeverCarriesCandidates() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, 300);
		List<Player> players = new ArrayList<>();
		players.add(mockPlayer("Idler", TILE_X, TILE_Y, 50));
		when(client(plugin).getPlayers()).thenReturn(players);
		tick(plugin, 300);
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X, TILE_Y, 0));
		Map<String, Object> ev = onlyEvent(plugin, "ground_removed");
		assertEquals("despawn_timer", ev.get("cause"));
		assertNull(ev.get("taken_by_candidates"));
	}

	private static Player mockPlayer(String name, int x, int y, int cb)
	{
		Player p = mock(Player.class);
		when(p.getName()).thenReturn(name);
		when(p.getWorldLocation()).thenReturn(new WorldPoint(x, y, 0));
		when(p.getCombatLevel()).thenReturn(cb);
		return p;
	}

	@Test
	public void removalAtTheDespawnDeadlineIsTheTimer() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, 300);
		tick(plugin, 300);
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X, TILE_Y, 0));
		assertEquals("despawn_timer", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void selfPickupExplainsItsOwnRemoval() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(DIAMOND, 1);
		dropItem(plugin, DIAMOND, 1, 100, 300);

		tick(plugin, 140);
		plugin.onMenuOptionClicked(menu("Take", "Uncut diamond", DIAMOND));
		setInventory(plugin, DIAMOND, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		assertEquals("the self-pickup must emit", 1, eventsOfType(plugin, "pickup").size());

		plugin.onItemDespawned(despawn(DIAMOND, 1, TILE_X, TILE_Y, 0));
		assertEquals("self_pickup", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void sceneReloadNeverReportsEarlyRemoval() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, 300);

		plugin.onGameStateChanged(gameState(GameState.LOADING));
		tick(plugin, 140);
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X, TILE_Y, 0));

		assertNull("a scene-reload despawn must emit nothing about our pile",
			firstEvent(plugin, "ground_removed"));
		assertEquals(0, plugin.piles.groundDrops.size());
	}

	@Test
	public void aForeignPileDespawningEmitsNothing() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, 300);
		tick(plugin, 140);
		plugin.onItemDespawned(despawn(DIAMOND, 1, TILE_X, TILE_Y, 0));
		assertNull(firstEvent(plugin, "ground_removed"));
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X + 6, TILE_Y, 0));
		assertNull(firstEvent(plugin, "ground_removed"));
		assertEquals("our pile is still tracked", 1, plugin.piles.groundDrops.size());
	}

	@Test
	public void noDespawnDeadlineStaysUnknown() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, -1);
		tick(plugin, 140);
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X, TILE_Y, 0));
		assertEquals("unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void threeDroppedItemsTrackAndRemoveIndependently() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1, DIAMOND, 1, COINS, 10);
		dropItem(plugin, CHAPS, 1, 100, 400, DIAMOND, 1, COINS, 10);
		dropItem(plugin, DIAMOND, 1, 105, 405, COINS, 10);
		dropItem(plugin, COINS, 10, 108, 408);
		assertEquals(3, plugin.piles.groundDrops.size());
		assertEquals("all three drops emitted", 3, eventsOfType(plugin, "drop").size());

		tick(plugin, 150);
		plugin.onItemDespawned(despawn(DIAMOND, 1, TILE_X, TILE_Y, 0));
		plugin.onItemDespawned(despawn(COINS, 10, TILE_X, TILE_Y, 0));
		assertEquals("only the removed piles emit", 2, eventsOfType(plugin, "ground_removed").size());
		assertEquals("the untouched pile stays tracked", 1, plugin.piles.groundDrops.size());
	}

	@Test
	public void aSpawnWithNoArmedDropIsNotTracked() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin();
		spawn(plugin, CHAPS, 1, 300);
		assertEquals("nothing was dropped, so nothing may be tracked", 0, plugin.piles.groundDrops.size());
	}

	@Test
	public void aTrackedPileRemovedWhileObservationIsUnreliableStaysUnknown() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, 300);
		assertEquals("the pile must still be tracked for this test to mean anything",
			1, plugin.piles.groundDrops.size());

		setUnreliable(plugin, true);
		tick(plugin, 140);
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X, TILE_Y, 0));

		assertEquals("an untrustworthy observation must never harden into removed_early",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aForeignPileIsNotAdoptedWhileOneOfOurDropsIsInFlight() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		tick(plugin, 100);
		plugin.onMenuOptionClicked(menu("Drop", "", CHAPS));

		spawn(plugin, DIAMOND, 1, 300);

		assertEquals("only the item we actually dropped may be tracked", 0, plugin.piles.groundDrops.size());
	}

	@Test
	public void aRealGroundTakeMarksItsOwnPileAndTheRemovalSaysSelfPickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(DIAMOND, 1);
		dropItem(plugin, DIAMOND, 1, 100, 400);
		assertEquals("the pile must be tracked", 1, plugin.piles.groundDrops.size());

		tick(plugin, 123);
		plugin.onMenuOptionClicked(groundTake("Uncut diamond", DIAMOND));
		setInventory(plugin, DIAMOND, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		assertEquals("the self-pickup must emit exactly once", 1, eventsOfType(plugin, "pickup").size());

		plugin.onItemDespawned(despawn(DIAMOND, 1, TILE_X, TILE_Y, 0));
		Map<String, Object> ev = onlyEvent(plugin, "ground_removed");
		assertEquals("self_pickup", ev.get("cause"));
		assertEquals("UNKNOWN", ev.get("recipient"));
	}

	@Test
	public void animplausiblyFastTimerExpiryDegradesToUnknown() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, 105);
		tick(plugin, 123);
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X, TILE_Y, 0));
		assertEquals("23 ticks is not a 300-tick timer expiring",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aGenuineTimerExpiryIsStillReportedAsTheTimer() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, 400);
		tick(plugin, 399);
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X, TILE_Y, 0));
		assertEquals("despawn_timer", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void despawnArrivingBeforeTheInventoryChangeStillResolvesToSelfPickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(DIAMOND, 1);
		dropItem(plugin, DIAMOND, 1, 100, 400);

		tick(plugin, 132);
		plugin.onMenuOptionClicked(groundTake("Uncut diamond", DIAMOND));
		plugin.onItemDespawned(despawn(DIAMOND, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, DIAMOND, 1);
		plugin.onItemContainerChanged(invChanged(plugin));

		assertEquals("the pickup itself is captured", 1, eventsOfType(plugin, "pickup").size());
		assertEquals("a removal we ourselves caused must never read as a stranger taking it",
			"self_pickup", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void inventoryGainBeforeDespawnAlsoResolvesToSelfPickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(DIAMOND, 1);
		dropItem(plugin, DIAMOND, 1, 100, 400);
		tick(plugin, 132);
		plugin.onMenuOptionClicked(groundTake("Uncut diamond", DIAMOND));
		setInventory(plugin, DIAMOND, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		plugin.onItemDespawned(despawn(DIAMOND, 1, TILE_X, TILE_Y, 0));
		assertEquals("self_pickup", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void anEarlyRemovalWithNoLocalPickupIsNeverSelfPickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, 400);
		tick(plugin, 140);
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X, TILE_Y, 0));
		Map<String, Object> ev = onlyEvent(plugin, "ground_removed");
		assertEquals("removed_early", ev.get("cause"));
		assertEquals("UNKNOWN", ev.get("recipient"));
	}

	@Test
	public void anArmedTakeThatNeverLandsFinalizesWithoutSelfPickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, 400);
		tick(plugin, 140);
		plugin.onMenuOptionClicked(groundTake("Red d'hide chaps", CHAPS));
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X, TILE_Y, 0));
		assertNull("nothing may publish while the answer is still pending",
			firstEvent(plugin, "ground_removed"));

		for (int t = 141; t <= 140 + OwnPiles.REMOVAL_RESOLVE_MAX_TICKS + 1; t++)
		{
			tick(plugin, t);
			plugin.onGameTick(null);
		}
		Map<String, Object> ev = onlyEvent(plugin, "ground_removed");
		assertEquals("a pile we clicked Take on is never `somebody else took it`",
			"unknown", ev.get("cause"));
		assertEquals("and it is certainly not a proven pickup", "UNKNOWN", ev.get("recipient"));
		assertEquals("no pickup may be invented", 0, eventsOfType(plugin, "pickup").size());
	}

	@Test
	public void aDuplicateDespawnEmitsOnlyOneFinalEvent() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(DIAMOND, 1);
		dropItem(plugin, DIAMOND, 1, 100, 400);
		tick(plugin, 132);
		plugin.onMenuOptionClicked(groundTake("Uncut diamond", DIAMOND));
		plugin.onItemDespawned(despawn(DIAMOND, 1, TILE_X, TILE_Y, 0));
		plugin.onItemDespawned(despawn(DIAMOND, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, DIAMOND, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 140);
		plugin.onGameTick(null);
		assertEquals("exactly one ground_removed per lifecycle",
			1, eventsOfType(plugin, "ground_removed").size());
		assertEquals("self_pickup", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aDeferredRemovalIsPublishedAtLogoutAndNeverAfterIt() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, 400);
		tick(plugin, 140);
		plugin.onMenuOptionClicked(groundTake("Red d'hide chaps", CHAPS));
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X, TILE_Y, 0));
		plugin.onGameStateChanged(gameState(GameState.LOGIN_SCREEN));

		Map<String, Object> ev = onlyEvent(plugin, "ground_removed");
		assertEquals("a session boundary cannot support any stronger cause", "unknown", ev.get("cause"));
		assertEquals("published at the tick it left the ground, not at the logout",
			Integer.valueOf(40), ev.get("ticks_on_ground"));

		tick(plugin, 200);
		plugin.onGameTick(null);
		assertEquals("and it must never finalize a SECOND time against the next session",
			1, eventsOfType(plugin, "ground_removed").size());
	}

	@Test
	public void aRegionBoundaryInsideTheWindowStillPublishesTheRemoval() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 140);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		plugin.onGameStateChanged(gameState(GameState.LOADING));

		Map<String, Object> ev = onlyEvent(plugin, "ground_removed");
		assertEquals("a scene reload cannot tell us who took it, but the removal is real",
			"unknown", ev.get("cause"));
	}

	@Test
	public void aFrozenTickCounterStillFinalizesTheRemoval() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 140);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));

		for (int i = 0; i < 50; i++)
		{
			plugin.onGameTick(null);
		}
		assertEquals("a parked removal must never be stranded by a frozen tick counter",
			1, eventsOfType(plugin, "ground_removed").size());
	}

	@Test
	public void oneArrivingItemResolvesOnlyOneOfTwoArmedTakes() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 2);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 105, 405, TILE_X + 1, TILE_Y);

		standAt(plugin, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X + 1, TILE_Y));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));

		List<Map<String, Object>> pickups = eventsOfType(plugin, "pickup");
		assertEquals("one item arrived, so exactly one pickup is provable", 1, pickups.size());
		assertEquals("and its quantity is the one item, not the container total",
			1L, ((Number) pickups.get(0).get("qty")).longValue());
	}

	@Test
	public void aMergedGroundStackIsCreditedAtItsRealSize() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 100);
		standAt(plugin, TILE_X, TILE_Y);
		tick(plugin, 100);
		plugin.onMenuOptionClicked(menu("Drop", "", COINS));
		setInventory(plugin);
		plugin.onItemQuantityChanged(new net.runelite.api.events.ItemQuantityChanged(
			tileItem(COINS, 150, 400), tile(TILE_X, TILE_Y, 0), 50, 150));

		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		setInventory(plugin, COINS, 150);
		plugin.onItemContainerChanged(invChanged(plugin));

		List<Map<String, Object>> pickups = eventsOfType(plugin, "pickup");
		assertEquals(1, pickups.size());
		assertEquals("the whole merged stack came back, not just the coins we ourselves dropped",
			150L, ((Number) pickups.get(0).get("qty")).longValue());
	}

	@Test
	public void aStackGrownByTwoDropsIsCreditedAtItsFullSize() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 250);
		standAt(plugin, TILE_X, TILE_Y);

		tick(plugin, 100);
		plugin.onMenuOptionClicked(menu("Drop", "", COINS));
		setInventory(plugin, COINS, 150);
		plugin.onItemSpawned(new net.runelite.api.events.ItemSpawned(
			tile(TILE_X, TILE_Y, 0), tileItem(COINS, 100, 400)));

		tick(plugin, 105);
		plugin.onMenuOptionClicked(menu("Drop", "", COINS));
		setInventory(plugin);
		plugin.onItemQuantityChanged(new net.runelite.api.events.ItemQuantityChanged(
			tileItem(COINS, 250, 405), tile(TILE_X, TILE_Y, 0), 100, 250));
		assertEquals("both drops tracked a pile", 2, plugin.piles.groundDrops.size());

		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		setInventory(plugin, COINS, 250);
		plugin.onItemContainerChanged(invChanged(plugin));

		List<Map<String, Object>> pickups = eventsOfType(plugin, "pickup");
		assertEquals(1, pickups.size());
		assertEquals("the cap must be the largest pile on the tile, not the first one recorded",
			250L, ((Number) pickups.get(0).get("qty")).longValue());
	}

	@Test
	public void aBurstOfPickupsInOneTickDoesNotAgeAnotherParkedPile() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 10);
		for (int i = 0; i < 10; i++)
		{
			dropItemAt(plugin, POT, 1, 100 + i, 400 + i, TILE_X + i, TILE_Y, POT, 9 - i);
		}
		tick(plugin, 150);
		for (int i = 0; i < 10; i++)
		{
			standAt(plugin, TILE_X + i, TILE_Y);
			plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X + i, TILE_Y));
			plugin.onItemDespawned(despawn(POT, 1, TILE_X + i, TILE_Y, 0));
			setInventory(plugin, POT, i + 1);
			plugin.onItemContainerChanged(invChanged(plugin));
		}
		plugin.onGameTick(null);

		assertEquals("all ten pots came back", 10, eventsOfType(plugin, "pickup").size());
		List<Map<String, Object>> removals = eventsOfType(plugin, "ground_removed");
		assertEquals("one removal per pile", 10, removals.size());
		for (Map<String, Object> r : removals)
		{
			assertEquals("a pile WE took must never read as an early removal",
				"self_pickup", r.get("cause"));
		}
	}

	@Test
	public void aRunOfPickupsDoesNotSpendAParkedPilesBudget() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1, CHAPS, 8);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, CHAPS, 8);
		for (int i = 0; i < 8; i++)
		{
			dropItemAt(plugin, CHAPS, 1, 110 + i, 410 + i, TILE_X + 10 + i, TILE_Y, CHAPS, 7 - i);
		}
		tick(plugin, 150);
		standAt(plugin, TILE_X, TILE_Y);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));

		for (int i = 0; i < 8; i++)
		{
			standAt(plugin, TILE_X + 10 + i, TILE_Y);
			plugin.onMenuOptionClicked(groundTakeAt("Red d'hide chaps", CHAPS, TILE_X + 10 + i, TILE_Y));
			setInventory(plugin, CHAPS, i + 1);
			plugin.onItemContainerChanged(invChanged(plugin));
		}
		assertEquals("every chaps pile was recovered", 8, eventsOfType(plugin, "pickup").size());
		assertEquals("the parked pot must still be waiting, not aged out by other piles",
			0, eventsOfType(plugin, "ground_removed").size());

		setInventory(plugin, CHAPS, 8, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		assertEquals("and it resolves as what it was: our own pickup",
			"self_pickup", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void anArrivalIsNotCreditedAgainOnALaterContainerChange() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 2);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 101, 401, TILE_X + 1, TILE_Y);

		tick(plugin, 150);
		standAt(plugin, TILE_X, TILE_Y);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		standAt(plugin, TILE_X + 1, TILE_Y);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X + 1, TILE_Y));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X + 1, TILE_Y, 0));
		tick(plugin, 151);
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		assertEquals("one pot, one pickup", 1, eventsOfType(plugin, "pickup").size());

		tick(plugin, 153);
		setInventory(plugin, POT, 1, COINS, 40);
		plugin.onItemContainerChanged(invChanged(plugin));

		assertEquals("the same pot must not be claimed twice",
			1, eventsOfType(plugin, "pickup").size());

		tick(plugin, 160);
		plugin.onGameTick(null);
		assertEquals("and the other player's pile is not ours",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aStackAStrangerAddedToIsStillCreditedInFull() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 100);
		dropItemAt(plugin, COINS, 100, 100, 400, TILE_X, TILE_Y);
		plugin.onItemQuantityChanged(new net.runelite.api.events.ItemQuantityChanged(
			tileItem(COINS, 150, 400), tile(TILE_X, TILE_Y, 0), 100, 150));

		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		setInventory(plugin, COINS, 150);
		plugin.onItemContainerChanged(invChanged(plugin));

		List<Map<String, Object>> pickups = eventsOfType(plugin, "pickup");
		assertEquals(1, pickups.size());
		assertEquals("a stale pile size must never shrink a measured recovery",
			150L, ((Number) pickups.get(0).get("qty")).longValue());
	}

	@Test
	public void theCapUsesTheLargestStackEvenWithASiblingTakeArmed() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 250);
		standAt(plugin, TILE_X, TILE_Y);
		tick(plugin, 100);
		plugin.onMenuOptionClicked(menu("Drop", "", COINS));
		setInventory(plugin, COINS, 150);
		plugin.onItemSpawned(new net.runelite.api.events.ItemSpawned(
			tile(TILE_X, TILE_Y, 0), tileItem(COINS, 100, 400)));
		tick(plugin, 105);
		plugin.onMenuOptionClicked(menu("Drop", "", COINS));
		setInventory(plugin);
		plugin.onItemQuantityChanged(new net.runelite.api.events.ItemQuantityChanged(
			tileItem(COINS, 250, 405), tile(TILE_X, TILE_Y, 0), 100, 250));

		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		standAt(plugin, TILE_X + 4, TILE_Y);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X + 4, TILE_Y));
		setInventory(plugin, COINS, 250);
		plugin.onItemContainerChanged(invChanged(plugin));

		List<Map<String, Object>> pickups = eventsOfType(plugin, "pickup");
		assertEquals(1, pickups.size());
		assertEquals("the cap must be the largest pile on the tile, not the first recorded",
			250L, ((Number) pickups.get(0).get("qty")).longValue());
	}

	@Test
	public void rapidTakesOnDifferentTilesNeverFabricateASelfPickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 3);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 2);
		dropItemAt(plugin, POT, 1, 101, 401, TILE_X + 1, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 102, 402, TILE_X + 2, TILE_Y);

		tick(plugin, 150);
		for (int i = 0; i < 3; i++)
		{
			standAt(plugin, TILE_X + i, TILE_Y);
			plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X + i, TILE_Y));
		}
		plugin.onItemDespawned(despawn(POT, 1, TILE_X + 2, TILE_Y, 0));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 160);
		plugin.onGameTick(null);

		assertEquals("an item genuinely arrived, so the pickup is still reported",
			1, eventsOfType(plugin, "pickup").size());
		Map<String, Object> taken = onlyEvent(plugin, "ground_removed");
		assertEquals("a pile we may well have taken is UNKNOWN, never `nobody took it`",
			"unknown", taken.get("cause"));
	}

	@Test
	public void anotherPlayersCollectionAfterAnAmbiguousBurstIsNeverOurs() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 3);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 2);
		dropItemAt(plugin, POT, 1, 101, 401, TILE_X + 1, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 102, 402, TILE_X + 2, TILE_Y);

		tick(plugin, 150);
		for (int i = 0; i < 3; i++)
		{
			standAt(plugin, TILE_X + i, TILE_Y);
			plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X + i, TILE_Y));
		}
		plugin.onItemDespawned(despawn(POT, 1, TILE_X + 2, TILE_Y, 0));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));

		tick(plugin, 200);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 210);
		plugin.onGameTick(null);

		List<Map<String, Object>> causes = eventsOfType(plugin, "ground_removed");
		assertEquals(2, causes.size());
		for (Map<String, Object> r : causes)
		{
			assertEquals("a pile a Take of ours named can only be unknown: " + causes,
				"unknown", r.get("cause"));
		}
	}

	@Test
	public void repeatedClicksOnOnePileNoLongerAttributeButNeverMislabel() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 165);
		plugin.onGameTick(null);

		assertEquals("the item genuinely arrived", 1, eventsOfType(plugin, "pickup").size());
		assertEquals("two clicks cannot prove which one the server ran",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aLargeUnrecordedStackIsNeverUnderReportedByTheCap() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin();
		tick(plugin, 150);
		standAt(plugin, TILE_X, TILE_Y);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		standAt(plugin, TILE_X + 5, TILE_Y);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X + 5, TILE_Y));
		setInventory(plugin, COINS, 5000);
		plugin.onItemContainerChanged(invChanged(plugin));

		long total = 0;
		for (Map<String, Object> e : eventsOfType(plugin, "pickup"))
		{
			total += ((Number) e.get("qty")).longValue();
		}
		assertEquals("the coins recovered must be reported in full, however the rows split",
			5000L, total);
	}

	@Test
	public void twoTakesWithNoTileNeverAttributeAnotherPlayersCollection() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 2);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 101, 401, TILE_X + 1, TILE_Y);

		tick(plugin, 150);
		plugin.onMenuOptionClicked(takeWithNoTile("Pot", POT));
		plugin.onMenuOptionClicked(takeWithNoTile("Pot", POT));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X + 1, TILE_Y, 0));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 160);
		plugin.onGameTick(null);

		for (Map<String, Object> r : eventsOfType(plugin, "ground_removed"))
		{
			assertNotEquals("a collection by somebody else is never our pickup",
				"self_pickup", r.get("cause"));
		}
	}

	@Test
	public void aLoneNoTileTakeAgainstTwoPilesNeverSwapsTheCauses() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 2);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 101, 401, TILE_X + 1, TILE_Y);

		tick(plugin, 150);
		standAt(plugin, TILE_X + 1, TILE_Y);
		plugin.onMenuOptionClicked(takeWithNoTile("Pot", POT));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X + 1, TILE_Y, 0));
		tick(plugin, 300);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 310);
		plugin.onGameTick(null);

		for (Map<String, Object> r : eventsOfType(plugin, "ground_removed"))
		{
			assertNotEquals("with two candidates and no tile, no pile may claim the pickup",
				"self_pickup", r.get("cause"));
		}
	}

	@Test
	public void aLoneNoTileTakeAgainstOnePileStillAttributes() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(takeWithNoTile("Pot", POT));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));

		assertEquals("one candidate is not ambiguous",
			"self_pickup", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aNoTileTakeBesideATiledOneIsAmbiguousEvenWithOnePile() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);

		tick(plugin, 150);
		plugin.onMenuOptionClicked(takeWithNoTile("Pot", POT));
		standAt(plugin, TILE_X, TILE_Y);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 160);
		plugin.onGameTick(null);

		assertEquals("two competing takes and one arrival cannot prove which landed",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void twoNoTileTakesAgainstOnePileNeverAttribute() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);

		tick(plugin, 150);
		plugin.onMenuOptionClicked(takeWithNoTile("Pot", POT));
		plugin.onMenuOptionClicked(takeWithNoTile("Pot", POT));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 152);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 159);
		plugin.onGameTick(null);

		assertEquals("two untiled takes and one arrival cannot prove which landed",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aPileThatOutlivesANoTileTakeRecoversItsTimerEvidenceAtItsDeadline() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 3);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 2);
		dropItemAt(plugin, POT, 1, 101, 401, TILE_X + 1, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 102, 402, TILE_X + 2, TILE_Y);

		tick(plugin, 150);
		plugin.onMenuOptionClicked(takeWithNoTile("Pot", POT));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));

		tick(plugin, 401);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X + 1, TILE_Y, 0));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X + 2, TILE_Y, 0));
		plugin.onGameTick(null);

		List<Map<String, Object>> all = eventsOfType(plugin, "ground_removed");
		assertEquals(2, all.size());
		for (Map<String, Object> r : all)
		{
			assertEquals("the pile reached its own deadline with nothing left to explain it: " + all,
				"despawn_timer", r.get("cause"));
		}
	}

	@Test
	public void aPileRemovedEarlyUnderANoTileTakeStaysUnknown() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 2);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 101, 401, TILE_X + 1, TILE_Y);

		tick(plugin, 150);
		plugin.onMenuOptionClicked(takeWithNoTile("Pot", POT));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));

		tick(plugin, 300);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X + 1, TILE_Y, 0));
		plugin.onGameTick(null);

		assertEquals("an early removal under a no-tile Take is still unknown",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aSlowlyServedTakeIsStillWithheldWhateverTheWalkCost() throws Exception
	{
		for (int walk : new int[]{1, 6, 7, 9, 20})
		{
			AccountConnectPlugin plugin = newPlugin(POT, 2);
			dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 1);
			dropItemAt(plugin, POT, 1, 101, 401, TILE_X + 1, TILE_Y);

			tick(plugin, 150);
			standAt(plugin, TILE_X, TILE_Y);
			plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
			standAt(plugin, TILE_X + 1, TILE_Y);
			plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X + 1, TILE_Y));

			tick(plugin, 150 + walk);
			plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
			setInventory(plugin, POT, 1);
			plugin.onItemContainerChanged(invChanged(plugin));
			tick(plugin, 150 + walk + 8);
			plugin.onGameTick(null);

			assertEquals("walk of " + walk + " ticks: a pile we may have taken is never `not ours`",
				"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
		}
	}

	@Test
	public void aStaleTakeNeverClaimsAPileAnotherPlayerCollected() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 5000);
		dropItemAt(plugin, COINS, 5000, 100, 400, TILE_X, TILE_Y);

		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		tick(plugin, 200);
		plugin.onItemDespawned(despawn(COINS, 5000, TILE_X, TILE_Y, 0));
		tick(plugin, 203);
		setInventory(plugin, COINS, 5000);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 210);
		plugin.onGameTick(null);

		assertEquals("a Take 50 ticks old is not evidence about this pile",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aFreshTakeStillClaimsItsPile() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 5000);
		dropItemAt(plugin, COINS, 5000, 100, 400, TILE_X, TILE_Y);

		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		tick(plugin, 153);
		plugin.onItemDespawned(despawn(COINS, 5000, TILE_X, TILE_Y, 0));
		setInventory(plugin, COINS, 5000);
		plugin.onItemContainerChanged(invChanged(plugin));

		assertEquals("self_pickup", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aSlowlyServedTakeNeverDegradesIntoAnEarlyRemoval() throws Exception
	{
		for (int despawnLag : new int[]{0, 3, 6, 9, 20})
		{
			AccountConnectPlugin plugin = newPlugin(POT, 1);
			dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);

			tick(plugin, 150);
			plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
			tick(plugin, 157);
			setInventory(plugin, POT, 1);
			plugin.onItemContainerChanged(invChanged(plugin));
			tick(plugin, 157 + despawnLag);
			plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
			tick(plugin, 157 + despawnLag + 10);
			plugin.onGameTick(null);

			assertNotEquals("despawn lag " + despawnLag + ": a pile we recovered is never `theirs`",
				"removed_early", onlyEvent(plugin, "ground_removed").get("cause"));
		}
	}

	@Test
	public void aBackwardsTickCounterDoesNotLapseAWithheldPile() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 2);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 101, 401, TILE_X + 1, TILE_Y);

		tick(plugin, 150);
		standAt(plugin, TILE_X, TILE_Y);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		standAt(plugin, TILE_X + 1, TILE_Y);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X + 1, TILE_Y));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));

		tick(plugin, 20);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 30);
		plugin.onGameTick(null);

		assertEquals("a clock going backwards is not evidence about who took this pile",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void twoCompetingTakesThatBothLandNeverReadAsAnEarlyRemoval() throws Exception
	{
		for (int lag : new int[]{0, 4, 5, 6, 12, 20})
		{
			AccountConnectPlugin plugin = newPlugin(POT, 2);
			dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 1);
			dropItemAt(plugin, POT, 1, 101, 401, TILE_X + 1, TILE_Y);

			tick(plugin, 150);
			standAt(plugin, TILE_X, TILE_Y);
			plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
			standAt(plugin, TILE_X + 1, TILE_Y);
			plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X + 1, TILE_Y));
			setInventory(plugin, POT, 2);
			plugin.onItemContainerChanged(invChanged(plugin));

			tick(plugin, 150 + lag);
			plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
			plugin.onItemDespawned(despawn(POT, 1, TILE_X + 1, TILE_Y, 0));
			tick(plugin, 150 + lag + 10);
			plugin.onGameTick(null);

			long total = 0;
			for (Map<String, Object> e : eventsOfType(plugin, "pickup"))
			{
				total += ((Number) e.get("qty")).longValue();
			}
			assertEquals("lag " + lag + ": both pots must be reported somewhere", 2L, total);
			for (Map<String, Object> r : eventsOfType(plugin, "ground_removed"))
			{
				assertEquals("lag " + lag + ": a Take named both piles, so neither is attributable",
					"unknown", r.get("cause"));
			}
		}
	}

	@Test
	public void adoubleClickOnOneTileReportsTheWholeStack() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 1000);
		standAt(plugin, TILE_X, TILE_Y);
		tick(plugin, 100);
		plugin.onMenuOptionClicked(menu("Drop", "", COINS));
		setInventory(plugin);
		plugin.onItemSpawned(new net.runelite.api.events.ItemSpawned(
			tile(TILE_X, TILE_Y, 0), tileItem(COINS, 1000, 400)));
		plugin.onItemQuantityChanged(new net.runelite.api.events.ItemQuantityChanged(
			tileItem(COINS, 5000, 400), tile(TILE_X, TILE_Y, 0), 1000, 5000));

		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		setInventory(plugin, COINS, 5000);
		plugin.onItemContainerChanged(invChanged(plugin));

		long total = 0;
		for (Map<String, Object> e : eventsOfType(plugin, "pickup"))
		{
			total += ((Number) e.get("qty")).longValue();
		}
		assertEquals("the whole recovered stack must be reported", 5000L, total);
	}

	@Test
	public void twoPilesOnOneTileBothRecoveredAreNeverMislabelled() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 2);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 1);
		plugin.onItemSpawned(new net.runelite.api.events.ItemSpawned(
			tile(TILE_X, TILE_Y, 0), tileItem(POT, 1, 401)));
		tick(plugin, 101);
		plugin.onMenuOptionClicked(menu("Drop", "", POT));
		setInventory(plugin);
		plugin.onItemSpawned(new net.runelite.api.events.ItemSpawned(
			tile(TILE_X, TILE_Y, 0), tileItem(POT, 1, 401)));

		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, POT, 2);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 165);
		plugin.onGameTick(null);

		List<Map<String, Object>> pickups = eventsOfType(plugin, "pickup");
		long total = 0;
		for (Map<String, Object> e : pickups)
		{
			total += ((Number) e.get("qty")).longValue();
		}
		assertEquals("both pots are reported", 2L, total);
		for (Map<String, Object> r : eventsOfType(plugin, "ground_removed"))
		{
			assertEquals("two piles on one tile are indistinguishable",
				"unknown", r.get("cause"));
		}
	}

	@Test
	public void aGainOfTheWrongSizeNeverClaimsAPile() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 5000);
		dropItemAt(plugin, COINS, 5000, 100, 400, TILE_X, TILE_Y);

		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		tick(plugin, 151);
		plugin.onItemDespawned(despawn(COINS, 5000, TILE_X, TILE_Y, 0));
		tick(plugin, 153);
		setInventory(plugin, COINS, 1200);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 165);
		plugin.onGameTick(null);

		assertNotEquals("1,200 coins cannot be a 5,000-coin pile",
			"self_pickup", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aGrownStackOnOneTileIsRecoveredInFull() throws Exception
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
		plugin.onItemQuantityChanged(new net.runelite.api.events.ItemQuantityChanged(
			tileItem(COINS, 2700, 401), tile(TILE_X, TILE_Y, 0), 1200, 2700));

		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		setInventory(plugin, COINS, 2700);
		plugin.onItemContainerChanged(invChanged(plugin));

		long total = 0;
		for (Map<String, Object> e : eventsOfType(plugin, "pickup"))
		{
			total += ((Number) e.get("qty")).longValue();
		}
		assertEquals("every coin recovered must be reported", 2700L, total);
	}

	@Test
	public void aCappedQuantityCannotSatisfyTheSizeCheck() throws Exception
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

		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		tick(plugin, 151);
		plugin.onItemDespawned(despawn(COINS, 1200, TILE_X, TILE_Y, 0));
		tick(plugin, 153);
		setInventory(plugin, COINS, 1500);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 165);
		plugin.onGameTick(null);

		for (Map<String, Object> r : eventsOfType(plugin, "ground_removed"))
		{
			assertNotEquals("a 1,500-coin sale is not a 1,200-coin pile",
				"self_pickup", r.get("cause"));
		}
	}

	@Test
	public void aStaleRecordCostsTheLabelButNeverTheQuantity() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(COINS, 1000);
		dropItemAt(plugin, COINS, 1000, 100, 400, TILE_X, TILE_Y);
		plugin.onItemQuantityChanged(new net.runelite.api.events.ItemQuantityChanged(
			tileItem(COINS, 1700, 400), tile(TILE_X, TILE_Y, 0), 1000, 1700));

		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Coins", COINS, TILE_X, TILE_Y));
		setInventory(plugin, COINS, 1700);
		plugin.onItemContainerChanged(invChanged(plugin));
		plugin.onItemDespawned(despawn(COINS, 1700, TILE_X, TILE_Y, 0));

		assertEquals("1,700 is not the 1,000-coin pile we recorded, so nothing is claimed",
			"unknown", onlyEvent(plugin, "ground_removed").get("cause"));
		assertEquals("the recovered value is still reported in full",
			1700L, ((Number) eventsOfType(plugin, "pickup").get(0).get("qty")).longValue());
	}

	@Test
	public void twoArrivingItemsMergeIntoOneRowCarryingTheTotal() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 2);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 105, 405, TILE_X + 1, TILE_Y);

		standAt(plugin, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X + 1, TILE_Y));
		setInventory(plugin, POT, 2);
		plugin.onItemContainerChanged(invChanged(plugin));

		List<Map<String, Object>> pickups = eventsOfType(plugin, "pickup");
		long total = 0;
		for (Map<String, Object> e : pickups)
		{
			total += ((Number) e.get("qty")).longValue();
		}
		assertEquals("exactly two pots arrived and exactly two must be reported", 2L, total);
	}

	@Test
	public void aSharedDropWhereAnotherPlayerTakesTwoAndWeRecoverOne() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 3);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 2);
		dropItemAt(plugin, POT, 1, 101, 401, TILE_X + 1, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 102, 402, TILE_X + 2, TILE_Y);

		standAt(plugin, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X + 1, TILE_Y, 0));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X + 2, TILE_Y, 0));
		tick(plugin, 200);
		plugin.onGameTick(null);

		assertEquals("one pot came back, so one pickup", 1, eventsOfType(plugin, "pickup").size());
		List<Map<String, Object>> removals = eventsOfType(plugin, "ground_removed");
		assertEquals("three piles, three removals", 3, removals.size());
		for (Map<String, Object> r : removals)
		{
			assertNotEquals("no pile may be claimed off an ambiguous burst: " + removals,
				"self_pickup", r.get("cause"));
		}
		assertEquals("exactly the pile our Take named is weakened: " + removals,
			1, countCause(removals, "unknown"));
		assertEquals("the two piles no Take named keep their own evidence: " + removals,
			2, countCause(removals, "removed_early"));
	}

	@Test
	public void aDespawnFloorCannotUpgradeAnUnknown() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, 105);
		setUnreliable(plugin, true);
		tick(plugin, 123);
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X, TILE_Y, 0));
		String cause = String.valueOf(onlyEvent(plugin, "ground_removed").get("cause"));
		assertEquals("unknown", cause);
	}

	@Test
	public void theFloorNeverProducesSelfPickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		dropItem(plugin, CHAPS, 1, 100, 105);
		tick(plugin, 110);
		plugin.onItemDespawned(despawn(CHAPS, 1, TILE_X, TILE_Y, 0));
		assertEquals("unknown", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	private static int countCause(List<Map<String, Object>> rows, String cause)
	{
		int n = 0;
		for (Map<String, Object> r : rows)
		{
			if (cause.equals(r.get("cause")))
			{
				n++;
			}
		}
		return n;
	}

	@Test
	public void twoOwnPilesOfOneItemAndOnlyTheTakenPileReadsSelfPickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 2);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 105, 405, TILE_X + 1, TILE_Y);
		assertEquals("both piles tracked", 2, plugin.piles.groundDrops.size());

		standAt(plugin, TILE_X, TILE_Y);
		tick(plugin, 132);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));

		assertEquals("the pile we actually took", "self_pickup",
			onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void theUntakenSiblingNeverFabricatesASelfPickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 2);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 105, 405, TILE_X + 1, TILE_Y);

		standAt(plugin, TILE_X, TILE_Y);
		tick(plugin, 132);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));

		tick(plugin, 404);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X + 1, TILE_Y, 0));

		List<Map<String, Object>> all = eventsOfType(plugin, "ground_removed");
		assertEquals("one event per pile", 2, all.size());
		assertEquals("taken pile", "self_pickup", all.get(0).get("cause"));
		assertEquals("an untouched pile timing out is NEVER a pickup",
			"despawn_timer", all.get(1).get("cause"));
	}

	@Test
	public void weTakeOneAndAnotherPlayerTakesTheOtherWithoutSwappingCauses() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 2);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y, POT, 1);
		dropItemAt(plugin, POT, 1, 105, 405, TILE_X + 1, TILE_Y);

		standAt(plugin, TILE_X, TILE_Y);
		tick(plugin, 150);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X + 1, TILE_Y, 0));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));
		tick(plugin, 200);
		plugin.onGameTick(new net.runelite.api.events.GameTick());

		List<Map<String, Object>> all = eventsOfType(plugin, "ground_removed");
		assertEquals("one event per pile", 2, all.size());
		Map<String, Object> otherPile = all.get(0);
		Map<String, Object> ownPile = all.get(1);
		assertEquals("the pile another player took is not our pickup",
			"removed_early", otherPile.get("cause"));
		assertEquals("our own pile is the one we took", "self_pickup", ownPile.get("cause"));
	}

	@Test
	public void takingAStrangersPileNeverExplainsOurOwnTimedOutPile() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);

		standAt(plugin, TILE_X + 5, TILE_Y);
		tick(plugin, 399);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X + 5, TILE_Y));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));

		assertEquals("a Take on somebody else's pile cannot explain our pile",
			"despawn_timer", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void anUnrelatedInventoryRiseDoesNotResolveTheArmedTake() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);

		standAt(plugin, TILE_X + 9, TILE_Y + 9);
		tick(plugin, 200);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X + 9, TILE_Y + 9));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 203);
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(invChanged(plugin));

		assertEquals("an inventory rise elsewhere does not show we took THIS pile",
			"removed_early", onlyEvent(plugin, "ground_removed").get("cause"));
	}

	@Test
	public void aDeferredEarlyRemovalStaysEarly() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1);
		dropItemAt(plugin, POT, 1, 100, 400, TILE_X, TILE_Y);

		tick(plugin, 396);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(plugin, 397);
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(plugin, 403);
		plugin.onGameTick(new net.runelite.api.events.GameTick());

		Map<String, Object> ev = onlyEvent(plugin, "ground_removed");
		assertEquals("a pile our own Take named cannot be blamed on a stranger",
			"unknown", ev.get("cause"));
		assertEquals("ticks_on_ground must measure the removal, not the settlement",
			Integer.valueOf(297), ev.get("ticks_on_ground"));
	}

	@Test
	public void theDeadlineBoundaryIsNotBlurredByTheDeferral() throws Exception
	{
		AccountConnectPlugin early = newPlugin(POT, 1);
		dropItemAt(early, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(early, 396);
		early.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(early, 397);
		early.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(early, 500);
		early.onGameTick(new net.runelite.api.events.GameTick());
		assertEquals("unknown", onlyEvent(early, "ground_removed").get("cause"));
		assertEquals("classified at the removal tick 397, not the 500 settlement",
			Integer.valueOf(297), onlyEvent(early, "ground_removed").get("ticks_on_ground"));

		AccountConnectPlugin onTime = newPlugin(POT, 1);
		dropItemAt(onTime, POT, 1, 100, 400, TILE_X, TILE_Y);
		tick(onTime, 396);
		onTime.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		tick(onTime, 398);
		onTime.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));
		tick(onTime, 500);
		onTime.onGameTick(new net.runelite.api.events.GameTick());
		assertEquals("unknown", onlyEvent(onTime, "ground_removed").get("cause"));
		assertEquals("classified at the removal tick 398, not the 500 settlement",
			Integer.valueOf(298), onlyEvent(onTime, "ground_removed").get("ticks_on_ground"));
	}

	@Test
	public void aBackwardsTickCounterStillFinalizesTheRemoval() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(POT, 1);
		dropItemAt(plugin, POT, 1, 5000, 5300, TILE_X, TILE_Y);
		tick(plugin, 5001);
		plugin.onMenuOptionClicked(groundTakeAt("Pot", POT, TILE_X, TILE_Y));
		plugin.onItemDespawned(despawn(POT, 1, TILE_X, TILE_Y, 0));

		tick(plugin, 3);
		plugin.onGameTick(new net.runelite.api.events.GameTick());

		assertEquals("a parked removal must never be stranded by a backwards tick",
			1, eventsOfType(plugin, "ground_removed").size());
	}

	private static void dropItem(AccountConnectPlugin plugin, int item, int qty, int atTick, int despawnTick,
		int... remaining) throws Exception
	{
		tick(plugin, atTick);
		plugin.onMenuOptionClicked(menu("Drop", "", item));
		setInventory(plugin, remaining);
		spawn(plugin, item, qty, despawnTick);
	}

	private static void spawn(AccountConnectPlugin plugin, int item, int qty, int despawnTick)
		throws Exception
	{
		plugin.onItemSpawned(new net.runelite.api.events.ItemSpawned(
			tile(TILE_X, TILE_Y, 0), tileItem(item, qty, despawnTick)));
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

	private static net.runelite.api.events.GameStateChanged gameState(GameState st)
	{
		net.runelite.api.events.GameStateChanged ev = new net.runelite.api.events.GameStateChanged();
		ev.setGameState(st);
		return ev;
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

	private static void setUnreliable(AccountConnectPlugin plugin, boolean v) throws Exception
	{
		plugin.piles.groundObservationUnreliable = v;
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

	private static Map<String, Object> firstEvent(AccountConnectPlugin plugin, String type)
	{
		List<Map<String, Object>> all = eventsOfType(plugin, type);
		return all.isEmpty() ? null : all.get(0);
	}

	private static Map<String, Object> onlyEvent(AccountConnectPlugin plugin, String type)
	{
		List<Map<String, Object>> all = eventsOfType(plugin, type);
		assertEquals("expected exactly one " + type + " event, got " + all, 1, all.size());
		return all.get(0);
	}

	private static MenuOptionClicked groundTake(String name, int itemId)
	{
		return groundTakeAt(name, itemId, TILE_X, TILE_Y);
	}

	private static MenuOptionClicked takeWithNoTile(String name, int itemId)
	{
		MenuOptionClicked m = mock(MenuOptionClicked.class);
		when(m.getMenuOption()).thenReturn("Take");
		when(m.getMenuTarget()).thenReturn("<col=ff9040>" + name);
		when(m.getItemId()).thenReturn(-1);
		when(m.getId()).thenReturn(itemId);
		when(m.getMenuAction()).thenReturn(net.runelite.api.MenuAction.GROUND_ITEM_THIRD_OPTION);
		when(m.getParam0()).thenThrow(new IllegalStateException("no scene coords"));
		return m;
	}

	private static void inject(Object target, String field, Object value) throws Exception
	{
		Field f = AccountConnectPlugin.class.getDeclaredField(field);
		f.setAccessible(true);
		f.set(target, value);
	}
}
