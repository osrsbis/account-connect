package com.osrsbestinslot.export;

import java.awt.Point;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.IntToLongFunction;
import lombok.AllArgsConstructor;
import lombok.RequiredArgsConstructor;
import net.runelite.api.Actor;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.widgets.Widget;
import net.runelite.client.ui.overlay.infobox.Timer;
import net.runelite.client.util.Text;

@RequiredArgsConstructor
final class StoreTools
{
	private final AccountConnectPlugin plugin;

	volatile boolean shopOpen;

	boolean isShopOpen()
	{
		return shopOpen;
	}

	Point shopItemsBottomLeft()
	{
		if (plugin.client == null || !shopOpen)
		{
			return null;
		}
		Widget grid = plugin.client.getWidget(AccountConnectPlugin.SHOP_GROUP_ID, 16);
		if (grid == null || grid.isHidden())
		{
			return null;
		}
		net.runelite.api.Point loc = grid.getCanvasLocation();
		if (loc == null || grid.getHeight() <= 0)
		{
			return null;
		}
		int gridBottom = loc.getY() + grid.getHeight();
		int right = loc.getX() + grid.getWidth();
		Widget root = plugin.client.getWidget(AccountConnectPlugin.SHOP_GROUP_ID, 0);
		if (root != null && !root.isHidden() && root.getCanvasLocation() != null && root.getWidth() > 0)
		{
			right = root.getCanvasLocation().getX() + root.getWidth();
		}
		int gridRight = right - 10;
		return new Point(gridRight, gridBottom + 58);
	}

	final Map<String, int[]> shopVisitNearby = new LinkedHashMap<>();
	final Map<Integer, Integer> shopStock = new HashMap<>();
	final Set<Integer> soldThisVisit = new LinkedHashSet<>();
	final Set<Integer> defaultStockSoldThisVisit = new HashSet<>();
	final Map<Integer, Integer> lastSellTickThisVisit = new HashMap<>();
	String shopkeeperName;
	int shopkeeperIndex = -1;
	volatile List<Map<String, Object>> nearbyAtTx;
	private static final long STORE_RESET_PERIOD_MS = 60_000L;
	private static final int COINS_ITEM_ID = 995;
	int storeProbeItem;
	int lastSelfBuyItem;
	long lastSelfBuyAtMs;
	private static final long SELF_BUY_SUPPRESS_MS = 3_000L;
	long storeResetAnchorMs;
	long lastStockChangeMs;
	long evidencePhaseMs;
	int evidencePhaseSupport;
	private long evidencePhaseLastCycle;
	long lastOwnStoreClickMs;
	private final ArrayDeque<Long> resetPhaseObs = new ArrayDeque<>();
	static final int RESET_PHASE_MIN_OBS = 3;
	static final long PHASE_ALIGN_TOL_MS = 700L;
	static final long OWN_ACTION_QUIET_MS = STORE_RESET_PERIOD_MS + PHASE_ALIGN_TOL_MS;
	static final int RESET_PHASE_HISTORY = 32;
	static final int RESET_PHASE_WINDOW_PERIODS = 5;
	static final double RESET_PHASE_FALSE_RATE = 0.01;
	private static final int[] PHASE_SUPPORT_NEEDED = phaseSupportTable();
	private static final int MAX_NEARBY_TRACKED = 64;
	static final int NEARBY_FIELD_CAP = 24;

	final Map<Integer, StorePending> storePendings = new LinkedHashMap<>();
	static final int STORE_PENDING_MAX_TICKS = 3;
	static final long UNKNOWN_ITEM_COUNT = -1L;

	@AllArgsConstructor
	static final class StorePending
	{
		final String type;
		final int item;
		final int qty;
		final long coinsBefore;
		final long itemBefore;
		final int tick;
		final boolean ambiguous;
		final boolean qtyMerged;
	}

