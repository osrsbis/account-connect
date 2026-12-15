package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.inject;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class ShopRecordingCaptureTest
{
	private static final String TOKEN = "0123456789abcdef0123456789abcdef";

	private static AccountConnectConfig linked()
	{
		return new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return TOKEN;
			}
		};
	}

	@Test
	public void shopRecordingDisabledWithoutLinkToken() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", new AccountConnectConfig() {
});
		assertFalse("store-clip capture must be off with no link token",
			plugin.grants.shopRecordingEnabled());
	}

	@Test
	public void shopRecordingDisabledOnMalformedToken() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return "not-a-token";
			}
		});
		assertFalse("a malformed token must not enable capture", plugin.grants.shopRecordingEnabled());
	}

	@Test
	public void serverForceDisableOverridesLinkedToken() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", linked());
		assertFalse("the public artifact never enables media capture",
			plugin.grants.shopRecordingEnabled());
		plugin.grants.serverClipsDisabled = true;
		assertFalse("server X-Clips=off must force capture off",
			plugin.grants.shopRecordingEnabled());
	}

	@Test
	public void wallClockDecimationYieldsOneSamplePerSecond()
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		long oneSecond = 1_000_000_000L;
		int trues = 0;
		for (int i = 0; i < 50; i++)
		{
			long now = i * (oneSecond / 50);
			if (plugin.clips.sampler.due(now))
			{
				trues++;
			}
		}
		assertTrue("expected ~CLIP_FPS samples across one simulated second, got " + trues,
			Math.abs(trues - ShopRecorder.CLIP_FPS) <= 1);
		assertTrue("a store-visit clip must sample at the client's own render rate (30fps) to read as motion",
			ShopRecorder.CLIP_FPS >= 30);
		assertTrue("a chunk must fit the smallest deployed server frame cap (120) with margin",
			ShopRecorder.CLIP_CHUNK_FRAMES <= 100);
		assertTrue("chunking must actually chunk a full visit",
			ShopRecorder.MAX_CLIP_FRAMES > ShopRecorder.CLIP_CHUNK_FRAMES);
		assertTrue("fps x seconds at ~30KB/frame (704px q0.55) must fit the 16 MiB visit budget",
			(long) ShopRecorder.MAX_CLIP_FRAMES * 30 * 1024
				<= ShopRecorder.MAX_CLIP_BURST_BYTES);
		assertEquals("frame width must stay at the legibility floor that the byte budget assumes",
			704, ShopRecorder.MAX_FRAME_WIDTH);

		int trues2 = 0;
		for (int i = 50; i < 100; i++)
		{
			long now = i * (oneSecond / 50);
			if (plugin.clips.sampler.due(now))
			{
				trues2++;
			}
		}
		assertTrue("expected ~CLIP_FPS more samples across the next simulated second, got " + trues2,
			Math.abs(trues2 - ShopRecorder.CLIP_FPS) <= 1);
		assertEquals("two simulated seconds must yield exactly 2x CLIP_FPS samples",
			2 * ShopRecorder.CLIP_FPS, trues + trues2);

		AccountConnectPlugin p2 = new AccountConnectPlugin();
		int over10s = 0;
		for (int i = 0; i < 500; i++)
		{
			if (p2.clips.sampler.due(i * (oneSecond / 50)))
			{
				over10s++;
			}
		}
		assertEquals("ten simulated seconds must yield exactly 10x CLIP_FPS samples — no cumulative drift",
			10 * ShopRecorder.CLIP_FPS, over10s);

		AccountConnectPlugin p3 = new AccountConnectPlugin();
		assertTrue("first call always samples", p3.clips.sampler.due(0L));
		assertTrue("the tick after a long stall samples once", p3.clips.sampler.due(5 * oneSecond));
		assertFalse("...and does not fire again 20ms later",
			p3.clips.sampler.due(5 * oneSecond + oneSecond / 50));
	}

	@Test
	public void toRgbFrameProducesNonAlphaRgb()
	{
		BufferedImage argb = new BufferedImage(32, 24, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = argb.createGraphics();
		g.setColor(Color.ORANGE);
		g.fillRect(0, 0, 32, 24);
		g.dispose();

		BufferedImage rgb = ShopRecorder.toRgbFrame(argb);
		assertNotNull("toRgbFrame returned null for a valid image", rgb);
		assertEquals("frame must be TYPE_INT_RGB (no alpha) for the JPEG writer",
			BufferedImage.TYPE_INT_RGB, rgb.getType());
		assertEquals("width must be preserved", 32, rgb.getWidth());
		assertEquals("height must be preserved", 24, rgb.getHeight());
	}

	@Test
	public void nullFrameDoesNotWedgeCapture() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", linked());
		inject(plugin, "drawManager", new net.runelite.client.ui.DrawManager()
		{
			@Override
			public void requestNextFrameListener(java.util.function.Consumer<java.awt.Image> consumer)
			{
				consumer.accept(null);
			}
		});
		plugin.clips.clipCapturing = true;
		plugin.clips.clipVisit = new ShopVisitRecording(ShopRecorder.MAX_CLIP_FRAMES,
			ShopRecorder.MAX_CLIP_BURST_BYTES, ShopRecorder.MAX_CLIP_FRAME_BYTES);

		plugin.clips.sampler.onFrame();
		assertFalse("a null frame must release the in-flight latch", pending(plugin));

		plugin.clips.sampler.onFrame();
		assertFalse("capture must still be able to request further frames", pending(plugin));
	}

	private static boolean pending(AccountConnectPlugin plugin)
	{
		return plugin.clips.sampler.pending;
	}
}
