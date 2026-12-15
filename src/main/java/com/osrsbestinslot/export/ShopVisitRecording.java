package com.osrsbestinslot.export;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;

public class ShopVisitRecording
{
	public static final long START_MILLIS = 2_000L;
	public static final long PRE_ROLL_MILLIS = 2_000L;
	public static final long POST_ROLL_MILLIS = 3_000L;
	public static final long BASELINE_PERIOD_MILLIS = 1_000L;
	public static final long CORE_BEFORE_MILLIS = 500L;
	public static final long CORE_AFTER_MILLIS = 1_200L;

	static final int BASELINE = -1;
	static final int START = 0;

	@AllArgsConstructor
	private static final class Frame
	{
		final byte[] jpeg;
		final long at;
		final int group;
	}

	@AllArgsConstructor
	public static final class Snapshot
	{
		public final List<byte[]> frames;
		public final List<Long> capturedAtMillis;
	}

	private final int maxFrames;
	private final long maxBytes;
	private final int maxFrameBytes;

	private final List<Frame> kept = new ArrayList<>();
	private final Deque<Frame> preRoll = new ArrayDeque<>();
	final List<Long> anchors = new ArrayList<>();
	long keptBytes;
	private long lastBaselineMillis = Long.MIN_VALUE;

	public ShopVisitRecording(int maxFrames, long maxBytes, int maxFrameBytes)
	{
		if (maxFrames < 1 || maxBytes < 1 || maxFrameBytes < 1)
		{
			throw new IllegalArgumentException("budget must be positive");
		}
		this.maxFrames = maxFrames;
		this.maxBytes = maxBytes;
		this.maxFrameBytes = maxFrameBytes;
	}

	public synchronized void offer(byte[] jpeg, long atMillis)
	{
		if (jpeg == null || jpeg.length == 0 || jpeg.length > maxFrameBytes)
		{
			return;
		}
		if (anchors.isEmpty())
		{
			anchors.add(atMillis);
		}
		expirePreRoll(atMillis);
		int latest = anchors.size() - 1;
		long latestAt = anchors.get(latest);
		int group;
		if (latest > START && atMillis >= latestAt - PRE_ROLL_MILLIS && atMillis <= latestAt + POST_ROLL_MILLIS)
		{
			group = latest;
		}
		else if (atMillis - anchors.get(START) < START_MILLIS)
		{
			group = START;
		}
		else if (lastBaselineMillis == Long.MIN_VALUE || atMillis - lastBaselineMillis >= BASELINE_PERIOD_MILLIS)
		{
			group = BASELINE;
			lastBaselineMillis = atMillis;
		}
		else
		{
			preRoll.addLast(new Frame(jpeg, atMillis, BASELINE));
			return;
		}
		keep(new Frame(jpeg, atMillis, group));
	}

	public synchronized void onMoment(long atMillis)
	{
		if (anchors.isEmpty())
		{
			anchors.add(atMillis);
		}
		anchors.add(atMillis);
		int group = anchors.size() - 1;
		expirePreRoll(atMillis);
		List<Frame> held = new ArrayList<>(preRoll);
		preRoll.clear();
		for (Frame f : held)
		{
			if (f.at >= atMillis - PRE_ROLL_MILLIS)
			{
				keep(new Frame(f.jpeg, f.at, group));
			}
		}
	}

	public synchronized Snapshot snapshot()
	{
		List<Frame> sorted = new ArrayList<>(kept);
		sorted.sort((a, b) -> Long.compare(a.at, b.at));
		List<byte[]> frames = new ArrayList<>(sorted.size());
		List<Long> times = new ArrayList<>(sorted.size());
		for (Frame f : sorted)
		{
			frames.add(f.jpeg);
			times.add(f.at);
		}
		return new Snapshot(frames, times);
	}

	public synchronized int size()
	{
		return kept.size();
	}

	public synchronized int preRollSize()
	{
		return preRoll.size();
	}

	public synchronized void clear()
	{
		kept.clear();
		preRoll.clear();
		anchors.clear();
		keptBytes = 0;
		lastBaselineMillis = Long.MIN_VALUE;
	}

	private void expirePreRoll(long nowMillis)
	{
		while (!preRoll.isEmpty() && nowMillis - preRoll.peekFirst().at > PRE_ROLL_MILLIS)
		{
			preRoll.pollFirst();
		}
	}

	private void keep(Frame f)
	{
		kept.add(f);
		keptBytes += f.jpeg.length;
		while (!kept.isEmpty() && (kept.size() > maxFrames || keptBytes > maxBytes))
		{
			Frame victim = kept.remove(victimIndex());
			keptBytes -= victim.jpeg.length;
		}
	}

	private int victimIndex()
	{
		Map<Integer, Integer> counts = new HashMap<>();
		for (Frame f : kept)
		{
			counts.merge(f.group, 1, Integer::sum);
		}
		int group = BASELINE;
		int best = -1;
		for (Map.Entry<Integer, Integer> e : counts.entrySet())
		{
			int g = e.getKey();
			int n = e.getValue();
			if (n > best || (n == best && group != BASELINE && (g == BASELINE || g < group)))
			{
				best = n;
				group = g;
			}
		}
		if (group != BASELINE)
		{
			long anchor = anchors.get(group);
			int far = -1;
			long farDist = -1;
			for (int i = 0; i < kept.size(); i++)
			{
				Frame f = kept.get(i);
				if (f.group != group)
				{
					continue;
				}
				long dist = f.at < anchor ? 2 * (anchor - f.at) : f.at - anchor;
				boolean inCore = f.at >= anchor - CORE_BEFORE_MILLIS && f.at <= anchor + CORE_AFTER_MILLIS;
				if (!inCore && dist > farDist)
				{
					farDist = dist;
					far = i;
				}
			}
			if (far >= 0)
			{
				return far;
			}
		}
		return densestIndex(group);
	}

	private int densestIndex(int group)
	{
		int prev = -1;
		int pick = -1;
		long pickGap = Long.MAX_VALUE;
		List<Integer> idx = new ArrayList<>();
		for (int i = 0; i < kept.size(); i++)
		{
			if (kept.get(i).group == group)
			{
				idx.add(i);
			}
		}
		idx.sort((a, b) -> Long.compare(kept.get(a).at, kept.get(b).at));
		for (int i : idx)
		{
			if (prev >= 0)
			{
				long gap = kept.get(i).at - kept.get(prev).at;
				if (gap < pickGap)
				{
					pickGap = gap;
					pick = i;
				}
			}
			prev = i;
		}
		return pick >= 0 ? pick : idx.get(0);
	}
}
