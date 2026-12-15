package com.osrsbestinslot.export;

import java.util.Collections;

final class OffBookHooks
{
	private OffBookHooks()
	{
	}

	static void resolveDropPendingOnGroundSpawn(OffBookPendings o, int spawnedItemId, int dist, long invCountAfter, int currentTick)
	{
		resolveDropPendingOnGroundSpawn(o, spawnedItemId, dist, invCountAfter, currentTick, true);
	}

	static void resolveDropPendingOnGroundSpawn(OffBookPendings o, int spawnedItemId, int dist, long invCountAfter, int currentTick,
		boolean stackGrew)
	{
		resolveDropPendingOnGroundSpawn(o, spawnedItemId, dist, invCountAfter, currentTick, stackGrew, -1, -1, -1);
	}

	static void resolveDropPendingOnGroundSpawn(OffBookPendings o, int spawnedItemId, int dist, long invCountAfter, int currentTick,
		boolean stackGrew, int tileX, int tileY, int tilePlane)
	{
		if (dist > OffBookPendings.DROP_SPAWN_MAX_DIST || !stackGrew) return;
		o.resolveDropPendingOnGroundSpawn(o.pendingDropForSpawn(spawnedItemId, currentTick), invCountAfter,
			currentTick, tileX, tileY, tilePlane, -1);
	}

	static void resolveInvDeltaPending(OffBookPendings o, long itemCountAfter, long coinsAfter, int currentTick)
	{
		OffBookPendings.InvDeltaPending p;
		synchronized (o.invDeltaPendings)
		{
			p = o.invDeltaPendings.peekFirst();
		}
		if (p == null)
		{
			return;
		}
		o.resolveOnePending(p, itemCountAfter, coinsAfter, currentTick, Collections.singletonList(p));
	}
}
