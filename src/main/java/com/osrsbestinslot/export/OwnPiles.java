package com.osrsbestinslot.export;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.runelite.api.Actor;
import net.runelite.api.GraphicsObject;
import net.runelite.api.Projectile;
import net.runelite.api.Scene;
import net.runelite.api.Tile;
import net.runelite.api.TileItem;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.GraphicsObjectCreated;
import net.runelite.api.events.ItemDespawned;
import net.runelite.api.events.ProjectileMoved;
import net.runelite.client.util.Text;
import lombok.AllArgsConstructor;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
final class OwnPiles
{
	private final AccountConnectPlugin plugin;

	static final int GROUND_TRACK_MAX = 28;
	static final int GROUND_EARLY_MARGIN_TICKS = 2;
	static final int GROUND_TIMER_MIN_TICKS = 100;
	static final int REMOVAL_RESOLVE_MAX_TICKS = OffBookPendings.INV_DELTA_PENDING_MAX_TICKS + 1;
	final Deque<DroppedGroundItem> groundDrops = new ArrayDeque<>();
	final List<DropCandidates.TelegrabSighting> telegrabSightings = new ArrayList<>();
	static final int TELEGRAB_SIGHTING_CAP = 16;
	private final Set<Object> telegrabProjectilesSeen =
		Collections.newSetFromMap(new WeakHashMap<>());
	private final Map<DroppedGroundItem, Integer> pendingRemovals =
		new LinkedHashMap<>();
	volatile boolean groundObservationUnreliable;

	enum ScenePileState
	{
		PRESENT,
		NONE,
		UNKNOWN
	}

	@AllArgsConstructor
	static final class SceneTileItems
	{
		final ScenePileState state;
		final int count;
		final long[] quantities;

		static SceneTileItems unknown()
		{
			return new SceneTileItems(ScenePileState.UNKNOWN, 0, null);
		}

		static SceneTileItems of(int count, long[] quantities)
		{
			return new SceneTileItems(
				count <= 0 ? ScenePileState.NONE : ScenePileState.PRESENT,
				Math.max(count, 0),
				quantities);
		}
	}

	interface SceneGroundReader
	{
		SceneTileItems itemsOnTile(int item, int x, int y, int plane, Object excluding);
	}

	volatile SceneGroundReader sceneReader = this::readSceneTileItems;

	SceneTileItems sceneTileItems(int item, int x, int y, int plane, Object excluding)
	{
		SceneGroundReader r = sceneReader;
		if (r == null)
		{
			return SceneTileItems.unknown();
		}
		try
		{
			SceneTileItems s = r.itemsOnTile(item, x, y, plane, excluding);
			return s == null || s.state == null ? SceneTileItems.unknown() : s;
		}
		catch (RuntimeException e)
		{
			return SceneTileItems.unknown();
		}
	}

	private SceneTileItems readSceneTileItems(int item, int x, int y, int plane, Object excluding)
	{
		if (plugin.client == null)
		{
			return SceneTileItems.unknown();
		}
		WorldView wv = plugin.client.getTopLevelWorldView();
		if (wv == null)
		{
			return SceneTileItems.unknown();
		}
		Scene scene = wv.getScene();
		if (scene == null)
		{
			return SceneTileItems.unknown();
		}
		LocalPoint lp =
			LocalPoint.fromWorld(wv, x, y);
		if (lp == null)
		{
			return SceneTileItems.unknown();
		}
		Tile[][][] tiles = scene.getTiles();
		if (tiles == null || plane < 0 || plane >= tiles.length)
		{
			return SceneTileItems.unknown();
		}
		int sx = lp.getSceneX();
		int sy = lp.getSceneY();
		Tile[][] atPlane = tiles[plane];
		if (atPlane == null || sx < 0 || sx >= atPlane.length)
		{
			return SceneTileItems.unknown();
		}
		Tile[] col = atPlane[sx];
		if (col == null || sy < 0 || sy >= col.length)
		{
			return SceneTileItems.unknown();
		}
		Tile tile = col[sy];
		if (tile == null)
		{
			return SceneTileItems.unknown();
		}
		List<TileItem> items = tile.getGroundItems();
		if (items == null)
		{
			return SceneTileItems.of(0, new long[0]);
		}
		List<Long> qty = new ArrayList<>();
		for (TileItem it : items)
		{
			if (it != null && it != excluding && it.getId() == item)
			{
				qty.add((long) it.getQuantity());
			}
		}
		long[] q = new long[qty.size()];
		for (int i = 0; i < q.length; i++)
		{
			q[i] = qty.get(i);
		}
		return SceneTileItems.of(q.length, q);
	}

