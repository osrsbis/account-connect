package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.container;
import static com.osrsbestinslot.export.TestPlugins.inject;
import static com.osrsbestinslot.export.TestPlugins.menu;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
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
import net.runelite.client.game.ItemManager;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class OffBookEventsTest
{
	private static final String TOKEN = "0123456789abcdef0123456789abcdef";
	private static final int COINS = 995;

	private static AccountConnectConfig onConfig()
	{
		return new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return TOKEN;
			}
		};
	}

	@Test
	public void classifiesDropTakeAndAlch()
	{
		assertEquals("drop", OffBookPendings.offBookMenuAction(menu("Drop", "", 0)));
		assertEquals("pickup", OffBookPendings.offBookMenuAction(menu("Take", "", 0)));
		assertEquals("alch_high", OffBookPendings.offBookMenuAction(menu("Cast High Level Alchemy", "", 0)));
		assertEquals("alch_low",
			OffBookPendings.offBookMenuAction(menu("Cast", "<col=00ff00>Low Level Alchemy</col> -> Item", 0)));
		assertNull(OffBookPendings.offBookMenuAction(menu("Wield", "", 0)));
		assertNull(OffBookPendings.offBookMenuAction(menu("Drop-all", "", 0)));
	}

	@Test
	public void dropArmsThenResolvesOnlyViaGroundSpawn() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		Player player = mock(Player.class);
		ItemContainer inv = container(560, 5);
		when(client.getItemContainer(InventoryID.INVENTORY)).thenReturn(inv);
		when(client.getVarbitValue(Varbits.IN_WILDERNESS)).thenReturn(1);
		when(client.getTickCount()).thenReturn(10);
		when(client.getLocalPlayer()).thenReturn(player);
		when(player.getWorldLocation()).thenReturn(new WorldPoint(3100, 3900, 0));
		inject(plugin, "client", client);

		plugin.onMenuOptionClicked(menu("Drop", "", 560));
		OffBookPendings.InvDeltaPending p = invDeltaPending(plugin);
		assertNotNull("drop must arm a pending", p);
		assertEquals("drop", p.base);
		assertEquals(560, p.item);
		assertEquals(5L, p.beforeCount);
		assertEquals(Boolean.TRUE, p.wilderness);
		assertTrue("drop defers emit", plugin.events.pendingEvents.isEmpty());

		OffBookHooks.resolveInvDeltaPending(plugin.offBook,0L, 0L, 11);
		assertTrue("inventory delta alone never emits a drop", plugin.events.pendingEvents.isEmpty());
		assertNotNull("pending survives awaiting the ground spawn", invDeltaPending(plugin));

		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,560, 0, 0L, 11);
		assertNull("pending consumed", invDeltaPending(plugin));
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("drop", e.get("type"));
		assertEquals(560, e.get("item"));
		assertEquals(5L, e.get("qty"));
		assertEquals(true, e.get("wilderness"));
		assertNotNull("drop carries a location", e.get("location"));
	}

	@Test
	public void dropOutsideWildernessFlagsFalse() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		armPending(plugin, new OffBookPendings.InvDeltaPending("drop", 526, null, 1L, 0L, null, Boolean.FALSE, 5));
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,526, 1, 0L, 6);
		assertEquals(false, plugin.events.pendingEvents.get(0).get("wilderness"));
	}

	@Test
	public void inventoryRemovalWithoutGroundSpawnNeverFabricatesDrop() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		armPending(plugin, new OffBookPendings.InvDeltaPending("drop", 20997, null, 1L, 0L, null, Boolean.FALSE, 5));
		OffBookHooks.resolveInvDeltaPending(plugin.offBook,0L, 0L, 6);
		assertTrue("no fabricated drop", plugin.events.pendingEvents.isEmpty());
		OffBookHooks.resolveInvDeltaPending(plugin.offBook,0L, 0L, 30);
		assertNull("stale drop pending expired", invDeltaPending(plugin));
		assertTrue(plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void groundSpawnWithoutInventoryLossDoesNotEmit() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		armPending(plugin, new OffBookPendings.InvDeltaPending("drop", 560, null, 5L, 0L, null, Boolean.FALSE, 5));
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,560, 0, 5L, 6);
		assertTrue("no emit without a matching inventory loss", plugin.events.pendingEvents.isEmpty());
		assertNotNull("pending kept (the real drop may still land)", invDeltaPending(plugin));
	}

	@Test
	public void deathKillsArmedDropPendingSoDeathLootIsNotADrop() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		Player player = mock(Player.class);
		ItemContainer inv = container(20997, 1);
		when(client.getItemContainer(InventoryID.INVENTORY)).thenReturn(inv);
		when(client.getLocalPlayer()).thenReturn(player);
		when(player.getWorldLocation()).thenReturn(new WorldPoint(3100, 3900, 0));
		inject(plugin, "client", client);
		armPending(plugin, new OffBookPendings.InvDeltaPending("drop", 20997, null, 1L, 0L, null, Boolean.TRUE, 5));

		plugin.onActorDeath(new net.runelite.api.events.ActorDeath((net.runelite.api.Actor) player));
		assertNull("death disarms any pending drop/pickup/alch", invDeltaPending(plugin));

		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,20997, 0, 0L, 6);
		assertTrue("no fabricated drop from death loot", plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void spawnFirstThenInventoryLossStillEmitsDrop() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		OffBookPendings.InvDeltaPending p =
			new OffBookPendings.InvDeltaPending("drop", 560, null, 5L, 0L, null, Boolean.TRUE, 5);
		armPending(plugin, p);

		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,560, 0, 5L, 6);
		assertTrue("no emit while the inventory loss is unconfirmed", plugin.events.pendingEvents.isEmpty());
		assertNotNull("pending kept", invDeltaPending(plugin));

		OffBookHooks.resolveInvDeltaPending(plugin.offBook,0L, 0L, 6);
		assertNull("pending consumed", invDeltaPending(plugin));
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("drop", e.get("type"));
		assertEquals(560, e.get("item"));
		assertEquals(5L, e.get("qty"));
		assertEquals(true, e.get("wilderness"));
	}

	@Test
	public void staleSpawnCorroborationDoesNotPairWithLateRemoval() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		armPending(plugin, new OffBookPendings.InvDeltaPending("drop", 560, null, 5L, 0L, null, Boolean.FALSE, 5));
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,560, 0, 5L, 6);
		OffBookHooks.resolveInvDeltaPending(plugin.offBook,0L, 0L, 14);
		assertTrue("stale corroboration never pairs", plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void shrinkingGroundStackDoesNotCorroborate() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		OffBookPendings.InvDeltaPending p =
			new OffBookPendings.InvDeltaPending("drop", 560, null, 5L, 0L, null, Boolean.FALSE, 5);
		armPending(plugin, p);
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,560, 0, 0L, 6, false);
		assertTrue("shrinking stack is never our drop", plugin.events.pendingEvents.isEmpty());
		assertEquals("no corroboration recorded", -1, p.spawnCorroboratedTick);
	}

	@Test
	public void spawnDuringDeathSettleNeverCorroborates() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		armPending(plugin, new OffBookPendings.InvDeltaPending("drop", 20997, null, 1L, 0L, null, Boolean.TRUE, 5));
		plugin.death.deathPending =
			new Death.DeathPending(null, "wilderness", new LinkedHashMap<>(), 5);
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,20997, 0, 0L, 6);
		assertTrue("death-settle spawns never become drops", plugin.events.pendingEvents.isEmpty());
		assertNull("pending killed by the death belt", invDeltaPending(plugin));
	}

	@Test
	public void foreignOwnedGroundItemNeverCorroborates() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		Player player = mock(Player.class);
		ItemContainer inv = container(560, 0);
		when(client.getLocalPlayer()).thenReturn(player);
		when(player.getWorldLocation()).thenReturn(new WorldPoint(3200, 3200, 0));
		when(client.getItemContainer(InventoryID.INVENTORY)).thenReturn(inv);
		when(client.getTickCount()).thenReturn(6);
		inject(plugin, "client", client);
		armPending(plugin, new OffBookPendings.InvDeltaPending("drop", 560, null, 5L, 0L, null, Boolean.FALSE, 5));

		net.runelite.api.TileItem it = mock(net.runelite.api.TileItem.class);
		when(it.getId()).thenReturn(560);
		when(it.getOwnership()).thenReturn(net.runelite.api.TileItem.OWNERSHIP_OTHER);
		net.runelite.api.Tile tile = mock(net.runelite.api.Tile.class);
		when(tile.getWorldLocation()).thenReturn(new WorldPoint(3200, 3200, 0));

		plugin.onItemSpawned(new net.runelite.api.events.ItemSpawned(tile, it));
		assertTrue("foreign-owned pile rejected", plugin.events.pendingEvents.isEmpty());
		OffBookPendings.InvDeltaPending p = invDeltaPending(plugin);
		assertNotNull("pending untouched", p);
		assertEquals("no corroboration recorded either", -1, p.spawnCorroboratedTick);
	}

	@Test
	public void dropRowCarriesThePileTileAndWorld() throws Exception
	{
		AccountConnectPlugin plugin = spawnRig(308, 0);
		armPending(plugin, new OffBookPendings.InvDeltaPending("drop", 560, null, 1L, 0L, null, Boolean.FALSE, 5));
		plugin.onItemSpawned(new net.runelite.api.events.ItemSpawned(tileAt(3201, 3199), ownItem(560)));
		assertEquals(1, plugin.events.pendingEvents.size());
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("drop", e.get("type"));
		@SuppressWarnings("unchecked")
		Map<String, Object> tile = (Map<String, Object>) e.get("tile");
		assertNotNull("drop row carries the tile", tile);
		assertEquals("pile x, not the player's 3200", 3201, tile.get("x"));
		assertEquals("pile y, not the player's 3200", 3199, tile.get("y"));
		assertEquals(0, tile.get("plane"));
		assertEquals(308, e.get("world"));
		assertEquals(false, e.get("wilderness"));
	}

	@Test
	public void dropRowCarriesTheTileWhenTheSpawnArrivesFirst() throws Exception
	{
		AccountConnectPlugin plugin = spawnRig(301, 1);
		armPending(plugin, new OffBookPendings.InvDeltaPending("drop", 560, null, 1L, 0L, null, Boolean.FALSE, 5));
		plugin.onItemSpawned(new net.runelite.api.events.ItemSpawned(tileAt(3199, 3200), ownItem(560)));
		assertTrue("spawn first only corroborates", plugin.events.pendingEvents.isEmpty());
		OffBookHooks.resolveInvDeltaPending(plugin.offBook,0L, 0L, 7);
		assertEquals(1, plugin.events.pendingEvents.size());
		@SuppressWarnings("unchecked")
		Map<String, Object> tile = (Map<String, Object>) plugin.events.pendingEvents.get(0).get("tile");
		assertNotNull(tile);
		assertEquals(3199, tile.get("x"));
		assertEquals(3200, tile.get("y"));
		assertEquals(301, plugin.events.pendingEvents.get(0).get("world"));
	}

	@Test
	public void aStaleDropOfTheSameItemDoesNotSwallowTheFreshDrop() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		armPending(plugin, new OffBookPendings.InvDeltaPending("drop", 995, null, 100L, 0L, null, Boolean.FALSE, 5));
		OffBookPendings.InvDeltaPending fresh =
			new OffBookPendings.InvDeltaPending("drop", 995, null, 100L, 0L, null, Boolean.FALSE, 40);
		appendPending(plugin, fresh);
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,995, 0, 0L, 41);
		assertEquals("the fresh drop is emitted", 1, plugin.events.pendingEvents.size());
		assertEquals("drop", plugin.events.pendingEvents.get(0).get("type"));
		assertEquals(100L, plugin.events.pendingEvents.get(0).get("qty"));
		assertNull("both pendings are gone: stale discarded, fresh consumed", invDeltaPending(plugin));
	}

	@Test
	public void aStaleDropDoesNotSwallowTheFreshDropWhenTheSpawnArrivesFirst() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		armPending(plugin, new OffBookPendings.InvDeltaPending("drop", 995, null, 100L, 0L, null, Boolean.FALSE, 5));
		OffBookPendings.InvDeltaPending fresh =
			new OffBookPendings.InvDeltaPending("drop", 995, null, 100L, 0L, null, Boolean.FALSE, 40);
		appendPending(plugin, fresh);
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,995, 0, 100L, 41);
		assertEquals(41, fresh.spawnCorroboratedTick);
		OffBookHooks.resolveInvDeltaPending(plugin.offBook,0L, 0L, 42);
		assertEquals(1, plugin.events.pendingEvents.size());
		assertEquals("drop", plugin.events.pendingEvents.get(0).get("type"));
	}

	private static void appendPending(AccountConnectPlugin plugin, OffBookPendings.InvDeltaPending p)
		throws Exception
	{
		Field f = OffBookPendings.class.getDeclaredField("invDeltaPendings");
		f.setAccessible(true);
		@SuppressWarnings("unchecked")
		java.util.Deque<OffBookPendings.InvDeltaPending> d =
			(java.util.Deque<OffBookPendings.InvDeltaPending>) f.get(plugin.offBook);
		d.addLast(p);
	}

	@Test
	public void theDropTileIsThePileThatConfirmedIt() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		armPending(plugin, new OffBookPendings.InvDeltaPending("drop", 560, null, 1L, 0L, null, Boolean.FALSE, 5));
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,560, 1, 1L, 6, true, 3201, 3201, 0);
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,560, 0, 0L, 10, true, 3200, 3200, 0);
		assertEquals(1, plugin.events.pendingEvents.size());
		@SuppressWarnings("unchecked")
		Map<String, Object> tile = (Map<String, Object>) plugin.events.pendingEvents.get(0).get("tile");
		assertEquals(3200, tile.get("x"));
		assertEquals(3200, tile.get("y"));
	}

	private static AccountConnectPlugin spawnRig(int world, int invAtSpawn) throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		Player player = mock(Player.class);
		ItemContainer inv = container(560, invAtSpawn);
		when(client.getLocalPlayer()).thenReturn(player);
		when(player.getWorldLocation()).thenReturn(new WorldPoint(3200, 3200, 0));
		when(client.getItemContainer(InventoryID.INVENTORY)).thenReturn(inv);
		when(client.getTickCount()).thenReturn(6);
		when(client.getWorld()).thenReturn(world);
		inject(plugin, "client", client);
		return plugin;
	}

	private static net.runelite.api.TileItem ownItem(int id)
	{
		net.runelite.api.TileItem it = mock(net.runelite.api.TileItem.class);
		when(it.getId()).thenReturn(id);
		when(it.getQuantity()).thenReturn(1);
		when(it.getOwnership()).thenReturn(net.runelite.api.TileItem.OWNERSHIP_SELF);
		return it;
	}

	private static net.runelite.api.Tile tileAt(int x, int y)
	{
		net.runelite.api.Tile tile = mock(net.runelite.api.Tile.class);
		when(tile.getWorldLocation()).thenReturn(new WorldPoint(x, y, 0));
		return tile;
	}

	@Test
	public void groundSpawnFarAwayIsIgnored() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		armPending(plugin, new OffBookPendings.InvDeltaPending("drop", 560, null, 5L, 0L, null, Boolean.FALSE, 5));
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,560, 7, 0L, 6);
		assertTrue("distant spawn ignored", plugin.events.pendingEvents.isEmpty());
		assertNotNull(invDeltaPending(plugin));
	}

	@Test
	public void pickupResolvesOnItemGain() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Map<String, Object> loc = new LinkedHashMap<>();
		loc.put("region_id", 12850);
		loc.put("plane", 0);
		armPending(plugin, new OffBookPendings.InvDeltaPending("pickup", 526, null, 0L, 0L, loc, null, 5));
		OffBookHooks.resolveInvDeltaPending(plugin.offBook,1L, 0L, 6);
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("pickup", e.get("type"));
		assertEquals(526, e.get("item"));
		assertEquals(1L, e.get("qty"));
		assertNotNull(e.get("location"));
		assertFalse("pickup carries no wilderness flag", e.containsKey("wilderness"));
	}

	@Test
	public void alchResolvesWithSpellAndConfirmedGp() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		armPending(plugin, new OffBookPendings.InvDeltaPending("alch", 1305, "high", 1L, 100L, null, null, 5));
		OffBookHooks.resolveInvDeltaPending(plugin.offBook,0L, 1300L, 6);
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("alch", e.get("type"));
		assertEquals(1305, e.get("item"));
		assertEquals(1L, e.get("qty"));
		assertEquals("high", e.get("spell"));
		assertEquals(1200L, e.get("gp"));
	}

	@Test
	public void alchWithoutCoinGainNeverEmits() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		armPending(plugin, new OffBookPendings.InvDeltaPending("alch", 1305, "low", 1L, 100L, null, null, 5));
		OffBookHooks.resolveInvDeltaPending(plugin.offBook,0L, 100L, 6);
		assertTrue("no alch emit without a confirmed coin gain", plugin.events.pendingEvents.isEmpty());
		OffBookHooks.resolveInvDeltaPending(plugin.offBook,0L, 100L, 12);
		assertNull("stale alch pending expired", invDeltaPending(plugin));
		assertTrue(plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void resolveWaitsForCorrectDeltaThenExpires() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		armPending(plugin, new OffBookPendings.InvDeltaPending("pickup", 560, null, 0L, 0L, null, null, 5));
		OffBookHooks.resolveInvDeltaPending(plugin.offBook,0L, 0L, 6);
		assertTrue("no emit before the expected delta lands", plugin.events.pendingEvents.isEmpty());
		assertNotNull("pending kept until it lands or expires", invDeltaPending(plugin));
		OffBookHooks.resolveInvDeltaPending(plugin.offBook,0L, 0L, 12);
		assertTrue(plugin.events.pendingEvents.isEmpty());
		assertNull("stale pending cleared", invDeltaPending(plugin));
	}

	@Test
	public void deathEmitsItemsLostDiffAndWildernessKind() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Map<Integer, Long> pre = new LinkedHashMap<>();
		pre.put(4151, 1L);
		pre.put(560, 100L);
		Map<String, Object> loc = new LinkedHashMap<>();
		loc.put("region_id", 12345);
		loc.put("plane", 0);
		plugin.death.deathPending = new Death.DeathPending(loc, "wilderness", pre, 5);

		Map<Integer, Long> post = new LinkedHashMap<>();
		post.put(560, 100L);
		plugin.death.resolveDeathPending(post, true);

		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("death", e.get("type"));
		assertEquals("wilderness", e.get("death_kind"));
		assertEquals(5, e.get("death_tick"));
		assertEquals(5, PublicTransport.event(new LinkedHashMap<>(e)).get("death_tick"));
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> lost = (List<Map<String, Object>>) e.get("items_lost");
		assertEquals("only the whip left the account", 1, lost.size());
		assertEquals(4151, lost.get(0).get("id"));
		assertEquals(1L, lost.get(0).get("qty"));
		assertNull("death is consumed", deathPending(plugin));
	}

	@Test
	public void deathOnLogoutOmitsItemsLostWhenContainersUntrustworthy() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Map<Integer, Long> pre = new LinkedHashMap<>();
		pre.put(4151, 1L);
		pre.put(560, 100L);
		Map<String, Object> loc = new LinkedHashMap<>();
		loc.put("region_id", 12345);
		loc.put("plane", 0);
		plugin.death.deathPending = new Death.DeathPending(loc, "wilderness", pre, 5);

		plugin.death.resolveDeathPending(null, false);

		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("death", e.get("type"));
		assertEquals("wilderness", e.get("death_kind"));
		assertNotNull("still records where the death happened", e.get("location"));
		assertFalse("items_lost OMITTED when the post-death containers can't be trusted", e.containsKey("items_lost"));
		assertNull("death is consumed", deathPending(plugin));
	}

	@Test
	public void safeDeathOmitsItemsLostEvenOnSettlePath() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Map<Integer, Long> pre = new LinkedHashMap<>();
		pre.put(4151, 1L);
		plugin.death.deathPending = new Death.DeathPending(null, "safe", pre, 5);

		Map<Integer, Long> post = new LinkedHashMap<>();
		plugin.death.resolveDeathPending(post, true);

		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("death", e.get("type"));
		assertEquals("safe", e.get("death_kind"));
		assertFalse("safe deaths never carry items_lost", e.containsKey("items_lost"));
	}

	@Test
	public void conflictingClickDoesNotKillPendingAndRealDropStillLogs() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		ItemContainer inv = container(20997, 1);
		when(client.getItemContainer(InventoryID.INVENTORY)).thenReturn(inv);
		when(client.getVarbitValue(Varbits.IN_WILDERNESS)).thenReturn(0);
		when(client.getTickCount()).thenReturn(10);
		inject(plugin, "client", client);

		plugin.onMenuOptionClicked(menu("Drop", "", 20997));
		assertNotNull("drop armed a pending", invDeltaPending(plugin));

		plugin.onMenuOptionClicked(menu("Yes", "", 20997));
		assertNotNull("pending survives the confirmation click", invDeltaPending(plugin));

		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,20997, 0, 0L, 12);
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("drop", e.get("type"));
		assertEquals(20997, e.get("item"));
		assertEquals(1L, e.get("qty"));
	}

	@Test
	public void raidChestEmitsLootOnceThenDedupes() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		ItemManager im = mock(ItemManager.class);
		when(im.getItemPrice(anyInt())).thenReturn(1000L);
		inject(plugin, "itemManager", im);
		Client client = mock(Client.class);
		ItemContainer reward = container(20997, 1, 995, 250000);
		when(client.getItemContainer(581)).thenReturn(reward);
		inject(plugin, "client", client);

		plugin.kills.handleChestLootWidgetLoaded(539);
		assertEquals(1, plugin.events.pendingEvents.size());
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("loot", e.get("type"));
		assertEquals("Chambers of Xeric", e.get("source_name"));
		assertEquals("event", e.get("source_type"));
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> items = (List<Map<String, Object>>) e.get("items");
		assertEquals(2, items.size());

		plugin.kills.handleChestLootWidgetLoaded(539);
		assertEquals("re-opened chest deduped", 1, plugin.events.pendingEvents.size());
	}

	@Test
	public void unavailableChestItemArrayDoesNotThrowOrLatchLooted() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();inject(plugin,"config",onConfig());
		Client client=mock(Client.class);ItemContainer reward=mock(ItemContainer.class);
		when(client.getItemContainer(581)).thenReturn(reward);inject(plugin,"client",client);
		when(reward.getItems()).thenReturn(null);plugin.kills.handleChestLootWidgetLoaded(539);
		assertTrue(plugin.events.pendingEvents.isEmpty());
		when(reward.getItems()).thenReturn(new Item[]{new Item(995,100)});plugin.kills.handleChestLootWidgetLoaded(539);
		assertEquals(1,plugin.events.pendingEvents.size());
	}

	@Test
	public void emptyOrAbsentRewardContainerEmitsNothing() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		when(client.getItemContainer(581)).thenReturn(null);
		inject(plugin, "client", client);
		plugin.kills.handleChestLootWidgetLoaded(539);
		assertTrue("no fabricated loot from an unreadable container", plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void unknownWidgetGroupIsIgnored() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		inject(plugin, "client", mock(Client.class));
		plugin.kills.handleChestLootWidgetLoaded(12);
		assertTrue(plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void containerSnapshotOnlyWhenPresent() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		ItemManager im = mock(ItemManager.class);
		when(im.getItemPrice(anyInt())).thenReturn(2L);
		inject(plugin, "itemManager", im);

		Map<String, Object> snap = new LinkedHashMap<>();
		plugin.snapshots.addContainerSnapshot(snap, "looting_bag", null);
		assertFalse("absent container adds no block", snap.containsKey("looting_bag"));

		ItemContainer bag = container(560, 10);
		when(bag.getId()).thenReturn(516);
		plugin.snapshots.addContainerSnapshot(snap, "looting_bag", bag);
		assertFalse("a container the client kept from before this login is not a reading", snap.containsKey("looting_bag"));

		plugin.snapshots.containerObservedAtMs.put(516, 1_700_000_000_123L);
		plugin.snapshots.addContainerSnapshot(snap, "looting_bag", bag);
		@SuppressWarnings("unchecked")
		Map<String, Object> block = (Map<String, Object>) snap.get("looting_bag");
		assertNotNull(block);
		assertEquals(20L, block.get("value_gp"));
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> items = (List<Map<String, Object>>) block.get("items");
		assertEquals(1, items.size());
		assertEquals(560, items.get(0).get("id"));
		assertEquals(1_700_000_000L, block.get("observed_at"));
	}

	private static OffBookPendings.InvDeltaPending invDeltaPending(AccountConnectPlugin plugin) throws Exception
	{
		Field f = OffBookPendings.class.getDeclaredField("invDeltaPendings");
		f.setAccessible(true);
		java.util.Deque<?> d = (java.util.Deque<?>) f.get(plugin.offBook);
		return d.isEmpty() ? null : (OffBookPendings.InvDeltaPending) d.peekFirst();
	}

	private static void armPending(AccountConnectPlugin plugin, OffBookPendings.InvDeltaPending p)
		throws Exception
	{
		Field f = OffBookPendings.class.getDeclaredField("invDeltaPendings");
		f.setAccessible(true);
		@SuppressWarnings("unchecked")
		java.util.Deque<OffBookPendings.InvDeltaPending> d =
			(java.util.Deque<OffBookPendings.InvDeltaPending>) f.get(plugin.offBook);
		d.clear();
		if (p != null)
		{
			d.addLast(p);
		}
	}

	private static Death.DeathPending deathPending(AccountConnectPlugin plugin)
	{
		return plugin.death.deathPending;
	}
}