	void flushStorePendingOnShopClose()
	{
		int tick = plugin.client == null ? 0 : plugin.client.getTickCount();
		storePendings.values().removeIf(p -> tick - p.tick > STORE_PENDING_MAX_TICKS);
		List<StorePending> armed = new ArrayList<>(storePendings.values());
		storePendings.clear();
		if (!plugin.activityLogActive())
		{
			return;
		}
		for (StorePending p : armed)
		{
			plugin.events.emitEvent(p.type, buildStoreTxFields(p.type, p.item, p.qty, p.coinsBefore, p.coinsBefore, p.ambiguous, p.qtyMerged));
		}
	}

	static StorePending mergeStorePending(StorePending prev, String type, int item, int qty, long coinsBefore,
		long itemBefore, int tick)
	{
		if (prev != null && tick - prev.tick >= 0 && tick - prev.tick <= STORE_PENDING_MAX_TICKS)
		{
			if (prev.item == item && prev.type.equals(type) && !prev.ambiguous)
			{
				return new StorePending(type, item, prev.qty + qty, prev.coinsBefore, prev.itemBefore,
					tick, false, true);
			}
			return new StorePending(type, item, qty, coinsBefore, itemBefore, tick, true, false);
		}
		return new StorePending(type, item, qty, coinsBefore, itemBefore, tick, false, false);
	}

	void resolveStorePendingsOnInventoryChange(long coinsAfter, IntToLongFunction countAfter,
		int currentTick)
	{
		storePendings.values().removeIf(p -> currentTick - p.tick > STORE_PENDING_MAX_TICKS);
		if (storePendings.isEmpty())
		{
			return;
		}
		List<StorePending> resolved = new ArrayList<>();
		if (countAfter == null || storePendings.values().stream().anyMatch(p -> p.itemBefore == UNKNOWN_ITEM_COUNT
			|| countAfter.applyAsLong(p.item) == UNKNOWN_ITEM_COUNT))
		{
			resolved.addAll(storePendings.values());
		}
		else
		{
			for (StorePending p : storePendings.values())
			{
				long executed = executedQty(p, countAfter.applyAsLong(p.item));
				if (executed > 0)
				{
					resolved.add(p);
				}
			}
		}
		boolean shared = resolved.size() > 1;
		for (StorePending p : resolved)
		{
			storePendings.remove(p.item);
		}
		for (Map.Entry<Integer, StorePending> e : storePendings.entrySet())
		{
			StorePending p = e.getValue();
			e.setValue(new StorePending(p.type, p.item, p.qty, coinsAfter, p.itemBefore, p.tick, p.ambiguous, p.qtyMerged));
		}
		if (!plugin.activityLogActive())
		{
			return;
		}
		for (StorePending p : resolved)
		{
			long executed = executedQty(p, countAfter == null ? UNKNOWN_ITEM_COUNT : countAfter.applyAsLong(p.item));
			Map<String, Object> fields = buildStoreTxFields(p.type, p.item, p.qty, p.coinsBefore, coinsAfter,
				p.ambiguous || shared, p.qtyMerged, executed);
			addStoreContextFields(fields);
			plugin.events.emitEvent(p.type, fields);
		}
	}

	static long executedQty(StorePending p, long itemAfter)
	{
		if (p.itemBefore == UNKNOWN_ITEM_COUNT || itemAfter == UNKNOWN_ITEM_COUNT)
		{
			return UNKNOWN_ITEM_COUNT;
		}
		long delta = "store_buy".equals(p.type) ? itemAfter - p.itemBefore : p.itemBefore - itemAfter;
		return delta < 0 ? UNKNOWN_ITEM_COUNT : delta;
	}

	void addStoreContextFields(Map<String, Object> fields)
	{
		if (plugin.client == null)
		{
			return;
		}
		List<Map<String, Object>> nearby = nearbyFromVisit();
		if (nearby.isEmpty())
		{
			nearby = nearbyPlayersSnapshot(NEARBY_FIELD_CAP);
		}
		if (!nearby.isEmpty())
		{
			fields.put("nearby", nearby);
		}
		List<Map<String, Object>> atTx = nearbyAtTx;
		if (atTx != null && !atTx.isEmpty())
		{
			fields.put("nearby_at_tx", atTx);
		}
		nearbyAtTx = null;
		fields.put("world", plugin.client.getWorld());
		WorldPoint me = plugin.selfLocation();
		if (me != null)
		{
			fields.put("loc", Arrays.asList(me.getX(), me.getY(), me.getPlane()));
		}
	}

