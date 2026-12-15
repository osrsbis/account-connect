package com.osrsbestinslot.export;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import net.runelite.api.InventoryID;
import net.runelite.api.ItemContainer;
import net.runelite.api.MenuAction;
import net.runelite.api.Tile;
import net.runelite.api.TileItem;
import net.runelite.api.Varbits;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.ItemQuantityChanged;
import net.runelite.api.events.ItemSpawned;
import net.runelite.api.events.MenuOptionClicked;

@RequiredArgsConstructor
final class OffBookPendings
{
	private final AccountConnectPlugin plugin;

	private static final Pattern TRAILING_QTY = Pattern.compile("(\\d{1,9})\\s*$");

	static final int INV_DELTA_PENDING_MAX_TICKS = 5;
	static final int ALCH_PENDING_MAX_TICKS = 2;
	static final int DROP_PENDING_MAX_TICKS = 16;
	static final int DROP_SPAWN_MAX_DIST = 2;
	static final int DROP_CORROBORATION_MAX_TICKS = 2;
	static final int INV_PENDING_MAX = 28;
	final Deque<InvDeltaPending> invDeltaPendings = new ArrayDeque<>();

	static final class InvDeltaPending
	{
		final String base;
		final int item;
		final String spell;
		volatile long beforeCount;
		final long beforeCoins;
		final Map<String, Object> location;
		final Boolean wilderness;
		final int tick;
		final String dropSessionId;
		final int dropSeq;
		volatile long spawnQuantity = -1;
		volatile int spawnCorroboratedTick = -1;
		volatile long lossBuildSeq = -1;
		volatile int spawnX = -1;
		volatile int spawnY = -1;
		volatile int spawnPlane = -1;
		final int takeX;
		final int takeY;
		final int takePlane;

		InvDeltaPending(String base, int item, String spell, long beforeCount, long beforeCoins,
			Map<String, Object> location, Boolean wilderness, int tick)
		{
			this(base, item, spell, beforeCount, beforeCoins, location, wilderness, tick, -1, -1, -1, null, 0);
		}

		InvDeltaPending(String base, int item, String spell, long beforeCount, long beforeCoins,
			Map<String, Object> location, Boolean wilderness, int tick,
			int takeX, int takeY, int takePlane, String dropSessionId, int dropSeq)
		{
			this.dropSessionId = dropSessionId;
			this.dropSeq = dropSeq;
			this.takeX = takeX;
			this.takeY = takeY;
			this.takePlane = takePlane;
			this.base = base;
			this.item = item;
			this.spell = spell;
			this.beforeCount = beforeCount;
			this.beforeCoins = beforeCoins;
			this.location = location;
			this.wilderness = wilderness;
			this.tick = tick;
		}
	}

	static int parseTrailingQty(String option)
	{
		Matcher m = TRAILING_QTY.matcher(AccountConnectPlugin.MENU_TAG.matcher(option).replaceAll(""));
		if (!m.find())
		{
			return 1;
		}
		try
		{
			return Integer.parseInt(m.group(1));
		}
		catch (NumberFormatException e)
		{
			return 1;
		}
	}

	void maybeArmInvDeltaPending(MenuOptionClicked event)
	{
		if (!plugin.activityLogActive())
		{
			return;
		}
		String action = offBookMenuAction(event);
		if (action == null)
		{
			return;
		}
		int item = offBookItemId(event, action);
		if (item <= 0)
		{
			return;
		}
		String base = action.startsWith("alch") ? "alch" : action;
		if ("drop".equals(base))
		{
			plugin.dropRecorder.onDropActionForRecording();
		}
		String spell = "alch_high".equals(action) ? "high" : ("alch_low".equals(action) ? "low" : null);
		ItemContainer inv = plugin.client == null ? null : plugin.client.getItemContainer(InventoryID.INVENTORY);
		long beforeCount = plugin.snapshots.countItem(inv, item);
		long beforeCoins = plugin.snapshots.countItem(inv, SnapshotBuilder.COINS_ID);
		int tick = plugin.client == null ? 0 : plugin.client.getTickCount();
		Map<String, Object> location = "alch".equals(base) ? null : plugin.snapshots.currentLocation();
		Boolean wilderness = "drop".equals(base)
			? (plugin.client != null && plugin.client.getVarbitValue(Varbits.IN_WILDERNESS) > 0)
			: null;
		int[] tile = "pickup".equals(base) ? groundTakeTile(event) : new int[]{-1, -1, -1};
		InvDeltaPending armed = new InvDeltaPending(base, item, spell, beforeCount, beforeCoins,
			location, wilderness, tick, tile[0], tile[1], tile[2],
			"drop".equals(base) && plugin.grants.dropRecordingEnabled() ? plugin.dropRecorder.pendingDropSessionId : null,
			"drop".equals(base) && plugin.grants.dropRecordingEnabled() ? plugin.dropRecorder.pendingDropSeq : 0);
		synchronized (invDeltaPendings)
		{
			while (invDeltaPendings.size() >= INV_PENDING_MAX)
			{
				invDeltaPendings.pollFirst();
			}
			invDeltaPendings.addLast(armed);
		}
		if ("pickup".equals(base))
		{
			plugin.piles.flagTakeArmedPiles(armed);
		}
	}

