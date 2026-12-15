package com.osrsbestinslot.export;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

public class DropCaptureRate
{
	public static final int SAMPLE_FPS = 30;

	public static final int BASELINE_FPS = 6;

	public static final long PRE_ROLL_MILLIS = 2_000L;

	public static final long POST_ROLL_MILLIS = 2_000L;

	public enum Decision
	{
		KEEP,
		HOLD,
	}

	public enum Event
	{
		DROP_ACTION,
		PILE_SPAWN,
		PILE_REMOVED,
		TAIL_DROP
	}

	private final int baselineFps;
	private final long preRollMillis;
	private final long postRollMillis;

	private final Deque<long[]> preRollTimes = new ArrayDeque<>();
	private final Deque<byte[]> preRollFrames = new ArrayDeque<>();

	private long burstUntilMillis;
	private int sampleCounter;
	private int keptBaseline;
	private int keptBurst;
	private int dropped;
	private int bursts;

	public DropCaptureRate()
	{
		this(BASELINE_FPS, PRE_ROLL_MILLIS, POST_ROLL_MILLIS);
	}

	public DropCaptureRate(int baselineFps, long preRollMillis, long postRollMillis)
	{
		if (baselineFps < 1 || baselineFps > SAMPLE_FPS)
		{
			throw new IllegalArgumentException("baselineFps must be 1.." + SAMPLE_FPS);
		}
		this.baselineFps = baselineFps;
		this.preRollMillis = preRollMillis;
		this.postRollMillis = postRollMillis;
	}

	public void onEvent(Event event, long nowMillis)
	{
		long until = nowMillis + postRollMillis;
		if (until > burstUntilMillis)
		{
			if (burstUntilMillis <= nowMillis)
			{
				bursts++;
			}
			burstUntilMillis = until;
		}
	}

	public boolean bursting(long nowMillis)
	{
		return nowMillis < burstUntilMillis;
	}

	public Decision offer(byte[] frame, long nowMillis)
	{
		expirePreRoll(nowMillis);
		if (bursting(nowMillis))
		{
			keptBurst++;
			return Decision.KEEP;
		}
		boolean keep = (sampleCounter * baselineFps) / SAMPLE_FPS
			!= ((sampleCounter + 1) * baselineFps) / SAMPLE_FPS;
		sampleCounter++;
		if (sampleCounter >= SAMPLE_FPS)
		{
			sampleCounter = 0;
		}
		if (keep)
		{
			keptBaseline++;
			return Decision.KEEP;
		}
		if (frame != null && frame.length > 0)
		{
			preRollFrames.addLast(frame);
			preRollTimes.addLast(new long[]{nowMillis});
		}
		dropped++;
		return Decision.HOLD;
	}

	public List<byte[]> claimPreRoll(long nowMillis)
	{
		expirePreRoll(nowMillis);
		List<byte[]> out = new ArrayList<>(preRollFrames);
		preRollFrames.clear();
		preRollTimes.clear();
		keptBurst += out.size();
		dropped -= out.size();
		return out;
	}

	private void expirePreRoll(long nowMillis)
	{
		while (!preRollTimes.isEmpty() && nowMillis - preRollTimes.peekFirst()[0] > preRollMillis)
		{
			preRollTimes.pollFirst();
			preRollFrames.pollFirst();
		}
	}

	public int preRollSize()
	{
		return preRollFrames.size();
	}

	public int keptBaseline()
	{
		return keptBaseline;
	}

	public int keptBurst()
	{
		return keptBurst;
	}

	public int discarded()
	{
		return dropped;
	}

	public int bursts()
	{
		return bursts;
	}

	public void clear()
	{
		preRollFrames.clear();
		preRollTimes.clear();
		burstUntilMillis = 0L;
	}
}
