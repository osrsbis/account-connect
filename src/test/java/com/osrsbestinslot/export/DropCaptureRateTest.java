package com.osrsbestinslot.export;

import java.util.List;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DropCaptureRateTest
{
	private static long baselineBytesPerSecond(int baselineFps, int bytesPerFrame)
	{
		return (long) baselineFps * bytesPerFrame;
	}

	private static final long T0 = 1_000_000L;
	private static final long STEP = 1000L / DropCaptureRate.SAMPLE_FPS;
	private static final long MEASURED_FRAME_BYTES = 39_073L;

	private static byte[] frame(int n)
	{
		return new byte[]{(byte) 0xff, (byte) 0xd8, (byte) n};
	}

	@Test
	public void theBaselineKeepsSixFramesPerSecond()
	{
		DropCaptureRate r = new DropCaptureRate();
		for (int i = 0; i < DropCaptureRate.SAMPLE_FPS; i++)
		{
			r.offer(frame(i), T0 + i * STEP);
		}
		assertEquals("6 of every 30 sampled frames", 6, r.keptBaseline());
	}

	@Test
	public void theBaselineCadenceIsSteadyNotBursty()
	{
		DropCaptureRate r = new DropCaptureRate();
		long last = -1;
		long worstGap = 0;
		for (int i = 0; i < DropCaptureRate.SAMPLE_FPS * 4; i++)
		{
			long now = T0 + i * STEP;
			if (r.offer(frame(i), now) == DropCaptureRate.Decision.KEEP)
			{
				if (last >= 0)
				{
					worstGap = Math.max(worstGap, now - last);
				}
				last = now;
			}
		}
		assertTrue("longest baseline gap was " + worstGap + "ms, expected <= 167ms", worstGap <= 167);
	}

	@Test
	public void anEventKeepsEveryFrameForTwoSeconds()
	{
		DropCaptureRate r = new DropCaptureRate();
		r.onEvent(DropCaptureRate.Event.PILE_REMOVED, T0);
		int kept = 0;
		for (int i = 0; i < 60; i++)
		{
			if (r.offer(frame(i), T0 + i * STEP) == DropCaptureRate.Decision.KEEP)
			{
				kept++;
			}
		}
		assertEquals("every frame in the post-roll", 60, kept);
	}

	@Test
	public void theBurstEndsAndTheBaselineResumes()
	{
		DropCaptureRate r = new DropCaptureRate();
		r.onEvent(DropCaptureRate.Event.DROP_ACTION, T0);
		assertTrue(r.bursting(T0 + 1_999));
		assertFalse("2s is the end of the post-roll", r.bursting(T0 + 2_000));

		int kept = 0;
		for (int i = 0; i < DropCaptureRate.SAMPLE_FPS; i++)
		{
			if (r.offer(frame(i), T0 + 3_000 + i * STEP) == DropCaptureRate.Decision.KEEP)
			{
				kept++;
			}
		}
		assertEquals("back to the baseline", 6, kept);
	}

	@Test
	public void theTwoSecondsBeforeAnEventAreRecoveredFromThePreRoll()
	{
		DropCaptureRate r = new DropCaptureRate();
		for (int i = 0; i < 60; i++)
		{
			r.offer(frame(i), T0 + i * STEP);
		}
		long eventAt = T0 + 60 * STEP;
		r.onEvent(DropCaptureRate.Event.PILE_REMOVED, eventAt);
		List<byte[]> pre = r.claimPreRoll(eventAt);
		int held = 60 - 2 * DropCaptureRate.BASELINE_FPS;
		assertEquals("every frame the baseline skipped in the last 2s is recovered",
			held, pre.size());
		assertEquals("and nothing was genuinely discarded", 0, r.discarded());
	}

	@Test
	public void thePreRollForgetsAnythingOlderThanItsWindow()
	{
		DropCaptureRate r = new DropCaptureRate();
		for (int i = 0; i < DropCaptureRate.SAMPLE_FPS * 10; i++)
		{
			r.offer(frame(i), T0 + i * STEP);
		}
		assertTrue("pre-roll held " + r.preRollSize() + " frames, expected under 2s worth",
			r.preRollSize() <= 60);
		assertTrue("and the old ones really were discarded", r.discarded() > 0);
	}

	@Test
	public void claimingAnEmptyPreRollIsSafe()
	{
		DropCaptureRate r = new DropCaptureRate();
		r.onEvent(DropCaptureRate.Event.DROP_ACTION, T0);
		assertTrue(r.claimPreRoll(T0).isEmpty());
	}

	@Test
	public void rapidDropsExtendOneBurstRatherThanStackingFour()
	{
		DropCaptureRate r = new DropCaptureRate();
		for (int i = 0; i < 4; i++)
		{
			r.onEvent(DropCaptureRate.Event.DROP_ACTION, T0 + i * 1_000L);
		}
		assertEquals("one continuous burst", 1, r.bursts());
		assertTrue("still bursting 2s after the LAST drop", r.bursting(T0 + 3_000 + 1_999));
		assertFalse(r.bursting(T0 + 3_000 + 2_000));
	}

	@Test
	public void twoWidelySeparatedEventsAreTwoBursts()
	{
		DropCaptureRate r = new DropCaptureRate();
		r.onEvent(DropCaptureRate.Event.DROP_ACTION, T0);
		r.onEvent(DropCaptureRate.Event.PILE_REMOVED, T0 + 60_000);
		assertEquals(2, r.bursts());
	}

	@Test
	public void aTwoHundredSecondSessionHasNoMissingTime()
	{
		DropCaptureRate r = new DropCaptureRate();
		final long sessionMillis = 197_000L + DropSessionRecorder.TAIL_MILLIS;
		final int samples = (int) (sessionMillis / STEP);

		final long[] events = {0L, 3_000L, 196_000L, 197_000L};
		int nextEvent = 0;

		long last = -1;
		long worstGap = 0;
		int kept = 0;
		for (int i = 0; i < samples; i++)
		{
			long now = T0 + i * STEP;
			if (nextEvent < events.length && now >= T0 + events[nextEvent])
			{
				r.onEvent(DropCaptureRate.Event.PILE_REMOVED, now);
				kept += r.claimPreRoll(now).size();
				nextEvent++;
			}
			if (r.offer(frame(i), now) == DropCaptureRate.Decision.KEEP)
			{
				if (last >= 0)
				{
					worstGap = Math.max(worstGap, now - last);
				}
				last = now;
				kept++;
			}
		}
		assertEquals("all four moments fired", events.length, nextEvent);
		assertTrue("worst gap in coverage was " + worstGap + "ms; a baseline period is 167ms",
			worstGap <= 200);
		assertTrue("coverage runs to the end of the tail, last frame at "
			+ (last - T0) + "ms of " + sessionMillis, last >= T0 + sessionMillis - 200);

		long bytes = (long) kept * MEASURED_FRAME_BYTES;
		assertTrue("197s of footage is " + (bytes / 1_000_000) + "MB uploaded", bytes > 0);
	}

	@Test
	public void theOldEightFpsBaselineCostsMoreForTheSameSession()
	{
		long six = sessionBytesAtBaseline(DropCaptureRate.BASELINE_FPS);
		long eight = sessionBytesAtBaseline(8);
		assertTrue("6fps is " + (six / 1_000_000) + "MB and 8fps is " + (eight / 1_000_000)
			+ "MB for the same 197-second session", eight > six);
		assertEquals("and the configured rate is the cheaper one", 6, DropCaptureRate.BASELINE_FPS);
	}

	@Test
	public void aFlatThirtyFpsCostsSeveralTimesTheAdaptiveRate()
	{
		long adaptive = sessionBytesAtBaseline(DropCaptureRate.BASELINE_FPS);
		long flat = ((197_000L + DropSessionRecorder.TAIL_MILLIS) / STEP) * MEASURED_FRAME_BYTES;
		assertTrue("flat 30fps is " + (flat / 1_000_000) + "MB against the adaptive "
			+ (adaptive / 1_000_000) + "MB", flat > adaptive * 3);
	}

	@Test
	public void theRetryBufferAbsorbsMinutesOfTotalUploadOutage()
	{
		long perSecond = baselineBytesPerSecond(
			DropCaptureRate.BASELINE_FPS, (int) MEASURED_FRAME_BYTES);
		long outageSeconds = DropFrameSegmenter.UNACKED_BYTE_BUDGET / perSecond;
		assertTrue("a total upload outage of " + outageSeconds + "s is absorbed; expected over 120",
			outageSeconds > 120);
	}

	@Test
	public void theBaselineSizingIsCheckedNotAsserted()
	{
		long perSecond = baselineBytesPerSecond(DropCaptureRate.BASELINE_FPS, 40_000);
		assertEquals(240_000L, perSecond);
	}

	private static long sessionBytesAtBaseline(int baselineFps)
	{
		DropCaptureRate r = new DropCaptureRate(baselineFps, DropCaptureRate.PRE_ROLL_MILLIS,
			DropCaptureRate.POST_ROLL_MILLIS);
		final long sessionMillis = 197_000L + DropSessionRecorder.TAIL_MILLIS;
		final int samples = (int) (sessionMillis / STEP);
		final long[] events = {0L, 3_000L, 196_000L, 197_000L};
		int nextEvent = 0;
		int kept = 0;
		for (int i = 0; i < samples; i++)
		{
			long now = T0 + i * STEP;
			if (nextEvent < events.length && now >= T0 + events[nextEvent])
			{
				r.onEvent(DropCaptureRate.Event.PILE_REMOVED, now);
				kept += r.claimPreRoll(now).size();
				nextEvent++;
			}
			if (r.offer(frame(i), now) == DropCaptureRate.Decision.KEEP)
			{
				kept++;
			}
		}
		return (long) kept * MEASURED_FRAME_BYTES;
	}

	@Test
	public void theConfiguredRatesAreTheOnesTheOperatorChose()
	{
		assertEquals(6, DropCaptureRate.BASELINE_FPS);
		assertEquals(30, DropCaptureRate.SAMPLE_FPS);
		assertEquals(2_000L, DropCaptureRate.PRE_ROLL_MILLIS);
		assertEquals(2_000L, DropCaptureRate.POST_ROLL_MILLIS);
	}

	@Test
	public void anInvalidBaselineIsRefusedRatherThanClamped()
	{
		for (int bad : new int[]{0, -1, 31})
		{
			try
			{
				new DropCaptureRate(bad, 2_000L, 2_000L);
				org.junit.Assert.fail("baseline " + bad + " must be refused");
			}
			catch (IllegalArgumentException expected)
			{
			}
		}
	}
}