	List<Map<String, Object>> nearbyPlayersForOverlay(int cap)
	{
		List<Map<String, Object>> rows = new ArrayList<>();
		if (cap <= 0 || plugin.client == null || !isShopOpen() || !plugin.grants.storeToolsEnabled() || !plugin.grants.extendedCaptureEnabled())
		{
			return rows;
		}
		for (Map<String, Object> row : nearbyPlayersSnapshot(Integer.MAX_VALUE))
		{
			if (!"".equals(row.get("rsn")) && (Integer) row.get("dist") <= StoreNearbyOverlay.DISPLAY_RANGE_TILES)
			{
				rows.add(row);
			}
		}
		rows.sort(Comparator
			.comparingInt((Map<String, Object> row) -> (Integer) row.get("dist"))
			.thenComparing(row -> (String) row.get("rsn")));
		int limit = Math.min(cap, StoreNearbyOverlay.DISPLAY_CAP);
		return new ArrayList<>(rows.subList(0, Math.min(limit, rows.size())));
	}

	List<Map<String, Object>> nearbyPlayersSnapshot(int cap)
	{
		return nearbyPlayersSnapshot(cap, false);
	}

	String currentShopkeeperName()
	{
		if (plugin.client == null || plugin.client.getLocalPlayer() == null)
		{
			return null;
		}
		Actor t = plugin.client.getLocalPlayer().getInteracting();
		return t instanceof NPC && t.getName() != null ? Text.removeTags(t.getName()) : null;
	}

	int currentShopkeeperIndex()
	{
		if (plugin.client == null || plugin.client.getLocalPlayer() == null)
		{
			return -1;
		}
		Actor t = plugin.client.getLocalPlayer().getInteracting();
		return t instanceof NPC ? ((NPC) t).getIndex() : -1;
	}

	List<Map<String, Object>> nearbyPlayersSnapshot(int cap, boolean activity)
	{
		if (!plugin.grants.captureEnabled()) return Collections.emptyList();

		List<Map<String, Object>> out = new ArrayList<>();
		WorldPoint me = plugin.selfLocation();
		if (me == null)
		{
			return out;
		}
		List<Player> others = WildernessPlayers.otherPlayers(plugin.client);
		others.sort((a, b) -> Integer.compare(a.getWorldLocation().distanceTo(me), b.getWorldLocation().distanceTo(me)));
		for (Player p : others)
		{
			if (out.size() >= cap)
			{
				break;
			}
			WorldPoint loc = p.getWorldLocation();
			Map<String, Object> m = Fields.of(
				"rsn", Text.removeTags(p.getName()), "dx", loc.getX() - me.getX(), "dy", loc.getY() - me.getY(),
				"dist", loc.distanceTo(me), "cb", p.getCombatLevel());
			if (activity)
			{
				m.put("anim", p.getAnimation());
				Actor t = p.getInteracting();
				if (t instanceof NPC && t.getName() != null)
				{
					String npc = Text.removeTags(t.getName());
					m.put("interacting_npc", npc);
					m.put("with_shopkeeper", shopkeeperIndex >= 0
						&& ((NPC) t).getIndex() == shopkeeperIndex);
				}
			}
			out.add(m);
		}
		return out;
	}

	static long msUntilNextReset(long anchorMs, long nowMs)
	{
		if (anchorMs <= 0 || nowMs < anchorMs)
		{
			return 0;
		}
		long since = nowMs - anchorMs;
		long remainder = since % STORE_RESET_PERIOD_MS;
		return STORE_RESET_PERIOD_MS - remainder;
	}

	static boolean resetPhaseKnown(long anchorMs)
	{
		return anchorMs > 0;
	}

	Timer resetTimer;

