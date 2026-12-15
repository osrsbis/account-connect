package com.osrsbestinslot.export;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.InventoryID;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;
import net.runelite.api.Skill;
import net.runelite.api.WorldType;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.kit.KitType;
import net.runelite.client.game.ItemManager;
import org.junit.Before;
import org.junit.Test;

public class SettledAccountReadsTest
{
	private AccountConnectPlugin plugin;
	private Client client;
	private Player player;
	private int tick = 1000;

	@Before
	public void setUp() throws Exception
	{
		plugin = new AccountConnectPlugin();
		inject("config", new AccountConnectConfig()
		{
		});
		inject("gson", new com.google.gson.Gson());
		ItemManager items = mock(ItemManager.class);
		when(items.getItemPrice(anyInt())).thenReturn(10L);
		inject("itemManager", items);
		client = mock(Client.class);
		player = mock(Player.class);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getLocalPlayer()).thenReturn(player);
		when(client.getAccountHash()).thenReturn(42L);
		when(client.getWorldType()).thenReturn(EnumSet.noneOf(WorldType.class));
		when(client.getRealSkillLevel(Skill.HITPOINTS)).thenReturn(10);
		when(client.getTickCount()).thenAnswer(i -> tick);
		when(client.getVarps()).thenReturn(new int[5000]);
		inject("client", client);
	}

	private void inject(String field, Object value) throws Exception
	{
		Field f = AccountConnectPlugin.class.getDeclaredField(field);
		f.setAccessible(true);
		f.set(plugin, value);
	}

	private void login()
	{
		GameStateChanged gs = new GameStateChanged();
		gs.setGameState(GameState.LOGIN_SCREEN);
		plugin.onGameStateChanged(gs);
		gs.setGameState(GameState.LOGGED_IN);
		plugin.onGameStateChanged(gs);
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> snapshot() throws Exception
	{
		Method build = SnapshotBuilder.class.getDeclaredMethod("buildSnapshot");
		build.setAccessible(true);
		return (Map<String, Object>) build.invoke(plugin.snapshots);
	}

	private static Map<?, ?> flags(Map<String, Object> snap)
	{
		return (Map<?, ?>) snap.get("capture_flags");
	}

	private void wearing(int weapon)
	{
		PlayerComposition look = mock(PlayerComposition.class);
		when(look.getEquipmentId(any(KitType.class))).thenReturn(-1);
		when(look.getEquipmentId(KitType.WEAPON)).thenReturn(weapon);
		when(player.getPlayerComposition()).thenReturn(look);
	}

	@Test
	public void diariesAreSentOnlyOnceTheVariablesSettleSoAnAllZeroMapIsARealRead() throws Exception
	{
		when(client.getVarbitValue(4495)).thenReturn(1);
		login();
		assertNull("no diary map before the variables settle", snapshot().get("diaries_raw"));
		tick += AccountConnectPlugin.MEMBERS_SETTLE_TICKS;
		Map<?, ?> diaries = (Map<?, ?>) snapshot().get("diaries_raw");
		assertEquals(SnapshotBuilder.DIARIES.length, diaries.size());
		assertEquals(1, ((Map<?, ?>) diaries.get("lumbridge")).get("easy"));
		when(client.getVarbitValue(4495)).thenReturn(0);
		diaries = (Map<?, ?>) snapshot().get("diaries_raw");
		assertEquals("a settled all-zero map is sent as read", 0, ((Map<?, ?>) diaries.get("lumbridge")).get("easy"));
		when(client.getRealSkillLevel(Skill.HITPOINTS)).thenReturn(0);
		assertNull("not while the skills are unloaded", snapshot().get("diaries_raw"));
	}

	@Test
	public void anEmptyWornSetIsSentAsReadOnceTheVariablesSettle() throws Exception
	{
		wearing(-1);
		login();
		Map<String, Object> snap = snapshot();
		assertEquals("the game may still send the worn items", Boolean.FALSE, flags(snap).get("equipment_synced"));
		tick += AccountConnectPlugin.MEMBERS_SETTLE_TICKS;
		snap = snapshot();
		assertEquals(Boolean.TRUE, flags(snap).get("equipment_synced"));
		assertEquals(Map.of(), snap.get("equipment"));
		assertEquals(0L, ((Map<?, ?>) snap.get("wealth")).get("equipment_gp"));

		wearing(4151);
		assertEquals("an item shows as worn but its container is missing", Boolean.FALSE, flags(snapshot()).get("equipment_synced"));
		when(player.getPlayerComposition()).thenReturn(null);
		assertEquals("no appearance proves nothing", Boolean.FALSE, flags(snapshot()).get("equipment_synced"));
	}

	@Test
	public void anEmptyInventoryIsSentAsReadOnceTheVariablesSettle() throws Exception
	{
		wearing(-1);
		login();
		Map<String, Object> snap = snapshot();
		assertEquals("the game may still send the inventory", Boolean.FALSE, flags(snap).get("inventory_synced"));
		tick += AccountConnectPlugin.MEMBERS_SETTLE_TICKS;
		snap = snapshot();
		assertEquals(Boolean.TRUE, flags(snap).get("inventory_synced"));
		assertEquals(List.of(), snap.get("inventory"));
		assertEquals(0L, ((Map<?, ?>) snap.get("wealth")).get("inventory_gp"));

		when(client.getRealSkillLevel(Skill.HITPOINTS)).thenReturn(0);
		assertEquals("not while the skills are unloaded", Boolean.FALSE, flags(snapshot()).get("inventory_synced"));
		when(client.getRealSkillLevel(Skill.HITPOINTS)).thenReturn(10);
		ItemContainer inv = mock(ItemContainer.class);
		when(inv.getItems()).thenReturn(new Item[]{new Item(995, 100)});
		when(client.getItemContainer(InventoryID.INVENTORY)).thenReturn(inv);
		login();
		assertEquals("a container is a read before the variables settle", Boolean.TRUE,
			flags(snapshot()).get("inventory_synced"));
	}

	@Test
	public void theBossKillCountSourceNamesTheVarpsWhenTheyAreSent() throws Exception
	{
		login();
		Map<String, Object> snap = snapshot();
		assertNull(snap.get("kill_counts_raw"));
		assertEquals("none", flags(snap).get("boss_kc_source"));
		tick += AccountConnectPlugin.MEMBERS_SETTLE_TICKS;
		snap = snapshot();
		assertTrue(snap.containsKey("kill_counts_raw"));
		assertEquals("varps", flags(snap).get("boss_kc_source"));
	}

	@Test
	public void bankTabSizesAreSentOnlyOnceTheVariablesSettle() throws Exception
	{
		login();
		plugin.snapshots.lastBankItems = new Item[]{new Item(995, 100), new Item(530, 3)};
		Map<?, ?> bank = (Map<?, ?>) snapshot().get("bank");
		assertEquals(2, ((List<?>) bank.get("items")).size());
		assertFalse("no tab sizes before the variables settle", bank.containsKey("tab_sizes"));
		assertEquals("the placeholders need no variable", List.of(), bank.get("placeholders"));
		tick += AccountConnectPlugin.MEMBERS_SETTLE_TICKS;
		bank = (Map<?, ?>) snapshot().get("bank");
		assertEquals("settled zeros are real empty tabs", List.of(0, 0, 0, 0, 0, 0, 0, 0, 0), bank.get("tab_sizes"));
	}
}