	int[] groundTakeTile(MenuOptionClicked event)
	{
		int[] none = {-1, -1, -1};
		if (plugin.client == null || event == null || !isGroundItemOpcode(event.getMenuAction()))
		{
			return none;
		}
		try
		{
			WorldPoint w = WorldPoint.fromScene(
				plugin.client, event.getParam0(), event.getParam1(), plugin.client.getPlane());
			return w == null ? none : new int[]{w.getX(), w.getY(), w.getPlane()};
		}
		catch (RuntimeException e)
		{
			return none;
		}
	}

	static boolean isGroundItemOpcode(MenuAction a)
	{
		return a == MenuAction.GROUND_ITEM_FIRST_OPTION
			|| a == MenuAction.GROUND_ITEM_SECOND_OPTION
			|| a == MenuAction.GROUND_ITEM_THIRD_OPTION
			|| a == MenuAction.GROUND_ITEM_FOURTH_OPTION
			|| a == MenuAction.GROUND_ITEM_FIFTH_OPTION;
	}

	static int offBookItemId(MenuOptionClicked event, String action)
	{
		int item = event.getItemId();
		if (item > 0 || !"pickup".equals(action) || !isGroundItemOpcode(event.getMenuAction()))
		{
			return item;
		}
		return event.getId();
	}

	InvDeltaPending pendingDropForSpawn(int item, int tick)
	{
		if (plugin.death.deathPending != null)
		{
			clearInvDeltaPendings();
			return null;
		}
		synchronized (invDeltaPendings)
		{
			InvDeltaPending expiredCorroboration = null;
			Iterator<InvDeltaPending> it = invDeltaPendings.iterator();
			while (it.hasNext())
			{
				InvDeltaPending p = it.next();
				if (!"drop".equals(p.base) || p.item != item) continue;
				if (tick - p.tick > DROP_PENDING_MAX_TICKS)
				{
					it.remove();
					continue;
				}
				if (p.spawnCorroboratedTick < 0) return p;
				if (expiredCorroboration == null
					&& tick - p.spawnCorroboratedTick > DROP_CORROBORATION_MAX_TICKS)
				{
					expiredCorroboration = p;
				}
			}
			return expiredCorroboration;
		}
	}

	void resolveDropPendingOnGroundSpawn(InvDeltaPending p, long invCountAfter, int currentTick,
		int tileX, int tileY, int tilePlane, long quantityAdded)
	{
		if (p == null) return;
		synchronized (invDeltaPendings)
		{
			if (!invDeltaPendings.contains(p)) return;
			if (tileX >= 0 && tileY >= 0 && tilePlane >= 0)
			{
				p.spawnX = tileX;
				p.spawnY = tileY;
				p.spawnPlane = tilePlane;
			}
			p.spawnCorroboratedTick = currentTick;
			p.spawnQuantity = quantityAdded;
			if (p.beforeCount <= invCountAfter) return;
			invDeltaPendings.remove(p);
		}
		long outer = plugin.uploader.triggerChangeBuildSeq;
		plugin.uploader.triggerChangeBuildSeq = p.lossBuildSeq;
		try
		{
			completeDropPending(p, p.beforeCount - invCountAfter);
		}
		finally
		{
			plugin.uploader.triggerChangeBuildSeq = outer;
		}
	}