	void showResetTimer()
	{
		if (plugin.infoBoxManager == null || !plugin.grants.storeToolsEnabled() || !resetPhaseKnown(storeResetAnchorMs))
		{
			return;
		}
		removeResetTimer();
		long remainMs = msUntilNextReset(storeResetAnchorMs, System.currentTimeMillis());
		if (remainMs <= 0)
		{
			return;
		}
		BufferedImage icon = plugin.itemManager != null ? plugin.itemManager.getImage(COINS_ITEM_ID) : null;
		Timer t = new Timer(remainMs, ChronoUnit.MILLIS, icon, plugin);
		t.setTooltip("General store resets");
		resetTimer = t;
		plugin.infoBoxManager.addInfoBox(t);
	}

	int reArmAttempts;

	long msUntilNextResetForDisplay()
	{
		return msUntilNextReset(storeResetAnchorMs, System.currentTimeMillis());
	}

	private void traceLine(String text)
	{
		String path = System.getProperty("osrsbis.shoptrace");
		if (path == null || path.isEmpty())
		{
			return;
		}
		try
		{
			Files.write(Paths.get(path),
				(System.currentTimeMillis() + " " + text + "\n")
					.getBytes(StandardCharsets.UTF_8),
				StandardOpenOption.CREATE,
				StandardOpenOption.APPEND);
		}
		catch (Exception ignored)
		{
		}
	}

	private void traceShopStock(Map<Integer, Integer> now)
	{
		String path = System.getProperty("osrsbis.shoptrace");
		if (path == null || path.isEmpty())
		{
			return;
		}
		try
		{
			StringBuilder sb = new StringBuilder();
			sb.append(System.currentTimeMillis()).append(' ');
			sb.append("gate=").append(plugin.grants.storeToolsEnabled()).append(' ');
			sb.append("probe=").append(storeProbeItem).append(' ');
			sb.append("anchor=").append(storeResetAnchorMs).append(' ');
			sb.append("delta=");
			boolean any = false;
			Set<Integer> keys = new TreeSet<>();
			keys.addAll(shopStock.keySet());
			keys.addAll(now.keySet());
			for (Integer k : keys)
			{
				int a = shopStock.getOrDefault(k, 0);
				int b = now.getOrDefault(k, 0);
				if (a != b)
				{
					sb.append(k).append(':').append(a).append("->").append(b).append(' ');
					any = true;
				}
			}
			if (!any)
			{
				sb.append("(none)");
			}
			sb.append('\n');
			Files.write(Paths.get(path),
				sb.toString().getBytes(StandardCharsets.UTF_8),
				StandardOpenOption.CREATE,
				StandardOpenOption.APPEND);
		}
		catch (Exception ignored)
		{
		}
	}

	static Long msFromResetCycle(long anchorMs, long nowMs)
	{
		if (anchorMs <= 0 || nowMs < anchorMs)
		{
			return null;
		}
		long r = (nowMs - anchorMs) % STORE_RESET_PERIOD_MS;
		return Math.min(r, STORE_RESET_PERIOD_MS - r);
	}

	static boolean phaseAligned(long a, long b, long tolMs)
	{
		long gap = Math.abs(b - a);
		long k = (gap + STORE_RESET_PERIOD_MS / 2) / STORE_RESET_PERIOD_MS;
		return k >= 1 && Math.abs(gap - k * STORE_RESET_PERIOD_MS) <= tolMs;
	}

	static long[] alignedPhase(long[] obs, long tolMs)
	{
		if (obs == null || obs.length == 0)
		{
			return null;
		}
		long[] best = null;
		for (int i = 0; i < obs.length; i++)
		{
			List<Long> set = new ArrayList<>();
			set.add(obs[i]);
			for (int j = 0; j < obs.length; j++)
			{
				if (j == i)
				{
					continue;
				}
				boolean all = true;
				for (long m : set)
				{
					if (!phaseAligned(m, obs[j], tolMs))
					{
						all = false;
						break;
					}
				}
				if (all)
				{
					set.add(obs[j]);
				}
			}
			long latest = Long.MIN_VALUE;
			for (long m : set)
			{
				latest = Math.max(latest, m);
			}
			if (best == null || set.size() > best[1])
			{
				best = new long[]{latest, set.size()};
			}
		}
		return best;
	}

