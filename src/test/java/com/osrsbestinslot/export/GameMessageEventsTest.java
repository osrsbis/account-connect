package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.gameState;
import static com.osrsbestinslot.export.TestPlugins.inject;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.WorldChanged;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class GameMessageEventsTest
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

	private static ItemContainer worn(int[]... items)
	{
		ItemContainer c = mock(ItemContainer.class);
		Item[] a = new Item[items.length];
		for (int i = 0; i < items.length; i++)
		{
			a[i] = new Item(items[i][0], items[i][1]);
		}
		when(c.getItems()).thenReturn(a);
		return c;
	}

	private static AccountConnectPlugin plug() throws Exception
	{
		AccountConnectPlugin p = new AccountConnectPlugin();
		inject(p, "config", onConfig());
		return p;
	}

	@Test
	public void firstEquipChangeOnlyBaselines() throws Exception
	{
		AccountConnectPlugin p = plug();
		p.session.handleEquipmentChanged(worn(new int[]{1234, 1}));
		assertTrue("first observation = baseline, no event", p.events.pendingEvents.isEmpty());
	}

	@Test
	public void equipThenUnequipEmitted() throws Exception
	{
		AccountConnectPlugin p = plug();
		p.session.handleEquipmentChanged(worn(new int[]{1234, 1}));
		p.session.handleEquipmentChanged(worn(new int[]{1234, 1}, new int[]{5678, 1}));
		assertEquals(1, p.events.pendingEvents.size());
		Map<String, Object> ev = p.events.pendingEvents.get(0);
		assertEquals("equip_change", ev.get("type"));
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> equipped = (List<Map<String, Object>>) ev.get("equipped");
		assertEquals(1, equipped.size());
		assertEquals(5678, equipped.get(0).get("id"));
		assertNull(ev.get("unequipped"));

		p.session.handleEquipmentChanged(worn(new int[]{5678, 1}));
		Map<String, Object> ev2 = p.events.pendingEvents.get(1);
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> un = (List<Map<String, Object>>) ev2.get("unequipped");
		assertEquals(1, un.size());
		assertEquals(1234, un.get(0).get("id"));
		assertNull(ev2.get("equipped"));
	}

	@Test
	public void equipChangeIsSilentWithoutALinkedToken() throws Exception
	{
		AccountConnectPlugin p = new AccountConnectPlugin();
		inject(p, "config", new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return "";
			}
		});
		p.session.handleEquipmentChanged(worn(new int[]{1234, 1}));
		p.session.handleEquipmentChanged(worn(new int[]{1234, 1}, new int[]{5678, 1}));
		assertTrue("no token = no events", p.events.pendingEvents.isEmpty());
	}

	@Test
	public void killCountParsedAndCommaStripped() throws Exception
	{
		AccountConnectPlugin p = plug();
		p.kills.emitParsedMilestones("Your Zulrah kill count is: 1,024");
		assertEquals("exactly one event", 1, p.events.pendingEvents.size());
		Map<String, Object> e = p.events.pendingEvents.get(0);
		assertEquals("kill_count", e.get("type"));
		assertEquals("comma-stripped count", 1024L, e.get("count"));
		assertNull("raw chat text is excluded", e.get("text"));
		assertEquals("Zulrah", e.get("source"));
	}

	@Test
	public void raidWintertodtAndLapCountsAreSent() throws Exception
	{
		AccountConnectPlugin p = plug();
		p.kills.emitParsedMilestones("Your completed Tombs of Amascut: Expert Mode count is: 214.");
		p.kills.emitParsedMilestones("Your subdued Wintertodt count is: 1,302.");
		p.kills.emitParsedMilestones("Your Seers' Village Rooftop lap count is: 88.");
		p.kills.emitParsedMilestones("Your completion count for the Theatre of Blood is: 12.");
		assertEquals(4, p.events.pendingEvents.size());
		Map<String, Object> raid = p.events.pendingEvents.get(0);
		assertEquals("Tombs of Amascut: Expert Mode", raid.get("source"));
		assertEquals("completed", raid.get("kind"));
		assertEquals(214L, raid.get("count"));
		assertEquals("Wintertodt", p.events.pendingEvents.get(1).get("source"));
		assertEquals("subdued", p.events.pendingEvents.get(1).get("kind"));
		assertEquals(1302L, p.events.pendingEvents.get(1).get("count"));
		assertEquals("Seers' Village Rooftop lap", p.events.pendingEvents.get(2).get("source"));
		assertEquals("count", p.events.pendingEvents.get(2).get("kind"));
		assertEquals(88L, p.events.pendingEvents.get(2).get("count"));
		assertEquals("Theatre of Blood", p.events.pendingEvents.get(3).get("source"));
	}

	@Test
	public void aCountWordElsewhereInALineIsNotACount() throws Exception
	{
		AccountConnectPlugin p = plug();
		p.kills.emitParsedMilestones("Your reward is: 5 coins.");
		p.kills.emitParsedMilestones("Your completed tasks are shown in the journal.");
		assertTrue(p.events.pendingEvents.isEmpty());
	}

	@Test
	public void petParsed() throws Exception
	{
		AccountConnectPlugin p = plug();
		p.kills.emitParsedMilestones("You have a funny feeling like you're being followed.");
		assertEquals(1, p.events.pendingEvents.size());
		assertEquals("pet", p.events.pendingEvents.get(0).get("type"));
	}

	@Test
	public void ordinaryGameMessageEmitsNothing() throws Exception
	{
		AccountConnectPlugin p = plug();
		p.kills.emitParsedMilestones("Oh dear, you are dead!");
		assertTrue("no milestone false-positive, and no raw chat line either", p.events.pendingEvents.isEmpty());
	}

	@Test
	public void milestonesAreSilentWithoutALinkedToken() throws Exception
	{
		AccountConnectPlugin p = new AccountConnectPlugin();
		inject(p, "config", new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return "";
			}
		});
		p.kills.emitParsedMilestones("Your Zulrah kill count is: 1,024");
		assertTrue("no token = no events", p.events.pendingEvents.isEmpty());
	}

	@Test
	public void worldHopEmitsFromToAndSuppressesLogin() throws Exception
	{
		AccountConnectPlugin p = plug();
		Client c = mock(Client.class);
		inject(p, "client", c);
		when(c.getWorld()).thenReturn(302);
		p.onWorldChanged(mock(WorldChanged.class));
		assertTrue("login world change suppressed", p.events.pendingEvents.isEmpty());
		when(c.getWorld()).thenReturn(330);
		p.onWorldChanged(mock(WorldChanged.class));
		Map<String, Object> e = p.events.pendingEvents.get(0);
		assertEquals("world_hop", e.get("type"));
		assertEquals(302, e.get("from"));
		assertEquals(330, e.get("to"));
	}

	@Test
	public void aHopSeenWhileHoppingIsSentInTheNewWorld() throws Exception
	{
		AccountConnectPlugin p = plug();
		Client c = mock(Client.class);
		inject(p, "client", c);
		when(c.getWorld()).thenReturn(302);
		when(c.getGameState()).thenReturn(GameState.LOGGED_IN);
		p.onWorldChanged(mock(WorldChanged.class));
		when(c.getWorld()).thenReturn(330);
		when(c.getGameState()).thenReturn(GameState.HOPPING);
		p.onWorldChanged(mock(WorldChanged.class));
		assertTrue("not while the mode is unknown", hops(p).isEmpty());
		p.session.finishPendingWorldHop();
		assertTrue("still hopping", hops(p).isEmpty());
		when(c.getGameState()).thenReturn(GameState.LOGGED_IN);
		p.session.finishPendingWorldHop();
		assertEquals(1, hops(p).size());
		assertEquals(302, hops(p).get(0).get("from"));
		assertEquals(330, hops(p).get(0).get("to"));
		p.session.finishPendingWorldHop();
		assertEquals("once", 1, hops(p).size());
	}

	@Test
	public void worldPicksOnTheLoginScreenAreNotDeferredAsAHop() throws Exception
	{
		AccountConnectPlugin p = plug();
		Client c = mock(Client.class);
		inject(p, "client", c);
		when(c.getGameState()).thenReturn(GameState.LOGIN_SCREEN);
		when(c.getWorld()).thenReturn(302);
		p.onWorldChanged(mock(WorldChanged.class));
		when(c.getWorld()).thenReturn(330);
		p.onWorldChanged(mock(WorldChanged.class));
		p.events.pendingEvents.clear();
		when(c.getGameState()).thenReturn(GameState.LOGGED_IN);
		p.session.finishPendingWorldHop();
		assertTrue(hops(p).isEmpty());
	}

	@Test
	public void firstHopAfterLoginToTheAlreadySelectedWorldIsLogged() throws Exception
	{
		AccountConnectPlugin p = plug();
		Client c = mock(Client.class);
		inject(p, "client", c);
		when(c.getWorld()).thenReturn(308);
		p.onGameStateChanged(gameState(GameState.LOGIN_SCREEN));
		p.onGameStateChanged(gameState(GameState.LOGGING_IN));
		p.onGameStateChanged(gameState(GameState.LOGGED_IN));
		p.events.pendingEvents.clear();
		when(c.getWorld()).thenReturn(301);
		p.onWorldChanged(mock(WorldChanged.class));
		assertEquals("first hop of the session is logged", 1, hops(p).size());
		assertEquals(308, hops(p).get(0).get("from"));
		assertEquals(301, hops(p).get(0).get("to"));
	}

	@Test
	public void loggedInAfterAHopDoesNotDoubleOrLoseTheHop() throws Exception
	{
		AccountConnectPlugin p = plug();
		Client c = mock(Client.class);
		inject(p, "client", c);
		when(c.getWorld()).thenReturn(308);
		p.onGameStateChanged(gameState(GameState.LOGGED_IN));
		p.events.pendingEvents.clear();
		p.onGameStateChanged(gameState(GameState.HOPPING));
		when(c.getWorld()).thenReturn(301);
		p.onWorldChanged(mock(WorldChanged.class));
		p.onGameStateChanged(gameState(GameState.LOGGED_IN));
		when(c.getWorld()).thenReturn(330);
		p.onGameStateChanged(gameState(GameState.HOPPING));
		p.onWorldChanged(mock(WorldChanged.class));
		p.onGameStateChanged(gameState(GameState.LOGGED_IN));
		List<Map<String, Object>> h = hops(p);
		assertEquals(2, h.size());
		assertEquals(308, h.get(0).get("from"));
		assertEquals(301, h.get(0).get("to"));
		assertEquals(301, h.get(1).get("from"));
		assertEquals(330, h.get(1).get("to"));
	}

	@Test
	public void loggedInBeforeWorldChangedOnAHopKeepsTheOldWorld() throws Exception
	{
		AccountConnectPlugin p = plug();
		Client c = mock(Client.class);
		inject(p, "client", c);
		when(c.getWorld()).thenReturn(308);
		p.onGameStateChanged(gameState(GameState.LOGGED_IN));
		p.onGameStateChanged(gameState(GameState.HOPPING));
		when(c.getWorld()).thenReturn(301);
		p.onGameStateChanged(gameState(GameState.LOGGED_IN));
		p.onWorldChanged(mock(WorldChanged.class));
		List<Map<String, Object>> h = hops(p);
		assertEquals(1, h.size());
		assertEquals(308, h.get(0).get("from"));
		assertEquals(301, h.get(0).get("to"));
	}

	@Test
	public void loginToAnotherWorldIsStillNotAHop() throws Exception
	{
		AccountConnectPlugin p = plug();
		Client c = mock(Client.class);
		inject(p, "client", c);
		when(c.getWorld()).thenReturn(308);
		p.onGameStateChanged(gameState(GameState.LOGIN_SCREEN));
		when(c.getWorld()).thenReturn(420);
		p.onWorldChanged(mock(WorldChanged.class));
		p.onGameStateChanged(gameState(GameState.LOGGED_IN));
		assertTrue("no hop at login", hops(p).isEmpty());
	}

	private static List<Map<String, Object>> hops(AccountConnectPlugin p)
	{
		List<Map<String, Object>> out = new java.util.ArrayList<>();
		for (Map<String, Object> e : p.events.pendingEvents)
		{
			if ("world_hop".equals(e.get("type")))
			{
				out.add(e);
			}
		}
		return out;
	}
}
