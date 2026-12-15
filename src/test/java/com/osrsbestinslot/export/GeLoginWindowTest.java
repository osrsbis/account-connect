package com.osrsbestinslot.export;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GrandExchangeOfferChanged;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class GeLoginWindowTest
{
	private static final String TOKEN = "0123456789abcdef0123456789abcdef";
	private static final long A = 111L;
	private static final long B = 222L;

	private AccountConnectPlugin p;
	private Client client;
	private int tick = 1000;
	private GameState gameState = GameState.LOGGED_IN;
	private long hash = A;
	private GrandExchangeOffer[] slots = new GrandExchangeOffer[8];

	private void setUp(GameState start) throws Exception
	{
		gameState = start;
		p = new AccountConnectPlugin();
		inject("config", new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return TOKEN;
			}
		});
		client = mock(Client.class);
		when(client.getTickCount()).thenAnswer(i -> tick);
		when(client.getGameState()).thenAnswer(i -> gameState);
		when(client.getAccountHash()).thenAnswer(i -> hash);
		when(client.getGrandExchangeOffers()).thenAnswer(i -> slots);
		inject("client", client);
		p.startUp();
	}

	private void inject(String field, Object value) throws Exception
	{
		Field f = AccountConnectPlugin.class.getDeclaredField(field);
		f.setAccessible(true);
		f.set(p, value);
	}

	private static GrandExchangeOffer o(GrandExchangeOfferState s, int item, int sold, int total, int price, int spent)
	{
		GrandExchangeOffer o = mock(GrandExchangeOffer.class);
		when(o.getState()).thenReturn(s);
		when(o.getItemId()).thenReturn(item);
		when(o.getQuantitySold()).thenReturn(sold);
		when(o.getTotalQuantity()).thenReturn(total);
		when(o.getPrice()).thenReturn((long) price);
		when(o.getSpent()).thenReturn((long) spent);
		return o;
	}

	private void offer(int slot, GrandExchangeOfferState s, int item, int sold, int total, int price, int spent)
	{
		GrandExchangeOffer offer = o(s, item, sold, total, price, spent);
		GrandExchangeOfferChanged ev = mock(GrandExchangeOfferChanged.class);
		when(ev.getOffer()).thenReturn(offer);
		when(ev.getSlot()).thenReturn(slot);
		p.onGrandExchangeOfferChanged(ev);
	}

	private void state(GameState s)
	{
		gameState = s;
		GameStateChanged gs = new GameStateChanged();
		gs.setGameState(s);
		p.onGameStateChanged(gs);
	}

	private List<Map<String, Object>> ge()
	{
		List<Map<String, Object>> out = new ArrayList<>();
		for (Map<String, Object> e : p.events.pendingEvents)
		{
			if (String.valueOf(e.get("type")).startsWith("ge_"))
			{
				out.add(e);
			}
		}
		return out;
	}

	private List<String> types()
	{
		List<String> out = new ArrayList<>();
		for (Map<String, Object> e : ge())
		{
			out.add((String) e.get("type"));
		}
		return out;
	}

	@Test
	public void aFreshClientLoginReplayBeforeLoggedInEmitsNothing() throws Exception
	{
		for (boolean knownHash : new boolean[]{false, true})
		{
			hash = -1L;
			setUp(GameState.LOGIN_SCREEN);
			state(GameState.LOGIN_SCREEN);
			state(GameState.LOGGING_IN);
			hash = knownHash ? A : -1L;
			offer(1, GrandExchangeOfferState.BOUGHT, 560, 10, 10, 250, 2500);
			offer(2, GrandExchangeOfferState.SELLING, 4151, 0, 1, 1_500_000, 0);
			tick += 3;
			state(GameState.LOADING);
			offer(3, GrandExchangeOfferState.BUYING, 1511, 3, 100, 5, 15);
			tick += 2;
			hash = A;
			state(GameState.LOGGED_IN);
			tick += 1;
			offer(1, GrandExchangeOfferState.BOUGHT, 560, 10, 10, 250, 2500);
			assertTrue("hash known=" + knownHash + ": the login replay is a baseline: " + types(), types().isEmpty());

			tick += 20;
			offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
			assertEquals("hash known=" + knownHash, Arrays.asList("ge_collect"), types());
			assertEquals(560, ge().get(0).get("item"));
		}
	}

	@Test
	public void anIdenticalReplayAfterAHopEmitsNothing() throws Exception
	{
		setUp(GameState.LOGGED_IN);
		offer(0, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		offer(0, GrandExchangeOfferState.BUYING, 560, 4, 10, 250, 1000);
		state(GameState.HOPPING);
		offer(0, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		state(GameState.LOADING);
		tick += 4;
		state(GameState.LOGGED_IN);
		tick += 3;
		offer(0, GrandExchangeOfferState.BUYING, 560, 4, 10, 250, 1000);
		assertEquals(Arrays.asList("ge_offer"), types());
	}

	@Test
	public void anOfferFinishedDuringAHopAndReplayedWhileLoggingInIsOneBuy() throws Exception
	{
		setUp(GameState.LOGGED_IN);
		offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		offer(1, GrandExchangeOfferState.BUYING, 560, 0, 10, 250, 0);
		state(GameState.HOPPING);
		offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		state(GameState.LOGGING_IN);
		tick += 2;
		offer(1, GrandExchangeOfferState.BOUGHT, 560, 10, 10, 250, 2500);
		state(GameState.LOADING);
		tick += 3;
		state(GameState.LOGGED_IN);
		offer(1, GrandExchangeOfferState.BOUGHT, 560, 10, 10, 250, 2500);
		tick += 10;
		offer(1, GrandExchangeOfferState.BOUGHT, 560, 10, 10, 250, 2500);
		assertEquals(Arrays.asList("ge_offer", "ge_buy"), types());
		assertEquals(10, ge().get(1).get("qty"));
	}

	@Test
	public void anEventWithNoAccountHashDoesNotClearTheSlots() throws Exception
	{
		setUp(GameState.LOGGED_IN);
		offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		offer(1, GrandExchangeOfferState.BUYING, 560, 0, 10, 250, 0);
		state(GameState.LOGIN_SCREEN);
		hash = -1L;
		state(GameState.LOGGING_IN);
		offer(1, GrandExchangeOfferState.BUYING, 560, 0, 10, 250, 0);
		offer(2, GrandExchangeOfferState.SOLD, 4151, 1, 1, 1_500_000, 1_500_000);
		hash = A;
		tick += 5;
		state(GameState.LOGGED_IN);
		offer(1, GrandExchangeOfferState.BOUGHT, 560, 10, 10, 250, 2500);
		assertEquals(Arrays.asList("ge_offer", "ge_buy"), types());
	}

	private void gameTick()
	{
		p.onGameTick(new net.runelite.api.events.GameTick());
	}

	@Test
	public void aSingleReplayWithNoAccountHashStillReportsTheFinishOnce() throws Exception
	{
		setUp(GameState.LOGGED_IN);
		offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		offer(1, GrandExchangeOfferState.BUYING, 560, 0, 10, 250, 0);
		state(GameState.HOPPING);
		offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		hash = -1L;
		state(GameState.LOGGING_IN);
		offer(1, GrandExchangeOfferState.BOUGHT, 560, 10, 10, 250, 2500);
		tick += 3;
		state(GameState.LOADING);
		hash = A;
		tick += 2;
		state(GameState.LOGGED_IN);
		gameTick();
		tick += 1;
		gameTick();
		assertEquals(Arrays.asList("ge_offer", "ge_buy"), types());
		assertEquals(10, ge().get(1).get("qty"));
		assertEquals(2500L, ge().get(1).get("gp"));

		tick += 20;
		offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		assertEquals(Arrays.asList("ge_offer", "ge_buy", "ge_collect"), types());
		Map<String, Object> c = ge().get(2);
		assertEquals("BOUGHT", c.get("state"));
		assertEquals(10, c.get("qty"));
		assertEquals(2500L, c.get("gp"));
	}

	@Test
	public void theNextKnownHashEventSettlesTheHeldReplayFirst() throws Exception
	{
		setUp(GameState.LOGGED_IN);
		offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		offer(1, GrandExchangeOfferState.BUYING, 560, 0, 10, 250, 0);
		offer(2, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		offer(2, GrandExchangeOfferState.SELLING, 4151, 0, 1, 1_500_000, 0);
		state(GameState.HOPPING);
		hash = -1L;
		state(GameState.LOGGING_IN);
		offer(1, GrandExchangeOfferState.BOUGHT, 560, 10, 10, 250, 2500);
		hash = A;
		offer(2, GrandExchangeOfferState.SOLD, 4151, 1, 1, 1_500_000, 1_500_000);
		assertEquals(Arrays.asList("ge_offer", "ge_offer", "ge_buy", "ge_sell"), types());
	}

	@Test
	public void anotherAccountsReplayAtNoHashIsABaselineAndNeverReportsTheOldOffer() throws Exception
	{
		setUp(GameState.LOGGED_IN);
		offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		offer(1, GrandExchangeOfferState.BUYING, 560, 0, 10, 250, 0);
		state(GameState.LOGIN_SCREEN);
		offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		hash = -1L;
		state(GameState.LOGGING_IN);
		offer(1, GrandExchangeOfferState.BOUGHT, 560, 10, 10, 250, 2500);
		offer(3, GrandExchangeOfferState.SELLING, 4151, 0, 1, 1_500_000, 0);
		hash = B;
		tick += 5;
		state(GameState.LOGGED_IN);
		gameTick();
		assertEquals("B's held replay is a baseline", Arrays.asList("ge_offer"), types());

		tick += 20;
		offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		offer(3, GrandExchangeOfferState.SOLD, 4151, 1, 1, 1_500_000, 1_500_000);
		assertEquals(Arrays.asList("ge_offer", "ge_collect", "ge_sell"), types());
		assertEquals("the collect names B's slot, from B's baseline", "BOUGHT", ge().get(1).get("state"));
	}

	@Test
	public void aHeldEventDoesNotSurviveAPluginDisable() throws Exception
	{
		setUp(GameState.LOGGED_IN);
		offer(5, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		offer(5, GrandExchangeOfferState.BUYING, 560, 0, 10, 250, 0);
		state(GameState.HOPPING);
		hash = -1L;
		state(GameState.LOGGING_IN);
		offer(5, GrandExchangeOfferState.BUYING, 560, 3, 10, 250, 750);
		p.shutDown();
		gameState = GameState.LOGIN_SCREEN;
		p.startUp();
		hash = B;
		tick += 5;
		state(GameState.LOGGING_IN);
		state(GameState.LOGGED_IN);
		gameTick();
		tick += 20;
		offer(5, GrandExchangeOfferState.BUYING, 1511, 0, 100, 5, 0);
		assertEquals("A's held slot never becomes B's baseline",
			Arrays.asList("ge_offer", "ge_offer"), types());
		assertEquals(1511, ge().get(1).get("item"));
	}

	@Test
	public void theLoginScreenDropsHeldEvents() throws Exception
	{
		setUp(GameState.LOGGED_IN);
		offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		offer(1, GrandExchangeOfferState.BUYING, 560, 0, 10, 250, 0);
		state(GameState.HOPPING);
		hash = -1L;
		state(GameState.LOGGING_IN);
		offer(1, GrandExchangeOfferState.BOUGHT, 560, 10, 10, 250, 2500);
		state(GameState.LOGIN_SCREEN);
		hash = A;
		tick += 5;
		state(GameState.LOGGING_IN);
		state(GameState.LOGGED_IN);
		gameTick();
		assertEquals(Arrays.asList("ge_offer"), types());
	}

	@Test
	public void enabledWhileLoggedInSeedsTheSlotsAndEmitsNothingForTheSeed() throws Exception
	{
		slots[0] = o(GrandExchangeOfferState.BUYING, 560, 0, 1000, 250, 0);
		slots[1] = o(GrandExchangeOfferState.SELLING, 4151, 1, 5, 1_500_000, 1_500_000);
		slots[2] = o(GrandExchangeOfferState.BOUGHT, 1511, 100, 100, 5, 500);
		for (int s = 3; s < 8; s++)
		{
			slots[s] = o(GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		}
		setUp(GameState.LOGGED_IN);
		assertTrue("the seed itself is not activity: " + types(), types().isEmpty());

		tick += 5;
		offer(0, GrandExchangeOfferState.BUYING, 560, 0, 1000, 250, 0);
		assertTrue("an unchanged slot is not a placement: " + types(), types().isEmpty());

		tick += 5;
		offer(0, GrandExchangeOfferState.BUYING, 560, 300, 1000, 250, 75_000);
		assertEquals(Arrays.asList("ge_progress"), types());
		assertEquals(300, ge().get(0).get("qty"));

		tick += 5;
		offer(2, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		assertEquals(Arrays.asList("ge_progress", "ge_collect"), types());
		Map<String, Object> c = ge().get(1);
		assertEquals("the collect names what the seeded slot held", 1511, c.get("item"));
		assertEquals("BOUGHT", c.get("state"));
		assertEquals(100, c.get("qty"));
	}

	@Test
	public void enabledOutsideTheWorldDoesNotSeed() throws Exception
	{
		slots[2] = o(GrandExchangeOfferState.BOUGHT, 1511, 100, 100, 5, 500);
		hash = -1L;
		setUp(GameState.LOGIN_SCREEN);
		hash = A;
		tick += 5;
		state(GameState.LOGGED_IN);
		tick += 10;
		offer(2, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		assertTrue("nothing seeded, nothing replayed, so no collect can be named: " + types(), types().isEmpty());
	}

	@Test
	public void aRealAccountSwitchClearsTheOldSlotsAndTheNewReplayEmitsNothing() throws Exception
	{
		setUp(GameState.LOGGED_IN);
		offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		offer(1, GrandExchangeOfferState.BUYING, 560, 0, 10, 250, 0);
		state(GameState.LOGIN_SCREEN);
		offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		hash = -1L;
		state(GameState.LOGGING_IN);
		offer(1, GrandExchangeOfferState.BOUGHT, 560, 10, 10, 250, 2500);
		hash = B;
		offer(1, GrandExchangeOfferState.BOUGHT, 560, 10, 10, 250, 2500);
		tick += 5;
		state(GameState.LOGGED_IN);
		offer(1, GrandExchangeOfferState.BOUGHT, 560, 10, 10, 250, 2500);
		assertEquals("A's open offer never makes B's replay look finished", Arrays.asList("ge_offer"), types());

		tick += 20;
		offer(1, GrandExchangeOfferState.EMPTY, 0, 0, 0, 0, 0);
		assertEquals(Arrays.asList("ge_offer", "ge_collect"), types());
		assertEquals(560, ge().get(1).get("item"));
	}

	@Test
	public void anotherAccountsReplayOfTheSameItemIsNotOurSale() throws Exception
	{
		setUp(GameState.LOGGED_IN);
		offer(3, GrandExchangeOfferState.SELLING, 4151, 0, 1, 1_500_000, 0);
		state(GameState.LOGIN_SCREEN);
		hash = B;
		state(GameState.LOGGING_IN);
		offer(3, GrandExchangeOfferState.SOLD, 4151, 1, 1, 1_500_000, 1_500_000);
		assertEquals("another account's replay of the same item is not our sale",
			Arrays.asList("ge_offer"), types());
	}
	@Test
	public void heldReplayKeepsCallbackTimeInsteadOfResolutionTime() throws Exception
	{
		setUp(GameState.LOGGED_IN);
		offer(1, GrandExchangeOfferState.BUYING, 560, 0, 10, 250, 0);
		state(GameState.HOPPING);
		hash = -1L;
		offer(1, GrandExchangeOfferState.BOUGHT, 560, 10, 10, 250, 2400);
		Map<Integer, Object[]> held = p.ge.unkeyed;
		long captured = (Long) held.get(1)[2];
		hash = A;
		p.ge.resolveUnkeyed(A);
		Map<?, ?> observation = (Map<?, ?>) ge().get(1).get("ge_observation");
		assertEquals(captured, observation.get("observed_at_ms"));
		assertEquals(captured, observation.get("counter_observed_at_ms"));
		assertEquals(10L, observation.get("delta_qty"));
		p.ge.resolveUnkeyed(A);
		assertEquals(2, ge().size());
	}

}