	static int requiredPhaseSupport(int n)
	{
		if (n >= 0 && n < PHASE_SUPPORT_NEEDED.length)
		{
			return PHASE_SUPPORT_NEEDED[n];
		}
		return computePhaseSupport(n);
	}

	private static int[] phaseSupportTable()
	{
		int[] t = new int[RESET_PHASE_HISTORY + 1];
		for (int n = 0; n < t.length; n++)
		{
			t[n] = computePhaseSupport(n);
		}
		return t;
	}

	private static int computePhaseSupport(int n)
	{
		double q = 2.0 * PHASE_ALIGN_TOL_MS / STORE_RESET_PERIOD_MS;
		for (int s = RESET_PHASE_MIN_OBS; s <= n; s++)
		{
			double tail = 0;
			for (int k = s; k <= n; k++)
			{
				double c = 1;
				for (int i = 0; i < k; i++)
				{
					c = c * (n - i) / (i + 1);
				}
				tail += c * Math.pow(q, k) * Math.pow(1 - q, n - k);
			}
			if (tail / q <= RESET_PHASE_FALSE_RATE)
			{
				return s;
			}
		}
		return Math.max(n, RESET_PHASE_MIN_OBS - 1) + 1;
	}

	private void registerResetPhaseObservation(long nowMs)
	{
		if (evidencePhaseMs > 0)
		{
			Long off = msFromResetCycle(evidencePhaseMs, nowMs);
			long k = (nowMs - evidencePhaseMs + STORE_RESET_PERIOD_MS / 2) / STORE_RESET_PERIOD_MS;
			if (off != null && off <= PHASE_ALIGN_TOL_MS && k > evidencePhaseLastCycle)
			{
				evidencePhaseSupport++;
				evidencePhaseLastCycle = k;
			}
			return;
		}
		long oldest = nowMs - RESET_PHASE_WINDOW_PERIODS * STORE_RESET_PERIOD_MS;
		while (!resetPhaseObs.isEmpty() && (resetPhaseObs.peekFirst() < oldest || resetPhaseObs.peekFirst() > nowMs))
		{
			resetPhaseObs.pollFirst();
		}
		resetPhaseObs.addLast(nowMs);
		while (resetPhaseObs.size() > RESET_PHASE_HISTORY)
		{
			resetPhaseObs.pollFirst();
		}
		long[] obs = new long[resetPhaseObs.size()];
		int i = 0;
		for (long t : resetPhaseObs)
		{
			obs[i++] = t;
		}
		long[] best = alignedPhase(obs, PHASE_ALIGN_TOL_MS);
		if (best != null && best[1] >= requiredPhaseSupport(obs.length))
		{
			evidencePhaseMs = best[0];
			evidencePhaseSupport = (int) best[1];
			evidencePhaseLastCycle = 0;
			resetPhaseObs.clear();
		}
	}

	private boolean isShopMadeDecay(Map<Integer, Integer> now, long nowMs)
	{
		if (lastOwnStoreClickMs > 0 && nowMs - lastOwnStoreClickMs <= OWN_ACTION_QUIET_MS)
		{
			return false;
		}
		for (Map.Entry<Integer, Integer> e : now.entrySet())
		{
			if (e.getValue() > shopStock.getOrDefault(e.getKey(), 0))
			{
				return false;
			}
		}
		for (Integer item : soldThisVisit)
		{
			if (item == null || defaultStockSoldThisVisit.contains(item))
			{
				continue;
			}
			int before = shopStock.getOrDefault(item, 0);
			if (before > 0 && before - now.getOrDefault(item, 0) == 1)
			{
				return true;
			}
		}
		return false;
	}

	void clearResetPhaseEvidence()
	{
		evidencePhaseMs = 0;
		evidencePhaseSupport = 0;
		evidencePhaseLastCycle = 0;
		resetPhaseObs.clear();
	}