	static final class DroppedGroundItem
	{
		final int item;
		final long qty;
		final int x;
		final int y;
		final int plane;
		final Map<String, Object> location;
		final int dropTick;
		final int despawnTick;
		volatile boolean selfPickedUp;
		volatile int settleAttempts;
		volatile boolean takeArmed;
		volatile int provisionalMarkTick = -1;
		volatile boolean parkedForLiveTake;
		volatile boolean mergeShadow;
		volatile boolean attributionAmbiguous;
		volatile boolean qtyTieUncertain;

		DroppedGroundItem(int item, long qty, int x, int y, int plane, Map<String, Object> location,
			int dropTick, int despawnTick)
		{
			this.item = item;
			this.qty = qty;
			this.x = x;
			this.y = y;
			this.plane = plane;
			this.location = location;
			this.dropTick = dropTick;
			this.despawnTick = despawnTick;
		}
	}

	void trackGroundDrop(int item, long qty, int x, int y, int plane, Map<String, Object> location,
		int dropTick, int despawnTick, boolean quantityMerge, String sid, int seq)
	{
		synchronized (groundDrops)
		{
			DroppedGroundItem merged =
				quantityMerge && plugin.dropRecorder.dropSession.active() ? findGroundDrop(item, x, y, plane) : null;
			if (merged != null)
			{
				plugin.dropRecorder.adoptMergedPileIntoDropSession(merged, sid, seq);
				return;
			}
			while (groundDrops.size() >= GROUND_TRACK_MAX)
			{
				plugin.dropRecorder.abandonPileFromDropSession(groundDrops.pollFirst());
			}
			DroppedGroundItem g =
				new DroppedGroundItem(item, qty, x, y, plane, location, dropTick, despawnTick);
			g.mergeShadow = quantityMerge;
			groundDrops.addLast(g);
			plugin.dropRecorder.attachPileToDropSession(g, sid, seq);
		}
	}

	DroppedGroundItem findGroundDrop(int item, int x, int y, int plane)
	{
		String sid = plugin.dropRecorder.dropSession.sessionId();
		synchronized (groundDrops)
		{
			if (sid != null)
			{
				for (DroppedGroundItem g : groundDrops)
				{
					if (g.item == item && g.x == x && g.y == y && g.plane == plane
						&& sid.equals(plugin.dropRecorder.dropPileSession.get(g)))
					{
						return g;
					}
				}
			}
			for (DroppedGroundItem g : groundDrops)
			{
				if (g.item == item && g.x == x && g.y == y && g.plane == plane)
				{
					return g;
				}
			}
		}
		return null;
	}

	@AllArgsConstructor
	static final class GroundDespawnMatch
	{
		final DroppedGroundItem record;
		final boolean ambiguous;
	}

	GroundDespawnMatch matchDespawnedGroundDrop(int item, int x, int y, int plane)
	{
		String sid = plugin.dropRecorder.dropSession.sessionId();
		if (sid != null)
		{
			DroppedGroundItem owned = null;
			DroppedGroundItem unownedReal = null;
			synchronized (groundDrops)
			{
				for (DroppedGroundItem g : groundDrops)
				{
					if (g.item != item || g.x != x || g.y != y || g.plane != plane)
					{
						continue;
					}
					if (sid.equals(plugin.dropRecorder.dropPileSession.get(g)))
					{
						if (owned == null)
						{
							owned = g;
						}
					}
					else if (!g.mergeShadow && unownedReal == null)
					{
						unownedReal = g;
					}
				}
			}
			if (owned != null && unownedReal != null)
			{
				return new GroundDespawnMatch(unownedReal, true);
			}
			if (owned != null)
			{
				return new GroundDespawnMatch(owned, false);
			}
		}
		return new GroundDespawnMatch(findGroundDrop(item, x, y, plane), false);
	}

	List<DroppedGroundItem> sessionOwnedPilesAt(int item, int x, int y, int plane)
	{
		List<DroppedGroundItem> out = new ArrayList<>();
		String sid = plugin.dropRecorder.dropSession.sessionId();
		if (sid == null)
		{
			return out;
		}
		synchronized (groundDrops)
		{
			for (DroppedGroundItem g : groundDrops)
			{
				if (g.item == item && g.x == x && g.y == y && g.plane == plane
					&& sid.equals(plugin.dropRecorder.dropPileSession.get(g)))
				{
					out.add(g);
				}
			}
		}
		return out;
	}

	static Long despawningQuantity(Object despawnedItem)
	{
		if (despawnedItem instanceof TileItem)
		{
			return (long) ((TileItem) despawnedItem).getQuantity();
		}
		return null;
	}

