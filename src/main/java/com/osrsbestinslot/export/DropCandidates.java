package com.osrsbestinslot.export;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import lombok.AllArgsConstructor;

public final class DropCandidates
{
	private DropCandidates()
	{
	}

	public static final String STATUS_RESOLVED = "RESOLVED";
	public static final String STATUS_AMBIGUOUS = "AMBIGUOUS";
	public static final String STATUS_UNKNOWN = "UNKNOWN";

	public static final int CANDIDATE_RANGE_TILES = 3;

	public static final int CANDIDATE_CAP = 8;

	public static final int NO_ANIMATION = -1;

	@AllArgsConstructor
	public static final class Observed
	{
		public final String rsn;
		public final int x;
		public final int y;
		public final int plane;
		public final int combatLevel;
		public final int animation;
	}

	@AllArgsConstructor
	public static final class TelegrabSighting
	{
		public final int x;
		public final int y;
		public final int plane;
		public final int tick;
		public final String via;
		public final String caster;
		public final boolean casterSelf;
		public final int casterX;
		public final int casterY;
	}

	public static final int TELEGRAB_WINDOW_TICKS = 10;

	public static final int TELEGRAB_RANGE_TILES = 10;

	public static final int TELEGRAB_CAST_ANIMATION = 723;

	public static final int TELEGRAB_PROJECTILE = 143;

	public static final int TELEGRAB_IMPACT = 144;

	public static Map<String, Object> telegrabAt(List<TelegrabSighting> sightings,
		int pileX, int pileY, int pilePlane, int removalTick)
	{
		if (sightings == null)
		{
			return null;
		}
		TelegrabSighting latest = null;
		TelegrabSighting named = null;
		Set<String> via = new TreeSet<>();
		for (TelegrabSighting s : sightings)
		{
			if (s == null || s.x != pileX || s.y != pileY || s.plane != pilePlane)
			{
				continue;
			}
			int age = removalTick - s.tick;
			if (age < 0 || age > TELEGRAB_WINDOW_TICKS)
			{
				continue;
			}
			via.add(s.via);
			if (latest == null || s.tick >= latest.tick)
			{
				latest = s;
			}
			if ((s.caster != null || s.casterSelf) && (named == null || s.tick >= named.tick))
			{
				named = s;
			}
		}
		if (latest == null)
		{
			return null;
		}
		Map<String, Object> m = Fields.of("via", new ArrayList<>(via), "ticks_before", removalTick - latest.tick);
		if (named != null)
		{
			if (named.casterSelf)
			{
				m.put("caster_self", true);
			}
			else
			{
				m.put("caster", named.caster);
				m.put("caster_dx", named.casterX - pileX);
				m.put("caster_dy", named.casterY - pileY);
				m.put("caster_dist", tileDistance(named.casterX, named.casterY, pileX, pileY));
			}
		}
		return m;
	}

	public static int tileDistance(int ax, int ay, int bx, int by)
	{
		return Math.max(Math.abs(ax - bx), Math.abs(ay - by));
	}

	public static List<Map<String, Object>> candidatesAt(List<Observed> players,
		int pileX, int pileY, int pilePlane)
	{
		List<Map<String, Object>> out = new ArrayList<>();
		if (players == null)
		{
			return out;
		}
		List<Observed> inRange = new ArrayList<>();
		for (Observed p : players)
		{
			if (p == null || p.rsn == null || p.rsn.isEmpty() || p.plane != pilePlane)
			{
				continue;
			}
			int d = tileDistance(p.x, p.y, pileX, pileY);
			if (d <= CANDIDATE_RANGE_TILES
				|| (d <= TELEGRAB_RANGE_TILES && p.animation == TELEGRAB_CAST_ANIMATION))
			{
				inRange.add(p);
			}
		}
		Collections.sort(inRange, (a, b) ->
		{
			int c = Integer.compare(capRank(a, pileX, pileY), capRank(b, pileX, pileY));
			if (c == 0)
			{
				c = Integer.compare(tileDistance(a.x, a.y, pileX, pileY), tileDistance(b.x, b.y, pileX, pileY));
			}
			return c != 0 ? c : a.rsn.compareTo(b.rsn);
		});
		for (Observed p : inRange)
		{
			if (out.size() >= CANDIDATE_CAP)
			{
				break;
			}
			out.add(Fields.of("rsn", p.rsn, "dx", p.x - pileX, "dy", p.y - pileY,
				"dist", tileDistance(p.x, p.y, pileX, pileY), "cb", p.combatLevel, "anim", p.animation));
		}
		return out;
	}

	private static int capRank(Observed p, int pileX, int pileY)
	{
		if (tileDistance(p.x, p.y, pileX, pileY) == 0)
		{
			return 0;
		}
		return p.animation == TELEGRAB_CAST_ANIMATION ? 1 : 2;
	}

	public static String resolveCounterparty(List<Map<String, Object>> candidates)
	{
		if (candidates == null || candidates.isEmpty())
		{
			return null;
		}
		String only = null;
		for (Map<String, Object> c : candidates)
		{
			Object d = c.get("dist");
			if (!(d instanceof Number) || ((Number) d).intValue() != 0)
			{
				continue;
			}
			if (only != null)
			{
				return null;
			}
			Object rsn = c.get("rsn");
			if (!(rsn instanceof String) || ((String) rsn).isEmpty())
			{
				return null;
			}
			only = (String) rsn;
		}
		return only;
	}

	public static String statusFor(List<Map<String, Object>> candidates, String resolved)
	{
		if (resolved != null)
		{
			return STATUS_RESOLVED;
		}
		if (candidates != null)
		{
			for (Map<String, Object> c : candidates)
			{
				Object d = c.get("dist");
				if (d instanceof Number && ((Number) d).intValue() == 0)
				{
					return STATUS_AMBIGUOUS;
				}
			}
		}
		return STATUS_UNKNOWN;
	}
}