	static final long PERIOD_TOLERANCE_MS = 3_000L;

	static boolean isPeriodAgreement(long previousChangeMs, long nowMs)
	{
		if (previousChangeMs <= 0 || nowMs <= previousChangeMs)
		{
			return false;
		}
		long gap = nowMs - previousChangeMs;
		return Math.abs(gap - STORE_RESET_PERIOD_MS) <= PERIOD_TOLERANCE_MS;
	}

	void removeResetTimer()
	{
		Timer t = resetTimer;
		resetTimer = null;
		if (t != null && plugin.infoBoxManager != null)
		{
			plugin.infoBoxManager.removeInfoBox(t);
		}
	}

	void handleShopStockChanged(ItemContainer shop)
	{
		if (shop == null)
		{
			return;
		}
		Map<Integer, Integer> now = new HashMap<>();
		Item[] items = shop.getItems();
		if (items != null)
		{
			for (Item it : items)
			{
				if (it != null && it.getId() > 0)
				{
					now.merge(it.getId(), it.getQuantity(), Integer::sum);
				}
			}
		}
		traceShopStock(now);
		long nowMs = plugin.nowMs();
		long evidencePhaseBefore = evidencePhaseMs;
		int evidenceSupportBefore = evidencePhaseSupport;

		if (storeProbeItem != 0)
		{
			int had = shopStock.getOrDefault(storeProbeItem, 0);
			int has = now.getOrDefault(storeProbeItem, 0);
			if (had > 0 && has == 0)
			{
				storeResetAnchorMs = nowMs;
				traceLine("ANCHOR probe-vanished item=" + storeProbeItem + " " + had + "->0");
				showResetTimer();
			}
		}

		if (!now.equals(shopStock) && !shopStock.isEmpty())
		{
			if (storeResetAnchorMs == 0 && isPeriodAgreement(lastStockChangeMs, nowMs))
			{
				storeResetAnchorMs = nowMs;
				traceLine("ANCHOR period gap=" + (nowMs - lastStockChangeMs));
				showResetTimer();
			}
			lastStockChangeMs = nowMs;
			if (isShopMadeDecay(now, nowMs))
			{
				registerResetPhaseObservation(nowMs);
			}
		}
		for (Integer item : soldThisVisit)
		{
			int before = shopStock.getOrDefault(item, -1);
			int after = now.getOrDefault(item, 0);
			if (before < 0 || after >= before)
			{
				continue;
			}
			if (item != null && item == lastSelfBuyItem
				&& System.currentTimeMillis() - lastSelfBuyAtMs <= SELF_BUY_SUPPRESS_MS)
			{
				continue;
			}
			if (after > 0 && before - after == 1 && defaultStockSoldThisVisit.contains(item))
			{
				continue;
			}
			if (after == 0)
			{
				defaultStockSoldThisVisit.remove(item);
			}
			Map<String, Object> f = Fields.of(
				"item", item, "qty", before - after, "stock_before", before, "stock_after", after);
			List<Map<String, Object>> present = nearbyPlayersSnapshot(NEARBY_FIELD_CAP, true);
			if (!present.isEmpty())
			{
				f.put("taken_by_candidates", present);
			}
			if (shopkeeperName != null)
			{
				f.put("shopkeeper", shopkeeperName);
			}
			Long msFromCycle = msFromResetCycle(evidencePhaseBefore, nowMs);
			if (msFromCycle != null)
			{
				f.put("ms_from_reset_cycle", msFromCycle);
				f.put("reset_cycle_obs", evidenceSupportBefore);
			}
			if (plugin.client != null)
			{
				f.put("world", plugin.client.getWorld());
				Integer soldAt = lastSellTickThisVisit.get(item);
				if (soldAt != null && plugin.client.getTickCount() >= soldAt)
				{
					f.put("ticks_since_sell", plugin.client.getTickCount() - soldAt);
				}
			}
			plugin.events.emitEvent("shop_item_taken", f);
			plugin.clips.markShopRecordingMoment();
		}
		shopStock.clear();
		shopStock.putAll(now);
	}

