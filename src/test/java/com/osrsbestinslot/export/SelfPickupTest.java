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
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class SelfPickupTest
{
	private static final int CHAPS = 2495;
	private static final int DIAMOND = 1617;
	private static final int COINS = 995;
	private static final int POT = 1931;
	private static final int TILE_X = 3210;
	private static final int TILE_Y = 3420;

	@Test
	public void dropThreeThenPickTwoBackUp() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1, DIAMOND, 1, COINS, 10);

		tick(plugin, 100);
		plugin.onMenuOptionClicked(menu("Drop", "", CHAPS));
		tick(plugin, 105);
		plugin.onMenuOptionClicked(menu("Drop", "", DIAMOND));
		tick(plugin, 108);
		plugin.onMenuOptionClicked(menu("Drop", "", COINS));

		setInventory(plugin);
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,CHAPS, 0, 0L, 100);
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,DIAMOND, 0, 0L, 105);
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,COINS, 0, 0L, 108);

		assertEquals("all three drops must emit", 3, eventsOfType(plugin, "drop").size());

		tick(plugin, 140);
		plugin.onMenuOptionClicked(menu("Take", "Uncut diamond", DIAMOND));
		setInventory(plugin, DIAMOND, 1);
		plugin.onItemContainerChanged(containerChanged(plugin));

		tick(plugin, 150);
		plugin.onMenuOptionClicked(menu("Take", "Coins", COINS));
		setInventory(plugin, DIAMOND, 1, COINS, 10);
		plugin.onItemContainerChanged(containerChanged(plugin));

		List<Integer> picked = eventsOfType(plugin, "pickup");
		assertEquals("both self-pickups must emit exactly once: " + picked, 2, picked.size());
		assertTrue("diamond self-pickup lost", picked.contains(DIAMOND));
		assertTrue("coin self-pickup lost", picked.contains(COINS));
	}

	@Test
	public void oneDropThenPickItBackUp() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(DIAMOND, 1);
		tick(plugin, 100);
		plugin.onMenuOptionClicked(menu("Drop", "", DIAMOND));
		setInventory(plugin);
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,DIAMOND, 0, 0L, 100);
		assertEquals("the single drop must emit", 1, eventsOfType(plugin, "drop").size());

		tick(plugin, 140);
		plugin.onMenuOptionClicked(menu("Take", "Uncut diamond", DIAMOND));
		setInventory(plugin, DIAMOND, 1);
		plugin.onItemContainerChanged(containerChanged(plugin));
		assertEquals("self-pickup after own drop must emit", 1, eventsOfType(plugin, "pickup").size());
	}

	@Test
	public void barePickupWithNoPrecedingDrop() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin();
		tick(plugin, 200);
		plugin.onMenuOptionClicked(menu("Take", "Uncut diamond", DIAMOND));
		setInventory(plugin, DIAMOND, 1);
		plugin.onItemContainerChanged(containerChanged(plugin));
		assertEquals("bare pickup must emit", 1, eventsOfType(plugin, "pickup").size());
	}

	@Test
	public void aRealGroundTakeEmitsItsPickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin();
		tick(plugin, 200);
		plugin.onMenuOptionClicked(groundTake("Pot", POT));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(containerChanged(plugin));
		assertEquals("a ground Take carries its item id in the entry identifier, not getItemId()",
			1, eventsOfType(plugin, "pickup").size());
		assertEquals(Integer.valueOf(POT), eventsOfType(plugin, "pickup").get(0));
	}

	@Test
	public void aTakeWithNoUsableIdAnywhereStillEmitsNothing() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin();
		tick(plugin, 200);
		plugin.onMenuOptionClicked(groundTake("Pot", -1));
		setInventory(plugin, POT, 1);
		plugin.onItemContainerChanged(containerChanged(plugin));
		assertEquals(0, eventsOfType(plugin, "pickup").size());
	}

	@Test
	public void theIdentifierFallbackDoesNotApplyToOtherOpcodes() throws Exception
	{
		MenuOptionClicked drop = mock(MenuOptionClicked.class);
		when(drop.getMenuOption()).thenReturn("Drop");
		when(drop.getItemId()).thenReturn(-1);
		when(drop.getId()).thenReturn(7);
		assertEquals("a Drop must never adopt the option index as an item id",
			-1, OffBookPendings.offBookItemId(drop, "drop"));
	}

	@Test
	public void aTakeOnANonGroundOpcodeNeverAdoptsItsIdentifier()
	{
		MenuOptionClicked m = mock(MenuOptionClicked.class);
		when(m.getMenuOption()).thenReturn("Take");
		when(m.getItemId()).thenReturn(-1);
		when(m.getId()).thenReturn(9764864);
		when(m.getMenuAction()).thenReturn(net.runelite.api.MenuAction.CC_OP_LOW_PRIORITY);
		assertEquals("only a ground-item opcode puts an item id in the identifier",
			-1, OffBookPendings.offBookItemId(m, "pickup"));
	}

	@Test
	public void everyGroundItemOpcodeCarriesItsItemIdInTheIdentifier()
	{
		for (net.runelite.api.MenuAction a : new net.runelite.api.MenuAction[]{
			net.runelite.api.MenuAction.GROUND_ITEM_FIRST_OPTION,
			net.runelite.api.MenuAction.GROUND_ITEM_SECOND_OPTION,
			net.runelite.api.MenuAction.GROUND_ITEM_THIRD_OPTION,
			net.runelite.api.MenuAction.GROUND_ITEM_FOURTH_OPTION,
			net.runelite.api.MenuAction.GROUND_ITEM_FIFTH_OPTION})
		{
			MenuOptionClicked m = mock(MenuOptionClicked.class);
			when(m.getItemId()).thenReturn(-1);
			when(m.getId()).thenReturn(POT);
			when(m.getMenuAction()).thenReturn(a);
			assertEquals(a.toString(), POT, OffBookPendings.offBookItemId(m, "pickup"));
		}
	}

	@Test
	public void aNormalInventoryActionStillUsesGetItemId()
	{
		MenuOptionClicked drop = mock(MenuOptionClicked.class);
		when(drop.getItemId()).thenReturn(1931);
		when(drop.getId()).thenReturn(7);
		assertEquals(1931, OffBookPendings.offBookItemId(drop, "drop"));
	}

	@Test
	public void liveShapeThreeConfirmedDropsThenTake() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1, DIAMOND, 1, COINS, 10);
		tick(plugin, 100);
		plugin.onMenuOptionClicked(menu("Drop", "", CHAPS));
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,CHAPS, 0, 0L, 100);
		tick(plugin, 105);
		plugin.onMenuOptionClicked(menu("Drop", "", DIAMOND));
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,DIAMOND, 0, 0L, 105);
		tick(plugin, 108);
		plugin.onMenuOptionClicked(menu("Drop", "", COINS));
		OffBookHooks.resolveDropPendingOnGroundSpawn(plugin.offBook,COINS, 0, 0L, 108);
		setInventory(plugin);
		assertEquals("live shape: all three drops emitted", 3, eventsOfType(plugin, "drop").size());

		tick(plugin, 140);
		plugin.onMenuOptionClicked(menu("Take", "Uncut diamond", DIAMOND));
		setInventory(plugin, DIAMOND, 1);
		plugin.onItemContainerChanged(containerChanged(plugin));
		assertEquals("the self-pickup after the live drop shape must emit",
			1, eventsOfType(plugin, "pickup").size());
	}

	@Test
	public void staleUnconfirmedDropDoesNotSwallowALaterPickup() throws Exception
	{
		AccountConnectPlugin plugin = newPlugin(CHAPS, 1);
		tick(plugin, 100);
		plugin.onMenuOptionClicked(menu("Drop", "", CHAPS));

		tick(plugin, 102);
		plugin.onMenuOptionClicked(menu("Take", "Uncut diamond", DIAMOND));
		setInventory(plugin, CHAPS, 1, DIAMOND, 1);
		plugin.onItemContainerChanged(containerChanged(plugin));
		assertEquals("a stale drop pending must not swallow a real pickup",
			1, eventsOfType(plugin, "pickup").size());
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

	private static net.runelite.api.events.ItemContainerChanged containerChanged(AccountConnectPlugin plugin)
		throws Exception
	{
		ItemContainer inv = client(plugin).getItemContainer(InventoryID.INVENTORY);
		return new net.runelite.api.events.ItemContainerChanged(InventoryID.INVENTORY.getId(), inv);
	}

	private static List<Integer> eventsOfType(AccountConnectPlugin plugin, String type)
	{
		List<Integer> out = new ArrayList<>();
		for (Map<String, Object> e : plugin.events.pendingEvents)
		{
			if (type.equals(e.get("type")))
			{
				out.add((Integer) e.get("item"));
			}
		}
		return out;
	}

	private static MenuOptionClicked groundTake(String name, int itemId)
	{
		return groundTakeAt(name, itemId, TILE_X, TILE_Y);
	}

	private static void inject(Object target, String field, Object value) throws Exception
	{
		Field f = AccountConnectPlugin.class.getDeclaredField(field);
		f.setAccessible(true);
		f.set(target, value);
	}
}
