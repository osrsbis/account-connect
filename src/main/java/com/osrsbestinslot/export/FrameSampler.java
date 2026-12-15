package com.osrsbestinslot.export;

import java.awt.image.BufferedImage;

abstract class FrameSampler
{
	volatile boolean pending;
	private volatile long nextSampleAt;
	final Runnable tick = this::onFrame;

	abstract AccountConnectPlugin plugin();

	abstract boolean capturing();

	abstract void frame(byte[] jpeg, long sampledAtMillis);

	void start()
	{
		nextSampleAt = 0L;
		pending = false;
		if (plugin().drawManager != null)
		{
			plugin().drawManager.registerEveryFrameListener(tick);
		}
	}

	void stop()
	{
		if (plugin().drawManager != null)
		{
			plugin().drawManager.unregisterEveryFrameListener(tick);
		}
		pending = false;
	}

	boolean due(long nowNanos)
	{
		if (nowNanos < nextSampleAt)
		{
			return false;
		}
		final long period = 1_000_000_000L / ShopRecorder.CLIP_FPS;
		if (nextSampleAt == 0L || nowNanos - nextSampleAt >= period)
		{
			nextSampleAt = nowNanos + period;
		}
		else
		{
			nextSampleAt += period;
		}
		return true;
	}

	void onFrame()
	{
		if (!capturing() || pending)
		{
			return;
		}
		if (!due(System.nanoTime()))
		{
			return;
		}
		pending = true;
		final long sampledAt = System.currentTimeMillis();
		plugin().drawManager.requestNextFrameListener(img ->
		{
			final BufferedImage scaled = ShopRecorder.downscaleRgb(ShopRecorder.toRgbFrame(img), ShopRecorder.MAX_FRAME_WIDTH);
			if (scaled == null)
			{
				pending = false;
				return;
			}
			plugin().executor.submit(() ->
			{
				try
				{
					frame(AccountConnectPlugin.encodeJpeg(scaled), sampledAt);
				}
				finally
				{
					pending = false;
				}
			});
		});
	}
}
