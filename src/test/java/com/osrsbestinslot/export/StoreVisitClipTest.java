package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.inject;

import java.lang.reflect.Field;
import java.util.List;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class StoreVisitClipTest
{
	private static int momentCount(ShopVisitRecording v)
	{
		return Math.max(0, v.anchors.size() - 1);
	}

	private static final int FRAME_BYTES = 30 * 1024;
	private static final long FRAME_MS = 1000L / ShopRecorder.CLIP_FPS;

	private static ShopVisitRecording visit()
	{
		return new ShopVisitRecording(ShopRecorder.MAX_CLIP_FRAMES,
			ShopRecorder.MAX_CLIP_BURST_BYTES, ShopRecorder.MAX_CLIP_FRAME_BYTES);
	}

	private static ShopVisitRecording.Snapshot run(ShopVisitRecording v, long closeMs, long... sales)
	{
		int next = 0;
		for (long t = 0; t <= closeMs; t += FRAME_MS)
		{
			while (next < sales.length && sales[next] <= t)
			{
				v.onMoment(sales[next]);
				next++;
			}
			v.offer(new byte[FRAME_BYTES], t);
		}
		return v.snapshot();
	}

	private static int framesBetween(ShopVisitRecording.Snapshot s, long from, long to)
	{
		int n = 0;
		for (long t : s.capturedAtMillis)
		{
			if (t >= from && t <= to)
			{
				n++;
			}
		}
		return n;
	}

	private static void assertWithinBudget(ShopVisitRecording v, ShopVisitRecording.Snapshot s)
	{
		assertTrue("frame budget exceeded: " + s.frames.size(),
			s.frames.size() <= ShopRecorder.MAX_CLIP_FRAMES);
		long bytes = 0;
		for (byte[] f : s.frames)
		{
			bytes += f.length;
		}
		assertTrue("byte budget exceeded: " + bytes, bytes <= ShopRecorder.MAX_CLIP_BURST_BYTES);
		assertEquals("byteSize must match the snapshot", bytes, v.keptBytes);
		for (int i = 1; i < s.capturedAtMillis.size(); i++)
		{
			assertTrue("frames must be in capture order",
				s.capturedAtMillis.get(i - 1) <= s.capturedAtMillis.get(i));
		}
	}

	private static void assertSaleVisible(ShopVisitRecording.Snapshot s, long sale, int minAfter)
	{
		int after = framesBetween(s, sale, sale + ShopVisitRecording.CORE_AFTER_MILLIS);
		assertTrue("sale at " + sale + "ms has only " + after + " frames in the 1.2s after the click",
			after >= minAfter);
		if (sale > 0)
		{
			assertTrue("sale at " + sale + "ms has no frame in the 0.5s before the click",
				framesBetween(s, sale - ShopVisitRecording.CORE_BEFORE_MILLIS, sale - 1) >= 1);
		}
	}

	@Test
	public void everySaleOfALongVisitIsInTheUpload()
	{
		ShopVisitRecording v = visit();
		long[] sales = {0L, 60_000L, 110_000L};
		ShopVisitRecording.Snapshot s = run(v, 125_000L, sales);

		assertWithinBudget(v, s);
		for (long sale : sales)
		{
			assertSaleVisible(s, sale, 18);
		}
		assertTrue("the middle of the visit must have baseline frames",
			framesBetween(s, 20_000L, 50_000L) >= 10);
		assertTrue("the visit start must be in the clip", s.capturedAtMillis.get(0) <= 1_000L);
		assertTrue("the clip must not be just the last 12 seconds",
			s.capturedAtMillis.get(0) < 125_000L - 12_000L);
	}

	@Test
	public void aTwoMinuteIdleVisitStaysWithinBudget()
	{
		ShopVisitRecording v = visit();
		ShopVisitRecording.Snapshot s = run(v, 120_000L);

		assertWithinBudget(v, s);
		assertEquals("no moments were marked", 0, momentCount(v));
		assertTrue("idle visit should be about 180 frames, got " + s.frames.size(),
			s.frames.size() >= 170 && s.frames.size() <= 185);
		assertTrue("the pre-roll held for lookbehind stays bounded to 2s at 30fps",
			v.preRollSize() <= 61);
	}

	@Test
	public void twentySpacedSalesStayInsideTheCapAndAllAreShown()
	{
		ShopVisitRecording v = visit();
		long[] sales = new long[20];
		for (int i = 0; i < 20; i++)
		{
			sales[i] = 5_000L + i * 7_000L;
		}
		ShopVisitRecording.Snapshot s = run(v, 150_000L, sales);

		assertWithinBudget(v, s);
		assertEquals("the frame cap must be reached, not exceeded",
			ShopRecorder.MAX_CLIP_FRAMES, s.frames.size());
		for (long sale : sales)
		{
			assertSaleVisible(s, sale, 3);
		}
	}

	@Test
	public void twentyRapidSalesAreAllShown()
	{
		ShopVisitRecording v = visit();
		long[] sales = new long[20];
		for (int i = 0; i < 20; i++)
		{
			sales[i] = 10_000L + i * 1_000L;
		}
		ShopVisitRecording.Snapshot s = run(v, 90_000L, sales);

		assertWithinBudget(v, s);
		for (long sale : sales)
		{
			assertSaleVisible(s, sale, 3);
		}
		assertTrue("the visit start survives many sales", s.capturedAtMillis.get(0) <= 2_000L);
	}

	@Test
	public void aFullVisitAt44KbPerFrameKeepsAll360Frames()
	{
		ShopVisitRecording v = visit();
		long[] sales = {2_000L, 5_000L, 8_000L, 11_000L};
		int next = 0;
		int offered = 0;
		for (long t = 0; offered < ShopRecorder.MAX_CLIP_FRAMES; t += FRAME_MS)
		{
			while (next < sales.length && sales[next] <= t)
			{
				v.onMoment(sales[next++]);
			}
			v.offer(new byte[44_000], t);
			offered++;
		}
		ShopVisitRecording.Snapshot s = v.snapshot();
		assertEquals("every frame of a 360-frame visit at 44 KB is kept", 360, s.frames.size());
		assertWithinBudget(v, s);
		assertEquals(360, ShopRecorder.selectShopRecordingFrameIndexes(s.frames, ShopRecorder.MAX_CLIP_FRAMES,
			ShopRecorder.MAX_CLIP_FRAME_BYTES, ShopRecorder.MAX_CLIP_BURST_BYTES).size());
		assertEquals("the retry budget is two visits (32 MiB)", 32L * 1024 * 1024, ShopRecorder.CLIP_RETRY_BYTE_BUDGET);
	}

	@Test
	public void theByteCapIsRespectedWithLargeFrames()
	{
		ShopVisitRecording v = new ShopVisitRecording(ShopRecorder.MAX_CLIP_FRAMES,
			ShopRecorder.MAX_CLIP_BURST_BYTES, ShopRecorder.MAX_CLIP_FRAME_BYTES);
		long[] sales = {3_000L, 40_000L, 80_000L};
		int next = 0;
		for (long t = 0; t <= 100_000L; t += FRAME_MS)
		{
			while (next < sales.length && sales[next] <= t)
			{
				v.onMoment(sales[next++]);
			}
			v.offer(new byte[100_000], t);
		}
		ShopVisitRecording.Snapshot s = v.snapshot();
		assertTrue("16 MiB cap", v.keptBytes <= ShopRecorder.MAX_CLIP_BURST_BYTES);
		assertTrue("bytes cap bound the frame count", s.frames.size() <= 167);
		for (long sale : sales)
		{
			assertSaleVisible(s, sale, 3);
		}
	}

	@Test
	public void emptyAndOversizedFramesAreIgnored()
	{
		ShopVisitRecording v = visit();
		v.offer(null, 0L);
		v.offer(new byte[0], 10L);
		v.offer(new byte[ShopRecorder.MAX_CLIP_FRAME_BYTES + 1], 20L);
		assertEquals(0, v.size());
		v.offer(new byte[10], 30L);
		assertEquals(1, v.size());
	}

	@Test
	public void aSellClickMarksAMomentOnTheVisitClip() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", new AccountConnectConfig() { });
		inject(plugin, "client", org.mockito.Mockito.mock(net.runelite.api.Client.class));
		ShopVisitRecording v = visit();
		plugin.clips.clipVisit = v;
		plugin.clips.clipCapturing = true;
		plugin.store.shopOpen = true;

		net.runelite.api.events.MenuOptionClicked sell =
			org.mockito.Mockito.mock(net.runelite.api.events.MenuOptionClicked.class);
		org.mockito.Mockito.when(sell.getMenuOption()).thenReturn("Sell 1");
		org.mockito.Mockito.when(sell.getItemId()).thenReturn(1511);
		plugin.onMenuOptionClicked(sell);

		assertEquals("the sell click must mark one moment", 1, momentCount(v));
		assertTrue("and still flag the visit for upload", plugin.clips.storeTxThisVisit);

		plugin.clips.clipCapturing = false;
		plugin.onMenuOptionClicked(sell);
		assertEquals(1, momentCount(v));
	}

	@Test
	public void chunksAreStampedWithTheirFirstFramesRealCaptureTime()
	{
		ShopVisitRecording v = visit();
		ShopVisitRecording.Snapshot s = run(v, 125_000L, 0L, 60_000L, 110_000L);
		List<Integer> idx = ShopRecorder.selectShopRecordingFrameIndexes(s.frames,
			ShopRecorder.MAX_CLIP_FRAMES, ShopRecorder.MAX_CLIP_FRAME_BYTES,
			ShopRecorder.MAX_CLIP_BURST_BYTES);
		assertEquals("the visit clip is already inside the budget, so nothing is trimmed",
			s.frames.size(), idx.size());
		int chunks = (idx.size() + ShopRecorder.CLIP_CHUNK_FRAMES - 1) / ShopRecorder.CLIP_CHUNK_FRAMES;
		assertTrue("a full visit is still at most 9 chunks of 40", chunks <= 9);
		long prev = -1;
		for (int off = 0; off < idx.size(); off += ShopRecorder.CLIP_CHUNK_FRAMES)
		{
			long atSec = s.capturedAtMillis.get(idx.get(off)) / 1000L;
			assertTrue("chunk captured_at seconds must strictly increase", atSec > prev);
			prev = atSec;
		}
	}
}