	DroppedGroundItem resolveDespawnedGroundDrop(int item, int x, int y, int plane,
		Object despawnedItem)
	{
		GroundDespawnMatch m = matchDespawnedGroundDrop(item, x, y, plane);
		if (m.record != null && m.ambiguous)
		{
			m.record.attributionAmbiguous = true;
			plugin.dropRecorder.dropSession.resolutionAmbiguous(System.currentTimeMillis());
			return m.record;
		}
		if (m.record != null
			&& plugin.dropRecorder.dropSession.sessionId() != null
			&& plugin.dropRecorder.dropSession.sessionId().equals(plugin.dropRecorder.dropSessionForPile(m.record)))
		{
			SceneTileItems scene = sceneTileItems(item, x, y, plane, despawnedItem);
			if (scene.state != ScenePileState.UNKNOWN)
			{
				List<DroppedGroundItem> own = sessionOwnedPilesAt(item, x, y, plane);
				if (scene.count >= own.size())
				{
					plugin.dropRecorder.dropSession.resolutionAmbiguous(System.currentTimeMillis());
					return null;
				}
				if (own.size() > 1)
				{
					return chooseOwnPileByQuantity(own, despawnedItem);
				}
			}
		}
		return m.record;
	}

	private DroppedGroundItem chooseOwnPileByQuantity(List<DroppedGroundItem> own,
		Object despawnedItem)
	{
		Long q = despawningQuantity(despawnedItem);
		List<DroppedGroundItem> matches = new ArrayList<>();
		if (q != null)
		{
			for (DroppedGroundItem g : own)
			{
				if (g.qty == q)
				{
					matches.add(g);
				}
			}
		}
		if (matches.isEmpty())
		{
			plugin.dropRecorder.dropSession.resolutionAmbiguous(System.currentTimeMillis());
			return null;
		}
		DroppedGroundItem chosen = matches.get(0);
		if (matches.size() > 1)
		{
			chosen.qtyTieUncertain = true;
		}
		return chosen;
	}

	void clearGroundDrops()
	{
		synchronized (groundDrops)
		{
			groundDrops.clear();
		}
		synchronized (telegrabSightings)
		{
			telegrabSightings.clear();
		}
	}

	boolean isTrackedPileTile(int x, int y, int plane)
	{
		synchronized (groundDrops)
		{
			for (DroppedGroundItem g : groundDrops)
			{
				if (g.x == x && g.y == y && g.plane == plane)
				{
					return true;
				}
			}
		}
		synchronized (pendingRemovals)
		{
			for (DroppedGroundItem g : pendingRemovals.keySet())
			{
				if (g.x == x && g.y == y && g.plane == plane)
				{
					return true;
				}
			}
		}
		return false;
	}

	void recordTelegrabSighting(DropCandidates.TelegrabSighting s)
	{
		if (s == null || !isTrackedPileTile(s.x, s.y, s.plane))
		{
			return;
		}
		synchronized (telegrabSightings)
		{
			telegrabSightings.removeIf(o -> s.tick - o.tick > DropCandidates.TELEGRAB_WINDOW_TICKS || o.tick > s.tick);
			telegrabSightings.add(s);
			while (telegrabSightings.size() > TELEGRAB_SIGHTING_CAP)
			{
				telegrabSightings.remove(0);
			}
		}
	}

	void onProjectileMoved(ProjectileMoved event)
	{
		if (!plugin.grants.captureEnabled() || plugin.client == null || event == null || event.getProjectile() == null
			|| event.getProjectile().getId() != DropCandidates.TELEGRAB_PROJECTILE)
		{
			return;
		}
		Projectile pr = event.getProjectile();
		if (!telegrabProjectilesSeen.add(pr))
		{
			return;
		}
		WorldPoint target = pr.getTargetPoint();
		if (target == null && event.getPosition() != null)
		{
			target = WorldPoint.fromLocal(plugin.client, event.getPosition());
		}
		if (target == null)
		{
			return;
		}
		Actor src = pr.getSourceActor();
		boolean self = src != null && src == plugin.client.getLocalPlayer();
		String caster = src == null || src.getName() == null ? null : Text.removeTags(src.getName());
		WorldPoint from = src != null && src.getWorldLocation() != null ? src.getWorldLocation() : pr.getSourcePoint();
		recordTelegrabSighting(new DropCandidates.TelegrabSighting(target.getX(), target.getY(), target.getPlane(),
			plugin.client.getTickCount(), "projectile", self ? null : caster, self,
			from == null ? target.getX() : from.getX(), from == null ? target.getY() : from.getY()));
	}