	private long completeDropPending(InvDeltaPending p, long available)
	{
		long qty = p.spawnQuantity > 0 ? Math.min(available, p.spawnQuantity) : available;
		synchronized (invDeltaPendings)
		{
			for (InvDeltaPending other : invDeltaPendings)
			{
				if (other != p && "drop".equals(other.base) && other.item == p.item
					&& other.beforeCount == p.beforeCount)
				{
					other.beforeCount = Math.max(0, other.beforeCount - qty);
				}
			}
		}
		emitDropEvent(p, qty);
		return qty;
	}

	void clearInvDeltaPendings()
	{
		synchronized (invDeltaPendings)
		{
			invDeltaPendings.clear();
		}
	}

	private void removeInvDeltaPending(InvDeltaPending p)
	{
		synchronized (invDeltaPendings)
		{
			invDeltaPendings.remove(p);
		}
	}

	private void emitDropEvent(InvDeltaPending p, long qty)
	{
		if (!plugin.activityLogActive())
		{
			return;
		}
		Map<String, Object> fields = Fields.of("item", p.item, "qty", qty);
		if (p.location != null)
		{
			fields.put("location", p.location);
		}
		fields.put("wilderness", p.wilderness != null && p.wilderness);
		if (p.spawnX >= 0)
		{
			Map<String, Object> tile = Fields.of("x", p.spawnX, "y", p.spawnY, "plane", p.spawnPlane);
			fields.put("tile", tile);
		}
		plugin.putWorldContext(fields);
		String auditSessionId = null;
		if (plugin.dropRecorder.dropSession.active() && p.dropSessionId != null
			&& p.dropSessionId.equals(plugin.dropRecorder.dropSession.sessionId()) && p.dropSeq > 0)
		{
			auditSessionId = p.dropSessionId;
			fields.put("drop_session_id", auditSessionId);
			fields.put("drop_seq", p.dropSeq);
		}
		if (p.wilderness != null && p.wilderness)
		{
			plugin.wilderness.attachSurroundingSnapshot(fields, "surrounding_at_drop");
		}
		plugin.events.emitEvent("drop", fields);
		plugin.dropRecorder.noteDropAuditEvent(auditSessionId);
	}

	private void handleGroundItemForDropPending(TileItem it, Tile tile,
		boolean stackGrew, boolean quantityMerge, long quantityAdded)
	{
		if (plugin.client == null || it == null || tile == null)
		{
			return;
		}
		if (it.getOwnership() != TileItem.OWNERSHIP_SELF)
		{
			return;
		}
		WorldPoint pw = plugin.selfLocation();
		WorldPoint tw = tile.getWorldLocation();
		if (pw == null || tw == null || pw.getPlane() != tw.getPlane())
		{
			return;
		}
		int dist = Math.abs(pw.getX() - tw.getX()) + Math.abs(pw.getY() - tw.getY());
		long invCount = plugin.snapshots.countItem(plugin.client.getItemContainer(InventoryID.INVENTORY), it.getId());
		int tick = plugin.client.getTickCount();
		if (dist > DROP_SPAWN_MAX_DIST || !stackGrew || quantityAdded <= 0) return;
		InvDeltaPending p = pendingDropForSpawn(it.getId(), tick);
		if (p == null) return;
		plugin.piles.trackGroundDrop(it.getId(), it.getQuantity(), tw.getX(), tw.getY(), tw.getPlane(),
			plugin.snapshots.currentLocation(), tick, it.getDespawnTime(), quantityMerge, p.dropSessionId, p.dropSeq);
		resolveDropPendingOnGroundSpawn(p, invCount, tick, tw.getX(), tw.getY(), tw.getPlane(), quantityAdded);
	}

	void onItemSpawned(ItemSpawned event)
	{
		if (event != null && plugin.gameplayReady()) plugin.ownGameplay.groundClues.spawned(plugin.client, event.getItem(), System.currentTimeMillis());
		handleGroundItemForDropPending(event.getItem(), event.getTile(), true, false,
			event.getItem() == null ? 0 : event.getItem().getQuantity());
	}

	void onItemQuantityChanged(ItemQuantityChanged event)
	{
		handleGroundItemForDropPending(event.getItem(), event.getTile(),
			event.getNewQuantity() > event.getOldQuantity(), true,
			(long) event.getNewQuantity() - event.getOldQuantity());
	}

