package com.osrsbestinslot.export;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class DropSessionRecorder
{
	public static final long TAIL_MILLIS = 5_000L;

	public static final long PENDING_DROP_EXPIRY_MILLIS = 10_000L;

	public static final long MAX_SESSION_MILLIS = 30L * 60L * 1_000L;

	public static final long ORPHANED_STATE_GRACE_MILLIS = 30_000L;

	static final long NO_STOP = -1L;

	public enum Outcome
	{
		COMPLETE,
		INTERRUPTED
	}

	public static final String REASON_NONE = "none";
	public static final String REASON_EXTERNAL = "external_interrupt";
	public static final String REASON_LIVE_PILES = "piles_still_live";
	public static final String REASON_PENDING_DROPS = "pending_drops_outstanding";
	public static final String REASON_PENDING_EXPIRED = "pending_drop_expired";
	public static final String REASON_PILE_ABANDONED = "pile_abandoned";
	public static final String REASON_AMBIGUOUS_DESPAWN = "ambiguous_despawn";
	public static final String REASON_PILE_SCENE_GONE = "pile_gone_from_scene";
	public static final String REASON_ORPHANED_STATE = "orphaned_session_state";
	public static final String REASON_MAX_DURATION = "max_session_duration";

	private String sessionId;
	private int nextSeq;
	private long startedAtMillis;
	long stopAtMillis = NO_STOP;
	private boolean interrupted;
	final Set<String> activePiles = new LinkedHashSet<>();
	final Map<Integer, Long> pendingDrops = new LinkedHashMap<>();
	private int dropCount;
	private boolean unprovable;
	private String reason = REASON_NONE;
	private String backstopReason;
	private long orphanedSinceMillis = NO_STOP;

	public String sessionId()
	{
		return sessionId;
	}

	public boolean active()
	{
		return sessionId != null;
	}

	public long startedAtMillis()
	{
		return startedAtMillis;
	}

	public int dropCount()
	{
		return dropCount;
	}

	public boolean unprovable()
	{
		return unprovable;
	}

	public String reason()
	{
		if (backstopReason != null)
		{
			return backstopReason;
		}
		if (interrupted)
		{
			return REASON_EXTERNAL;
		}
		if (!reason.equals(REASON_NONE))
		{
			return reason;
		}
		if (!activePiles.isEmpty())
		{
			return REASON_LIVE_PILES;
		}
		if (!pendingDrops.isEmpty())
		{
			return REASON_PENDING_DROPS;
		}
		return REASON_NONE;
	}

	public boolean stopPending()
	{
		return stopAtMillis != NO_STOP;
	}

	public int onDropAction(String sessionIdIfNew, long nowMillis)
	{
		if (sessionId == null)
		{
			sessionId = sessionIdIfNew;
			startedAtMillis = nowMillis;
			clearSession();
		}
		stopAtMillis = NO_STOP;
		dropCount++;
		int seq = ++nextSeq;
		pendingDrops.put(seq, nowMillis + PENDING_DROP_EXPIRY_MILLIS);
		return seq;
	}

	public void pileActive(String pileKey, int seq)
	{
		if (sessionId == null || pileKey == null)
		{
			return;
		}
		pendingDrops.remove(seq);
		activePiles.add(pileKey);
		stopAtMillis = NO_STOP;
	}

	public void pendingDropResolved(int seq)
	{
		if (sessionId == null)
		{
			return;
		}
		pendingDrops.remove(seq);
	}

	public void pileRemoved(String pileKey, long nowMillis)
	{
		if (removePile(pileKey)) maybeArmStop(nowMillis);
	}

	public void pileAbandoned(String pileKey, long nowMillis)
	{
		if (removePile(pileKey)) markUnprovable(REASON_PILE_ABANDONED, nowMillis);
	}

	public void resolutionAmbiguous(long nowMillis)
	{
		if (sessionId != null) markUnprovable(REASON_AMBIGUOUS_DESPAWN, nowMillis);
	}

	public void pileGoneFromScene(String pileKey, long nowMillis)
	{
		if (removePile(pileKey)) markUnprovable(REASON_PILE_SCENE_GONE, nowMillis);
	}

	private boolean removePile(String pileKey)
	{
		return sessionId != null && pileKey != null && activePiles.remove(pileKey);
	}

	private void markUnprovable(String why, long nowMillis)
	{
		unprovable = true;
		if (reason.equals(REASON_NONE)) reason = why;
		maybeArmStop(nowMillis);
	}

	public List<Integer> settle(long nowMillis)
	{
		List<Integer> expired = new ArrayList<>();
		if (sessionId == null)
		{
			return expired;
		}
		Iterator<Map.Entry<Integer, Long>> it = pendingDrops.entrySet().iterator();
		while (it.hasNext())
		{
			Map.Entry<Integer, Long> e = it.next();
			if (nowMillis >= e.getValue())
			{
				expired.add(e.getKey());
				it.remove();
			}
		}
		if (expired.isEmpty()) maybeArmStop(nowMillis);
		else markUnprovable(REASON_PENDING_EXPIRED, nowMillis);
		return expired;
	}

	public boolean enforceBackstops(long nowMillis, boolean callerHoldsOwnedPile)
	{
		if (sessionId == null)
		{
			return false;
		}
		if (nowMillis - startedAtMillis >= MAX_SESSION_MILLIS)
		{
			backstopReason = REASON_MAX_DURATION;
			interrupt();
			return true;
		}
		if (callerHoldsOwnedPile || !pendingDrops.isEmpty())
		{
			orphanedSinceMillis = NO_STOP;
			return false;
		}
		if (orphanedSinceMillis == NO_STOP)
		{
			orphanedSinceMillis = nowMillis;
			return false;
		}
		if (nowMillis - orphanedSinceMillis >= ORPHANED_STATE_GRACE_MILLIS)
		{
			backstopReason = REASON_ORPHANED_STATE;
			interrupt();
			return true;
		}
		return false;
	}

	private void maybeArmStop(long nowMillis)
	{
		if (sessionId == null || stopAtMillis != NO_STOP)
		{
			return;
		}
		if (activePiles.isEmpty() && pendingDrops.isEmpty())
		{
			stopAtMillis = nowMillis + TAIL_MILLIS;
		}
	}

	public boolean shouldStop(long nowMillis)
	{
		return stopAtMillis != NO_STOP && nowMillis >= stopAtMillis;
	}

	public void interrupt()
	{
		if (sessionId == null)
		{
			return;
		}
		interrupted = true;
		unprovable = true;
		stopAtMillis = 0L;
	}

	public Outcome finish()
	{
		boolean proven = !interrupted
			&& !unprovable
			&& activePiles.isEmpty()
			&& pendingDrops.isEmpty();
		Outcome outcome = proven ? Outcome.COMPLETE : Outcome.INTERRUPTED;
		sessionId = null;
		stopAtMillis = NO_STOP;
		startedAtMillis = 0L;
		clearSession();
		return outcome;
	}

	private void clearSession()
	{
		nextSeq = 0;
		interrupted = false;
		unprovable = false;
		reason = REASON_NONE;
		backstopReason = null;
		orphanedSinceMillis = NO_STOP;
		activePiles.clear();
		pendingDrops.clear();
		dropCount = 0;
	}

	public static String pileKey(int item, int x, int y, int plane, int seq)
	{
		return item + ":" + x + ":" + y + ":" + plane + ":" + seq;
	}
}