	void onGraphicsObjectCreated(GraphicsObjectCreated event)
	{
		if (plugin.client == null || event == null || event.getGraphicsObject() == null
			|| event.getGraphicsObject().getId() != DropCandidates.TELEGRAB_IMPACT
			|| event.getGraphicsObject().getLocation() == null)
		{
			return;
		}
		GraphicsObject go = event.getGraphicsObject();
		WorldPoint wp = WorldPoint.fromLocal(plugin.client, go.getLocation());
		if (wp == null)
		{
			return;
		}
		recordTelegrabSighting(new DropCandidates.TelegrabSighting(wp.getX(), wp.getY(), go.getLevel(),
			plugin.client.getTickCount(), "impact", null, false, wp.getX(), wp.getY()));
	}

	static boolean takeCouldName(OffBookPendings.InvDeltaPending take, DroppedGroundItem g)
	{
		return g.item == take.item && (take.takeX < 0
			|| (g.x == take.takeX && g.y == take.takeY && g.plane == take.takePlane));
	}

	private List<DroppedGroundItem> trackedPiles()
	{
		List<DroppedGroundItem> all = new ArrayList<>();
		synchronized (pendingRemovals)
		{
			all.addAll(pendingRemovals.keySet());
		}
		synchronized (groundDrops)
		{
			all.addAll(groundDrops);
		}
		return all;
	}

	void flagTakeArmedPiles(OffBookPendings.InvDeltaPending take)
	{
		for (DroppedGroundItem g : trackedPiles())
		{
			g.takeArmed = g.takeArmed || takeCouldName(take, g);
		}
	}

	private DroppedGroundItem soleClaimablePile(OffBookPendings.InvDeltaPending take)
	{
		DroppedGroundItem found = null;
		for (DroppedGroundItem g : trackedPiles())
		{
			if (!g.selfPickedUp && takeCouldName(take, g))
			{
				if (found != null)
				{
					return null;
				}
				found = g;
			}
		}
		return found;
	}

	boolean markGroundDropSelfPickedUp(OffBookPendings.InvDeltaPending take, long rawGain,
		List<OffBookPendings.InvDeltaPending> snapshot, int currentTick)
	{
		if (take == null)
		{
			return false;
		}
		for (OffBookPendings.InvDeltaPending other : snapshot)
		{
			if (other != take && "pickup".equals(other.base) && other.item == take.item)
			{
				return false;
			}
		}
		DroppedGroundItem g = soleClaimablePile(take);
		if (g == null || rawGain != g.qty)
		{
			return false;
		}
		g.selfPickedUp = true;
		if (stillOnGround(g))
		{
			g.provisionalMarkTick = currentTick;
		}
		return true;
	}

	private boolean stillOnGround(DroppedGroundItem g)
	{
		synchronized (groundDrops)
		{
			return groundDrops.contains(g);
		}
	}

	void settlePendingRemovals(int currentTick, boolean tickPass, boolean unreliable)
	{
		Map<DroppedGroundItem, Integer> due = new LinkedHashMap<>();
		synchronized (pendingRemovals)
		{
			Iterator<Map.Entry<DroppedGroundItem, Integer>> it =
				pendingRemovals.entrySet().iterator();
			while (it.hasNext())
			{
				Map.Entry<DroppedGroundItem, Integer> e = it.next();
				int waited = currentTick - e.getValue();
				if (tickPass)
				{
					e.getKey().settleAttempts++;
				}
				if (unreliable || e.getKey().selfPickedUp || waited >= REMOVAL_RESOLVE_MAX_TICKS
					|| waited < 0 || e.getKey().settleAttempts > REMOVAL_RESOLVE_MAX_TICKS)
				{
					due.put(e.getKey(), e.getValue());
					it.remove();
				}
			}
		}
		for (Map.Entry<DroppedGroundItem, Integer> e : due.entrySet())
		{
			emitGroundRemoval(e.getKey(), e.getValue(), unreliable || groundObservationUnreliable);
		}
	}

	void clearPendingRemovals()
	{
		settlePendingRemovals(plugin.client == null ? 0 : plugin.client.getTickCount(), false, true);
	}

	private boolean timerExpiryIsStillProvable(DroppedGroundItem g, int currentTick,
		boolean observationUnreliable)
	{
		return !observationUnreliable
			&& g.despawnTick >= 0
			&& currentTick >= g.despawnTick - GROUND_EARLY_MARGIN_TICKS
			&& currentTick <= g.despawnTick + GROUND_EARLY_MARGIN_TICKS
			&& g.provisionalMarkTick < 0
			&& !g.parkedForLiveTake
			&& !plugin.offBook.hasArmedPickupFor(g);
	}

