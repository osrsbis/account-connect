package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.container;
import static com.osrsbestinslot.export.TestPlugins.menu;
import static com.osrsbestinslot.export.TestPlugins.onConfig;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.EnumSet;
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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class RapidDropTest
{
	private static final int DEATH_RUNE = 560;
	private static final int TBOW = 20997;
	private static final int SCYTHE = 22486;
	private static final int FANG = 26219;

	@Test
	public void fourRapidDropsAllEmit() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin();
		int[] items = {TBOW, SCYTHE, FANG, DEATH_RUNE};

		for (int i = 0; i < items.length; i++)
		{
			tick(plugin, 100 + (i / 2));
			plugin.onMenuOptionClicked(menu("Drop", "", items[i]));
		}
		for (int i = 0; i < items.length; i++)
		{
			OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,items[i], 0, 0L, 101);
		}

		List<Integer> emitted = droppedItemIds(plugin);
		assertEquals("every real drop must emit exactly one event; lost drops = silent data loss",
			4, emitted.size());
		assertTrue("tbow drop lost", emitted.contains(TBOW));
		assertTrue("scythe drop lost", emitted.contains(SCYTHE));
		assertTrue("fang drop lost", emitted.contains(FANG));
		assertTrue("rune drop lost", emitted.contains(DEATH_RUNE));
	}

	@Test
	public void twoDropsOnTheSameTickBothEmit() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin();
		tick(plugin, 200);
		plugin.onMenuOptionClicked(menu("Drop", "", TBOW));
		plugin.onMenuOptionClicked(menu("Drop", "", SCYTHE));
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,TBOW, 0, 0L, 200);
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,SCYTHE, 0, 0L, 200);

		List<Integer> emitted = droppedItemIds(plugin);
		assertEquals("both same-tick drops must emit", 2, emitted.size());
		assertTrue(emitted.contains(TBOW));
		assertTrue(emitted.contains(SCYTHE));
	}

	@Test
	public void outOfOrderGroundSpawnsStillMatchTheirOwnDrop() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin();
		tick(plugin, 300);
		plugin.onMenuOptionClicked(menu("Drop", "", TBOW));
		plugin.onMenuOptionClicked(menu("Drop", "", SCYTHE));
		plugin.onMenuOptionClicked(menu("Drop", "", FANG));
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,FANG, 0, 0L, 300);
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,SCYTHE, 0, 0L, 300);
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,TBOW, 0, 0L, 300);

		List<Integer> emitted = droppedItemIds(plugin);
		assertEquals(3, emitted.size());
		assertTrue(emitted.contains(TBOW));
		assertTrue(emitted.contains(SCYTHE));
		assertTrue(emitted.contains(FANG));
	}

	@Test
	public void singleDropUnchanged() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin();
		tick(plugin, 400);
		plugin.onMenuOptionClicked(menu("Drop", "", DEATH_RUNE));
		assertNotNull("a single drop still arms", firstPending(plugin));
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,DEATH_RUNE, 0, 0L, 400);

		List<Integer> emitted = droppedItemIds(plugin);
		assertEquals(1, emitted.size());
		assertEquals(Integer.valueOf(DEATH_RUNE), emitted.get(0));
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals(5L, e.get("qty"));
		assertEquals(true, e.get("wilderness"));
		assertEquals(380, e.get("world"));
		assertEquals(false, e.get("world_members"));
		assertNotNull("location preserved", e.get("location"));
	}

	@Test
	public void aSecondSpawnForAnAlreadyEmittedDropDoesNotDuplicate() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin();
		tick(plugin, 500);
		plugin.onMenuOptionClicked(menu("Drop", "", TBOW));
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,TBOW, 0, 0L, 500);
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,TBOW, 0, 0L, 500);
		assertEquals("a drop must never emit twice", 1, droppedItemIds(plugin).size());
	}

	@Test
	public void inventoryRemovalAloneStillNeverFabricatesADrop() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin();
		tick(plugin, 600);
		plugin.onMenuOptionClicked(menu("Drop", "", TBOW));
		plugin.onMenuOptionClicked(menu("Drop", "", SCYTHE));
		OffBookHooks.resolveInvDeltaPending(plugin.offBook,0L, 0L, 601);
		assertTrue("no ground spawn = no drop, ever", plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void aTradeDoesNotArmOrEmitADrop() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin();
		tick(plugin, 700);
		plugin.onMenuOptionClicked(menu("Trade with", "Leegsonly", TBOW));
		assertNull("a trade click must not arm a drop pending", firstPending(plugin));
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,TBOW, 0, 0L, 700);
		assertTrue("a trade must never emit a drop", plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void anExpiredDropDoesNotBlockALaterDrop() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin();
		tick(plugin, 800);
		plugin.onMenuOptionClicked(menu("Drop", "", TBOW));
		tick(plugin, 900);
		plugin.onMenuOptionClicked(menu("Drop", "", SCYTHE));
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,SCYTHE, 0, 0L, 900);

		List<Integer> emitted = droppedItemIds(plugin);
		assertEquals("the later real drop must still emit", 1, emitted.size());
		assertEquals(Integer.valueOf(SCYTHE), emitted.get(0));
	}

	private static AccountConnectPlugin newPlugin() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		Player player = mock(Player.class);
		ItemContainer inv = container(TBOW, 1, SCYTHE, 1, FANG, 1, DEATH_RUNE, 5);
		when(client.getItemContainer(InventoryID.INVENTORY)).thenReturn(inv);
		when(client.getVarbitValue(Varbits.IN_WILDERNESS)).thenReturn(1);
		when(client.getTickCount()).thenReturn(100);
		when(client.getWorld()).thenReturn(380);
		when(client.getWorldType()).thenReturn(EnumSet.noneOf(net.runelite.api.WorldType.class));
		when(client.getLocalPlayer()).thenReturn(player);
		when(player.getWorldLocation()).thenReturn(new WorldPoint(3100, 3900, 0));
		inject(plugin, "client", client);
		return plugin;
	}

	private static void tick(AccountConnectPlugin plugin, int t) throws Exception
	{
		Field f = AccountConnectPlugin.class.getDeclaredField("client");
		f.setAccessible(true);
		Client c = (Client) f.get(plugin);
		when(c.getTickCount()).thenReturn(t);
	}

	private static List<Integer> droppedItemIds(AccountConnectPlugin plugin)
	{
		List<Integer> out = new ArrayList<>();
		for (Map<String, Object> e : plugin.events.pendingEvents)
		{
			if ("drop".equals(e.get("type")))
			{
				out.add((Integer) e.get("item"));
			}
		}
		return out;
	}

	private static OffBookPendings.InvDeltaPending firstPending(AccountConnectPlugin plugin) throws Exception
	{
		Field f = OffBookPendings.class.getDeclaredField("invDeltaPendings");
		f.setAccessible(true);
		java.util.Deque<?> d = (java.util.Deque<?>) f.get(plugin.offBook);
		return d.isEmpty() ? null : (OffBookPendings.InvDeltaPending) d.peekFirst();
	}

	private static void inject(Object target, String field, Object value) throws Exception
	{
		Field f = AccountConnectPlugin.class.getDeclaredField(field);
		f.setAccessible(true);
		f.set(target, value);
	}
}
