package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.inject;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;
import net.runelite.api.Actor;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.StatChanged;
import org.junit.Test;

public class SessionEventFieldsTest
{
	private static final String TOKEN = "0123456789abcdef0123456789abcdef";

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

	private static AccountConnectPlugin linkedPlugin() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		inject(plugin, "activeRsn", "TestPlayer");
		inject(plugin, "activeHash", "42");
		plugin.session.sessionActive = true;
		return plugin;
	}

	private static Map<String, Object> snapshotWithNetWorth(long net)
	{
		Map<String, Object> wealth = new LinkedHashMap<>();
		wealth.put("net_worth_gp", net);
		Map<String, Object> snap = new LinkedHashMap<>();
		snap.put("wealth", wealth);
		return snap;
	}

	@Test
	public void logoutReasonManualWhenNotIdle() throws Exception
	{
		AccountConnectPlugin plugin = linkedPlugin();
		plugin.session.sessionStartMillis = System.currentTimeMillis() - 60_000L;
		plugin.session.lastKeyboardIdleTicks = 3;
		plugin.session.lastMouseIdleTicks = 1;
		plugin.session.trackLogout();
		assertEquals("manual", plugin.events.pendingEvents.get(0).get("reason"));
	}

	@Test
	public void logoutReasonIdleWhenIdleTicksHigh() throws Exception
	{
		AccountConnectPlugin plugin = linkedPlugin();
		plugin.session.sessionStartMillis = System.currentTimeMillis() - 60_000L;
		plugin.session.lastKeyboardIdleTicks = 15_000;
		plugin.session.lastMouseIdleTicks = 15_000;
		plugin.session.trackLogout();
		assertEquals("idle", plugin.events.pendingEvents.get(0).get("reason"));
	}

	@Test
	public void logoutReasonManualAfterShortPauseCountedInClientTicks() throws Exception
	{
		AccountConnectPlugin plugin = linkedPlugin();
		plugin.session.sessionStartMillis = System.currentTimeMillis() - 60_000L;
		plugin.session.lastKeyboardIdleTicks = 1_400;
		plugin.session.lastMouseIdleTicks = 1_400;
		plugin.session.trackLogout();
		assertEquals("manual", plugin.events.pendingEvents.get(0).get("reason"));
	}

	@Test
	public void logoutReasonSixHourCapWhenSessionNearSixHours() throws Exception
	{
		AccountConnectPlugin plugin = linkedPlugin();
		plugin.session.sessionStartMillis = System.currentTimeMillis() - (6L * 60L * 60L * 1000L);
		plugin.session.lastKeyboardIdleTicks = 0;
		plugin.session.lastMouseIdleTicks = 0;
		plugin.session.trackLogout();
		assertEquals("six_hour_cap", plugin.events.pendingEvents.get(0).get("reason"));
	}

	@Test
	public void connectionLostEmitsLogoutWithReason() throws Exception
	{
		AccountConnectPlugin plugin = linkedPlugin();
		plugin.session.sessionStartMillis = System.currentTimeMillis() - 60_000L;
		GameStateChanged ev = new GameStateChanged();
		ev.setGameState(GameState.CONNECTION_LOST);
		plugin.onGameStateChanged(ev);

		assertEquals(1, plugin.events.pendingEvents.size());
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("logout", e.get("type"));
		assertEquals("connection_lost", e.get("reason"));
		assertFalse("connection loss ends the session", plugin.session.sessionActive);
	}

	@Test
	public void logoutCarriesWealthFromLastSnapshot() throws Exception
	{
		AccountConnectPlugin plugin = linkedPlugin();
		plugin.session.sessionStartMillis = System.currentTimeMillis() - 60_000L;
		plugin.uploader.lastBuiltSnapshot = snapshotWithNetWorth(1_234_567L);
		plugin.session.trackLogout();
		assertEquals(1_234_567L, plugin.events.pendingEvents.get(0).get("wealth"));
	}

	@Test
	public void loginCarriesWealthFromLastSnapshot() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		Player player = mock(Player.class);
		when(client.getLocalPlayer()).thenReturn(player);
		when(player.getName()).thenReturn("TestPlayer");
		when(client.getAccountHash()).thenReturn(42L);
		inject(plugin, "client", client);
		plugin.uploader.lastBuiltSnapshot = snapshotWithNetWorth(555L);

		boolean newLogin = plugin.session.trackSessionStart();
		assertTrue(newLogin);
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("login", e.get("type"));
		assertEquals(555L, e.get("wealth"));
	}

	@Test
	public void noNetWorthBeforeTheBankIsRead() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		Map<String, Object> wealth = new LinkedHashMap<>();
		wealth.put("net_worth_gp", null);
		wealth.put("inventory_gp", 300L);
		wealth.put("equipment_gp", 200L);
		Map<String, Object> snap = new LinkedHashMap<>();
		snap.put("wealth", wealth);
		plugin.uploader.lastBuiltSnapshot = snap;
		assertNull("inventory + gear alone is not net worth", plugin.session.lastKnownNetWorth());
	}

	@Test
	public void levelUpCarriesXp() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		when(client.getSkillExperience(Skill.ATTACK)).thenReturn(13_363);
		inject(plugin, "client", client);

		plugin.onStatChanged(new StatChanged(Skill.ATTACK, 12_000, 24, 24));
		plugin.onStatChanged(new StatChanged(Skill.ATTACK, 13_363, 25, 25));

		assertEquals(1, plugin.events.pendingEvents.size());
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("level_up", e.get("type"));
		assertEquals(25, e.get("level"));
		assertEquals(13_363, e.get("xp"));
	}

	@Test
	public void deathDefersThenCarriesLocationAndKind() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		Player player = mock(Player.class);
		WorldPoint wp = new WorldPoint(3200, 3200, 0);
		when(client.getLocalPlayer()).thenReturn(player);
		when(player.getWorldLocation()).thenReturn(wp);
		inject(plugin, "client", client);

		plugin.onActorDeath(new ActorDeath((Actor) player));
		assertTrue("death emit is deferred to the settle/logout resolve", plugin.events.pendingEvents.isEmpty());

		plugin.death.resolveDeathPending(new LinkedHashMap<>(), true);
		assertEquals(1, plugin.events.pendingEvents.size());
		Map<String, Object> e = plugin.events.pendingEvents.get(0);
		assertEquals("death", e.get("type"));
		assertEquals("safe", e.get("death_kind"));
		assertFalse("safe death carries no items_lost (not a transfer)", e.containsKey("items_lost"));
		@SuppressWarnings("unchecked")
		Map<String, Object> loc = (Map<String, Object>) e.get("location");
		assertEquals(wp.getRegionID(), loc.get("region_id"));
		assertEquals(0, loc.get("plane"));
	}
}
