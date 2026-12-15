package com.osrsbestinslot.export;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

public class DropFrameSegmenter
{
	public static final int SEGMENT_FRAMES = 40;

	public static final int MAX_FRAME_BYTES = 1_000_000;

	public static final long UNACKED_BYTE_BUDGET = 72_000_000L;

	private final int segmentFrames;
	private final int maxFrameBytes;
	private final long unackedByteBudget;

	final List<byte[]> current = new ArrayList<>();
	private int currentBytes;
	private int nextSegmentIndex;
	private long sessionBytes;
	private int acceptedFrames;
	private int rejectedFrames;
	private boolean truncated;
	private final Map<Integer, Integer> outstanding = new LinkedHashMap<>();
	private long outstandingBytes;
	private long peakHeldBytes;
	private long currentFirstFrameMillis;
	private boolean discarded;

	public DropFrameSegmenter()
	{
		this(SEGMENT_FRAMES, MAX_FRAME_BYTES, UNACKED_BYTE_BUDGET);
	}

	public DropFrameSegmenter(int segmentFrames, int maxFrameBytes, long unackedByteBudget)
	{
		if (segmentFrames < 1)
		{
			throw new IllegalArgumentException("segmentFrames must be >= 1");
		}
		this.segmentFrames = segmentFrames;
		this.maxFrameBytes = maxFrameBytes;
		this.unackedByteBudget = unackedByteBudget;
	}

	public static final class Segment
	{
		public final int index;
		public final long firstFrameMillis;
		public final List<byte[]> frames;
		public final int bytes;

		Segment(int index, long firstFrameMillis, List<byte[]> frames, int bytes)
		{
			this.index = index;
			this.firstFrameMillis = firstFrameMillis;
			this.frames = Collections.unmodifiableList(frames);
			this.bytes = bytes;
		}

		public int frameCount()
		{
			return frames.size();
		}
	}

	public synchronized Segment add(byte[] frame, long nowMillis)
	{
		if (discarded)
		{
			rejectedFrames++;
			return null;
		}
		if (frame == null || frame.length == 0 || frame.length > maxFrameBytes)
		{
			rejectedFrames++;
			return null;
		}
		if (heldBytes() + frame.length > unackedByteBudget)
		{
			truncated = true;
			rejectedFrames++;
			return null;
		}
		if (current.isEmpty())
		{
			currentFirstFrameMillis = nowMillis;
		}
		current.add(frame);
		currentBytes += frame.length;
		sessionBytes += frame.length;
		acceptedFrames++;
		peakHeldBytes = Math.max(peakHeldBytes, heldBytes());
		if (current.size() >= segmentFrames)
		{
			return takeSegment();
		}
		return null;
	}

	public synchronized Segment flushRemainder()
	{
		if (discarded || current.isEmpty())
		{
			return null;
		}
		return takeSegment();
	}

	private Segment takeSegment()
	{
		Segment seg = new Segment(nextSegmentIndex++, currentFirstFrameMillis,
			new ArrayList<>(current), currentBytes);
		outstanding.put(seg.index, seg.bytes);
		outstandingBytes += seg.bytes;
		current.clear();
		currentBytes = 0;
		currentFirstFrameMillis = 0L;
		return seg;
	}

	public synchronized void segmentAcknowledged(int index)
	{
		settle(index);
	}

	public synchronized void segmentAbandoned(int index)
	{
		settle(index);
	}

	private void settle(int index)
	{
		Integer bytes = outstanding.remove(index);
		if (bytes != null)
		{
			outstandingBytes -= bytes;
		}
	}

	public synchronized long heldBytes()
	{
		return outstandingBytes + currentBytes;
	}

	public synchronized int unsettledSegments()
	{
		return outstanding.size();
	}

	public synchronized long peakHeldBytes()
	{
		return peakHeldBytes;
	}

	public synchronized int segmentCount()
	{
		return nextSegmentIndex;
	}

	public synchronized int acceptedFrames()
	{
		return acceptedFrames;
	}

	public synchronized int rejectedFrames()
	{
		return rejectedFrames;
	}

	public synchronized long sessionBytes()
	{
		return sessionBytes;
	}

	public synchronized boolean truncated()
	{
		return truncated;
	}

	public synchronized void clear()
	{
		current.clear();
		currentBytes = 0;
		currentFirstFrameMillis = 0L;
	}

	public synchronized void discardAll()
	{
		discarded = true;
		current.clear();
		currentBytes = 0;
		currentFirstFrameMillis = 0L;
		outstanding.clear();
		outstandingBytes = 0L;
	}
}