	void accumulateShopNearby()
	{
		if (!plugin.grants.captureEnabled())
		{
			shopVisitNearby.clear();
			return;
		}
		WorldPoint me = plugin.selfLocation();
		if (me == null)
		{
			return;
		}
		int tick = plugin.client.getTickCount();
		for (Player p : WildernessPlayers.otherPlayers(plugin.client))
		{
			int dist = p.getWorldLocation().distanceTo(me);
			String rsn = Text.removeTags(p.getName());
			int[] rec = shopVisitNearby.get(rsn);
			if (rec == null)
			{
				if (shopVisitNearby.size() >= MAX_NEARBY_TRACKED)
				{
					continue;
				}
				shopVisitNearby.put(rsn, new int[]{dist, tick, tick, p.getCombatLevel()});
			}
			else
			{
				if (dist < rec[0])
				{
					rec[0] = dist;
				}
				rec[2] = tick;
			}
		}
	}

	private List<Map<String, Object>> nearbyFromVisit()
	{
		List<Map<String, Object>> out = new ArrayList<>();
		List<Map.Entry<String, int[]>> entries = new ArrayList<>(shopVisitNearby.entrySet());
		entries.sort((a, b) -> Integer.compare(a.getValue()[0], b.getValue()[0]));
		for (Map.Entry<String, int[]> e : entries)
		{
			if (out.size() >= NEARBY_FIELD_CAP)
			{
				break;
			}
			int[] r = e.getValue();
			Map<String, Object> m = Fields.of(
				"rsn", e.getKey(), "dist", r[0], "first_tick", r[1], "last_tick", r[2], "cb", r[3]);
			out.add(m);
		}
		return out;
	}

	static Map<String, Object> buildStoreTxFields(String type, int item, int qty, long coinsBefore, long coinsAfter,
		boolean ambiguous, boolean qtyMerged)
	{
		return buildStoreTxFields(type, item, qty, coinsBefore, coinsAfter, ambiguous, qtyMerged,
			UNKNOWN_ITEM_COUNT);
	}

	static Map<String, Object> buildStoreTxFields(String type, int item, int qty, long coinsBefore, long coinsAfter,
		boolean ambiguous, boolean qtyMerged, long executedQty)
	{
		Map<String, Object> fields = Fields.of("item", item, "qty", qty);
		long delta = coinsAfter - coinsBefore;
		boolean signOk = "store_buy".equals(type) ? delta < 0 : delta > 0;
		if (!ambiguous && signOk)
		{
			long gp = Math.abs(delta);
			fields.put("gp_total", gp);
			if (qtyMerged)
			{
				fields.put("qty_merged", true);
				if (executedQty != UNKNOWN_ITEM_COUNT)
				{
					fields.put("qty_executed", executedQty);
				}
			}
			else if (executedQty != UNKNOWN_ITEM_COUNT && executedQty != qty)
			{
				fields.put("qty_partial", true);
				fields.put("qty_executed", executedQty);
			}
			else if (executedQty == qty && qty > 1)
			{
				fields.put("unit_price_gp", gp / qty);
			}
		}
		else if (executedQty != UNKNOWN_ITEM_COUNT)
		{
			if ("store_sell".equals(type) && !ambiguous && !qtyMerged && delta == 0 && executedQty > 0)
			{
				fields.put("gp_total", 0L);
				fields.put("coins_unchanged", true);
			}
			if (qtyMerged)
			{
				fields.put("qty_merged", true);
			}
			else if (executedQty != qty)
			{
				fields.put("qty_partial", true);
			}
			fields.put("qty_executed", executedQty);
		}
		return fields;
	}

	static String storeTxType(MenuOptionClicked event)
	{
		String opt = event.getMenuOption() == null ? "" : event.getMenuOption();
		if (opt.startsWith("Buy"))
		{
			return "store_buy";
		}
		if (opt.startsWith("Sell"))
		{
			return "store_sell";
		}
		return null;
	}

	static boolean isStoreBuyOrSell(MenuOptionClicked event)
	{
		return storeTxType(event) != null;
	}
}
