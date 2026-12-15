package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.field;
import static com.osrsbestinslot.export.TestPlugins.inject;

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
import net.runelite.api.events.GameStateChanged;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class BankMoveCaptureTest
{
	private static final String TEST_TOKEN = "0123456789abcdef0123456789abcdef";
	private static final int BANK_GROUP = 12;

	private static AccountConnectConfig onConfig()
	{
		return new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return TEST_TOKEN;
			}
		};
	}

	private static ItemContainer containerOf(int[]... items)
	{
		ItemContainer c = mock(ItemContainer.class);
		Item[] arr = new Item[items.length];
		for (int i = 0; i < items.length; i++)
		{
			arr[i] = new Item(items[i][0], items[i][1]);
		}
		when(c.getItems()).thenReturn(arr);
		return c;
	}

	private static final class Harness
	{
		final AccountConnectPlugin plugin;
		final Client client;

		Harness(AccountConnectPlugin plugin, Client client)
		{
			this.plugin = plugin;
			this.client = client;
		}

		void open(ItemContainer bank)
		{
			when(client.getItemContainer(InventoryID.BANK)).thenReturn(bank);
			plugin.bankVisit.handleCaptureOnOpenWidgetLoaded(BANK_GROUP);
		}

		void change(ItemContainer bank)
		{
			when(client.getItemContainer(InventoryID.BANK)).thenReturn(bank);
			plugin.bankVisit.handleBankContainerChanged(bank);
		}

		void close()
		{
			plugin.bankVisit.handleBankWidgetClosed(BANK_GROUP, false);
		}

		void state(GameState s)
		{
			GameStateChanged e = new GameStateChanged();
			e.setGameState(s);
			plugin.onGameStateChanged(e);
		}

		List<Map<String, Object>> sessions()
		{
			List<Map<String, Object>> out = new ArrayList<>();
			for (Map<String, Object> e : plugin.events.pendingEvents)
			{
				if ("bank_session".equals(e.get("type")))
				{
					out.add(e);
				}
			}
			return out;
		}
	}

	private static Harness harness() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", onConfig());
		Client client = mock(Client.class);
		inject(plugin, "client", client);
		return new Harness(plugin, client);
	}

	@SuppressWarnings("unchecked")
	private static Map<Integer, Long> list(Map<String, Object> ev, String key)
	{
		Map<Integer, Long> m = new LinkedHashMap<>();
		for (Map<String, Object> it : (List<Map<String, Object>>) ev.get(key))
		{
			m.put((Integer) it.get("id"), (Long) it.get("qty"));
		}
		return m;
	}

	@Test
	public void depositThenWithdrawOfTheSameItemKeepsBothMovements() throws Exception
	{
		Harness r = harness();
		r.open(containerOf(new int[]{995, 1000}, new int[]{303, 1}));
		r.change(containerOf(new int[]{995, 1000}, new int[]{303, 2}));
		r.change(containerOf(new int[]{995, 1000}, new int[]{303, 1}));
		r.close();
		List<Map<String, Object>> s = r.sessions();
		assertEquals("exactly one summary per session", 1, s.size());
		assertEquals(Long.valueOf(1), list(s.get(0), "deposited").get(303));
		assertEquals(Long.valueOf(1), list(s.get(0), "withdrawn").get(303));
		assertEquals(true, s.get(0).get("complete"));
		assertNull(s.get(0).get("truncated"));
	}

	@Test
	public void aNewItemDepositedAndWithdrawnAgainKeepsBothMovements() throws Exception
	{
		Harness r = harness();
		r.open(containerOf(new int[]{995, 1000}));
		r.change(containerOf(new int[]{995, 1000}, new int[]{385, 50}));
		r.change(containerOf(new int[]{995, 1000}));
		r.close();
		Map<String, Object> s = r.sessions().get(0);
		assertEquals(Long.valueOf(50), list(s, "deposited").get(385));
		assertEquals(Long.valueOf(50), list(s, "withdrawn").get(385));
	}

	@Test
	public void firstOpenAfterLoginNeverLooksLikeAWholeBankDeposit() throws Exception
	{
		Harness r = harness();
		r.state(GameState.LOGGED_IN);
		r.open(null);
		r.change(containerOf(new int[]{995, 1_000_000}, new int[]{20997, 1}, new int[]{385, 200}));
		r.close();
		assertTrue("no whole-bank deposit", r.sessions().isEmpty());

		Harness r2 = harness();
		r2.open(containerOf());
		r2.change(containerOf(new int[]{995, 1_000_000}, new int[]{20997, 1}));
		r2.change(containerOf(new int[]{995, 1_000_000}, new int[]{20997, 1}, new int[]{385, 50}));
		r2.close();
		assertEquals(1, r2.sessions().size());
		Map<Integer, Long> dep = list(r2.sessions().get(0), "deposited");
		assertEquals("only the real deposit", 1, dep.size());
		assertEquals(Long.valueOf(50), dep.get(385));
	}

	@Test
	public void anInterruptedSessionIsIncompleteAndCarriesOnlyWhatWasSeen() throws Exception
	{
		for (GameState s : new GameState[]{GameState.HOPPING, GameState.LOGIN_SCREEN, GameState.CONNECTION_LOST})
		{
			Harness r = harness();
			r.open(containerOf(new int[]{995, 1000}, new int[]{303, 1}));
			r.change(containerOf(new int[]{995, 1000}));
			ItemContainer unseen = containerOf(new int[]{995, 5});
			when(r.client.getItemContainer(InventoryID.BANK)).thenReturn(unseen);
			r.state(s);
			List<Map<String, Object>> sess = r.sessions();
			assertEquals(s + ": one summary", 1, sess.size());
			assertEquals(s + ": incomplete", false, sess.get(0).get("complete"));
			assertEquals(s + ": the seen withdraw", Long.valueOf(1), list(sess.get(0), "withdrawn").get(303));
			assertNull(s + ": no coins move invented from the unseen state", list(sess.get(0), "withdrawn").get(995));
			assertTrue(s + ": nothing deposited", list(sess.get(0), "deposited").isEmpty());
			assertNull(s + ": session cleared", r.plugin.bankVisit.bankAtOpen);
			r.close();
			assertEquals(s + ": no second row", 1, r.sessions().size());
		}
	}

	@Test
	public void aReopenEndsTheUnclosedSessionAsIncomplete() throws Exception
	{
		Harness r = harness();
		r.open(containerOf(new int[]{995, 1000}, new int[]{303, 1}));
		r.change(containerOf(new int[]{995, 1000}));
		when(r.client.getTickCount()).thenReturn(2);
		r.open(containerOf(new int[]{995, 1000}));
		assertEquals(1, r.sessions().size());
		assertEquals(false, r.sessions().get(0).get("complete"));
	}

	@Test
	public void aCloseDuringAHopIsIncompleteAndDoesNotReadTheTeardownBank() throws Exception
	{
		Harness r = harness();
		r.open(containerOf(new int[]{995, 1000}, new int[]{303, 1}));
		r.change(containerOf(new int[]{995, 1000}));
		ItemContainer teardown = containerOf(new int[]{995, 5});
		when(r.client.getItemContainer(InventoryID.BANK)).thenReturn(teardown);
		when(r.client.getGameState()).thenReturn(GameState.HOPPING);
		r.plugin.onWidgetClosed(widgetClosed(true));
		assertEquals(1, r.sessions().size());
		assertEquals(false, r.sessions().get(0).get("complete"));
		assertNull("the teardown read is not diffed", list(r.sessions().get(0), "withdrawn").get(995));
	}

	@Test
	public void anOrdinaryCloseWithUnloadTrueIsComplete() throws Exception
	{
		Harness r = harness();
		r.open(containerOf(new int[]{995, 1000}, new int[]{1511, 1}));
		r.change(containerOf(new int[]{995, 1000}, new int[]{1511, 2}));
		r.change(containerOf(new int[]{995, 1000}, new int[]{1511, 1}));
		when(r.client.getGameState()).thenReturn(GameState.LOGGED_IN);
		r.plugin.onWidgetClosed(widgetClosed(true));
		assertEquals(1, r.sessions().size());
		assertEquals(true, r.sessions().get(0).get("complete"));
	}

	private static net.runelite.api.events.WidgetClosed widgetClosed(boolean unload)
	{
		return new net.runelite.api.events.WidgetClosed(BANK_GROUP, 0, unload);
	}

	@Test
	public void shutDownDiscardsTheBankSessionWithoutARow() throws Exception
	{
		Harness r = harness();
		r.open(containerOf(new int[]{995, 1000}, new int[]{303, 1}));
		r.change(containerOf(new int[]{995, 1000}));
		r.plugin.shutDown();
		r.change(containerOf(new int[]{4151, 1}));
		r.open(containerOf(new int[]{4151, 1}));
		r.close();
		assertTrue("nothing emitted, nothing mixed", r.sessions().isEmpty());
	}

	@Test
	public void aReopenKeepsMovesSeenOnlyInTheReopenRead() throws Exception
	{
		Harness r = harness();
		r.open(containerOf(new int[]{995, 1000}, new int[]{303, 1}));
		when(r.client.getTickCount()).thenReturn(2);
		r.open(containerOf(new int[]{995, 1000}));
		assertEquals(1, r.sessions().size());
		assertEquals(Long.valueOf(1), list(r.sessions().get(0), "withdrawn").get(303));
	}

	@Test
	public void manyChangesStillEmitOneSummaryWithGrossTotals() throws Exception
	{
		Harness r = harness();
		r.open(containerOf(new int[]{995, 1000}));
		for (int i = 0; i < 20; i++)
		{
			r.change(containerOf(new int[]{995, 900}));
			r.change(containerOf(new int[]{995, 1000}));
		}
		r.close();
		assertEquals("one event for 40 container changes", 1, r.plugin.events.pendingEvents.size());
		Map<String, Object> s = r.sessions().get(0);
		assertEquals(Long.valueOf(2000), list(s, "withdrawn").get(995));
		assertEquals(Long.valueOf(2000), list(s, "deposited").get(995));
	}

	@Test
	public void theItemListsAreCappedAndMarkedTruncated() throws Exception
	{
		Harness r = harness();
		r.open(containerOf(new int[]{995, 1}));
		int n = BankVisit.BANK_SESSION_ITEM_CAP + 5;
		int[][] items = new int[n + 1][];
		items[0] = new int[]{995, 1};
		for (int i = 1; i <= n; i++)
		{
			items[i] = new int[]{10000 + i, 1};
		}
		r.change(containerOf(items));
		r.close();
		Map<String, Object> s = r.sessions().get(0);
		assertEquals(BankVisit.BANK_SESSION_ITEM_CAP, list(s, "deposited").size());
		assertEquals(true, s.get("truncated"));
	}

	@Test
	public void aWithdrawSeenOnlyAtCloseIsStillCounted() throws Exception
	{
		Harness r = harness();
		r.open(containerOf(new int[]{20997, 3}, new int[]{995, 1000}));
		ItemContainer atClose = containerOf(new int[]{20997, 1}, new int[]{995, 1000});
		when(r.client.getItemContainer(InventoryID.BANK)).thenReturn(atClose);
		r.close();
		Map<String, Object> s = r.sessions().get(0);
		assertEquals(Long.valueOf(2), list(s, "withdrawn").get(20997));
		assertTrue(list(s, "deposited").isEmpty());
		assertNull("bankAtOpen cleared after close", r.plugin.bankVisit.bankAtOpen);
	}

	@Test
	public void aTransientEmptyReadFabricatesNothing() throws Exception
	{
		Harness r = harness();
		r.open(containerOf(new int[]{995, 1000}, new int[]{20997, 1}));
		r.change(containerOf());
		r.change(containerOf(new int[]{995, 1000}, new int[]{20997, 1}));
		r.close();
		assertTrue("no movement invented", r.sessions().isEmpty());
	}

	@Test
	public void noChangeEmitsNothing() throws Exception
	{
		Harness r = harness();
		r.open(containerOf(new int[]{1, 10}));
		r.change(containerOf(new int[]{1, 10}));
		r.close();
		assertTrue(r.plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void noOpenSnapshotEmitsNothing() throws Exception
	{
		Harness r = harness();
		ItemContainer b = containerOf(new int[]{1, 10});
		when(r.client.getItemContainer(InventoryID.BANK)).thenReturn(b);
		r.change(containerOf(new int[]{1, 5}));
		r.close();
		assertTrue(r.plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void noTokenEmitsNothing() throws Exception
	{
		Harness r = harness();
		inject(r.plugin, "config", new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return "";
			}
		});
		r.open(containerOf(new int[]{1, 10}));
		r.change(containerOf(new int[]{1, 5}));
		r.close();
		assertTrue(r.plugin.events.pendingEvents.isEmpty());
	}

	@Test
	public void nonBankGroupIgnoredAndOpenStatePreserved() throws Exception
	{
		Harness r = harness();
		r.open(containerOf(new int[]{1, 10}));
		r.plugin.bankVisit.handleBankWidgetClosed(335, false);
		assertTrue(r.plugin.events.pendingEvents.isEmpty());
		assertNotNull("bankAtOpen untouched for a non-bank widget", r.plugin.bankVisit.bankAtOpen);
	}

	@Test
	public void openCaptureSnapshotsBankState() throws Exception
	{
		Harness r = harness();
		r.open(containerOf(new int[]{20997, 3}, new int[]{995, 1000}));
		@SuppressWarnings("unchecked")
		Map<Integer, Long> open = (Map<Integer, Long>) r.plugin.bankVisit.bankAtOpen;
		assertNotNull(open);
		assertEquals(Long.valueOf(3L), open.get(20997));
		assertEquals(Long.valueOf(1000L), open.get(995));
	}
}