	void emitGroundRemoval(DroppedGroundItem g, int currentTick, boolean observationUnreliable)
	{
		Map<String, Object> fields = Fields.of("item", g.item, "qty", g.qty);
		if (g.location != null)
		{
			fields.put("location", g.location);
		}
		fields.put("ticks_on_ground", Math.max(0, currentTick - g.dropTick));
		int sinceMark = currentTick - g.provisionalMarkTick;
		if (g.selfPickedUp && g.provisionalMarkTick >= 0
			&& (sinceMark < 0 || sinceMark > GROUND_EARLY_MARGIN_TICKS))
		{
			g.selfPickedUp = false;
		}
		String cause;
		if (g.selfPickedUp)
		{
			cause = "self_pickup";
		}
		else if (g.takeArmed && !timerExpiryIsStillProvable(g, currentTick, observationUnreliable))
		{
			cause = "unknown";
		}
		else if (observationUnreliable)
		{
			cause = "unknown";
		}
		else if (g.despawnTick < 0)
		{
			cause = "unknown";
		}
		else if (currentTick >= g.despawnTick - GROUND_EARLY_MARGIN_TICKS)
		{
			cause = (currentTick - g.dropTick) < GROUND_TIMER_MIN_TICKS ? "unknown" : "despawn_timer";
		}
		else
		{
			cause = "removed_early";
		}
		fields.put("cause", cause);
		fields.put("recipient", "UNKNOWN");
		String dropSid = g.attributionAmbiguous ? null : plugin.dropRecorder.dropSessionForPile(g);
		int dropSeq = plugin.dropRecorder.dropSeqForPile(g);
		boolean resolvedForAudit = false;
		if (dropSid != null)
		{
			fields.put("drop_session_id", dropSid);
			fields.put("drop_seq", dropSeq);
			if (g.qtyTieUncertain)
			{
				fields.put("attribution_uncertain", "equal_quantity_own_piles");
			}
		}
		Map<String, Object> tile = Fields.of("x", g.x, "y", g.y, "plane", g.plane);
		fields.put("tile", tile);
		if (!"self_pickup".equals(cause))
		{
			Map<String, Object> grab;
			synchronized (telegrabSightings)
			{
				grab = DropCandidates.telegrabAt(telegrabSightings, g.x, g.y, g.plane, currentTick);
			}
			if (grab != null)
			{
				fields.put("telegrab", grab);
			}
		}
		if ("removed_early".equals(cause))
		{
			List<Map<String, Object>> present =
				DropCandidates.candidatesAt(plugin.dropRecorder.observedPlayers(), g.x, g.y, g.plane);
			if (!present.isEmpty())
			{
				fields.put("taken_by_candidates", present);
			}
			String resolved = fields.containsKey("telegrab") ? null : DropCandidates.resolveCounterparty(present);
			String status = DropCandidates.statusFor(present, resolved);
			fields.put("counterparty_status", status);
			if (resolved != null)
			{
				resolvedForAudit = true;
				fields.put("counterparty_inferred", resolved);
			}
		}
		else
		{
			fields.put("counterparty_status", DropCandidates.STATUS_UNKNOWN);
		}
		plugin.events.emitEvent("ground_removed", fields);
		plugin.dropRecorder.noteDropAuditRemoval(dropSid, resolvedForAudit);
		plugin.dropRecorder.releasePileFromDropSession(g);
	}

	void onItemDespawned(ItemDespawned event)
	{
		if (event != null && plugin.gameplayReady()) plugin.ownGameplay.groundClues.despawned(plugin.client, event.getItem(), System.currentTimeMillis());
		if (plugin.client == null || event == null || event.getItem() == null || event.getTile() == null)
		{
			return;
		}
		WorldPoint tw = event.getTile().getWorldLocation();
		if (tw == null)
		{
			return;
		}
		DroppedGroundItem g = resolveDespawnedGroundDrop(
			event.getItem().getId(), tw.getX(), tw.getY(), tw.getPlane(), event.getItem());
		if (g == null)
		{
			return;
		}
		synchronized (groundDrops)
		{
			groundDrops.remove(g);
		}
		int now = plugin.client.getTickCount();
		if (!g.selfPickedUp && plugin.offBook.hasArmedPickupFor(g))
		{
			g.takeArmed = true;
			g.parkedForLiveTake = true;
			synchronized (pendingRemovals)
			{
				pendingRemovals.put(g, now);
			}
			return;
		}
		emitGroundRemoval(g, now, groundObservationUnreliable);
	}
}