	boolean hasArmedPickupFor(OwnPiles.DroppedGroundItem g)
	{
		synchronized (invDeltaPendings)
		{
			for (InvDeltaPending p : invDeltaPendings)
			{
				if ("pickup".equals(p.base) && OwnPiles.takeCouldName(p, g))
				{
					return true;
				}
			}
		}
		return false;
	}

	static String offBookMenuAction(MenuOptionClicked event)
	{
		String opt = event.getMenuOption() == null ? "" : event.getMenuOption();
		if (opt.equals("Drop"))
		{
			return "drop";
		}
		if (opt.equals("Take"))
		{
			return "pickup";
		}
		if (opt.startsWith("Cast"))
		{
			String combined = opt + " " + (event.getMenuTarget() == null ? "" : event.getMenuTarget());
			if (combined.contains("High Level Alchemy"))
			{
				return "alch_high";
			}
			if (combined.contains("Low Level Alchemy"))
			{
				return "alch_low";
			}
		}
		return null;
	}

	void resolveInvDeltaPendings(ItemContainer inv, long coinsAfter, int currentTick)
	{
		List<InvDeltaPending> snapshot;
		synchronized (invDeltaPendings)
		{
			if (invDeltaPendings.isEmpty())
			{
				return;
			}
			snapshot = new ArrayList<>(invDeltaPendings);
		}
		for (InvDeltaPending p : snapshot)
		{
			long used = resolveOnePending(p, plugin.snapshots.countItem(inv, p.item), coinsAfter, currentTick, snapshot);
			if (used > 0 && "pickup".equals(p.base))
			{
				for (InvDeltaPending other : snapshot)
				{
					if (other != p && "pickup".equals(other.base) && other.item == p.item)
					{
						other.beforeCount += used;
					}
				}
			}
		}
	}

	long resolveOnePending(InvDeltaPending p, long itemCountAfter, long coinsAfter,
		int currentTick, List<InvDeltaPending> snapshot)
	{
		if ("drop".equals(p.base))
		{
			long dropDelta = p.beforeCount - itemCountAfter;
			int spawnTick = p.spawnCorroboratedTick;
			if (dropDelta > 0 && spawnTick >= 0 && currentTick - spawnTick <= DROP_CORROBORATION_MAX_TICKS)
			{
				removeInvDeltaPending(p);
				return completeDropPending(p, dropDelta);
			}
			if (dropDelta > 0 && spawnTick < 0 && p.lossBuildSeq < 0)
			{
				p.lossBuildSeq = plugin.uploader.triggerChangeBuildSeq;
			}
			if (currentTick - p.tick > DROP_PENDING_MAX_TICKS)
			{
				removeInvDeltaPending(p);
			}
			return 0;
		}
		if ("pickup".equals(p.base) && currentTick - p.tick > INV_DELTA_PENDING_MAX_TICKS)
		{
			removeInvDeltaPending(p);
			return 0;
		}
		long delta = "pickup".equals(p.base) ? (itemCountAfter - p.beforeCount) : (p.beforeCount - itemCountAfter);
		long gp = coinsAfter - p.beforeCoins;
		boolean landed = delta > 0 && (!"alch".equals(p.base) || gp > 0);
		if (!landed)
		{
			int window = "pickup".equals(p.base) ? INV_DELTA_PENDING_MAX_TICKS : ALCH_PENDING_MAX_TICKS;
			if (currentTick - p.tick > window)
			{
				removeInvDeltaPending(p);
			}
			return 0;
		}
		removeInvDeltaPending(p);
		if (!plugin.activityLogActive())
		{
			return delta;
		}
		Map<String, Object> fields = Fields.of("item", p.item, "qty", delta);
		if ("alch".equals(p.base))
		{
			fields.put("spell", p.spell);
			fields.put("gp", gp);
			plugin.events.emitEvent("alch", fields);
			return delta;
		}
		if (p.location != null)
		{
			fields.put("location", p.location);
		}
		if (plugin.piles.markGroundDropSelfPickedUp(p, delta, snapshot, currentTick))
		{
			plugin.piles.settlePendingRemovals(currentTick, false, false);
		}
		plugin.events.emitEvent("pickup", fields);
		return delta;
	}
}
