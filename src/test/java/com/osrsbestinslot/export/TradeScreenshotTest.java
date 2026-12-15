package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.inject;

import com.sun.net.httpserver.HttpServer;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.runelite.api.GameState;
import net.runelite.api.events.GameStateChanged;
import net.runelite.client.ui.DrawManager;
import net.runelite.client.util.ImageUtil;
import okhttp3.OkHttpClient;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class TradeScreenshotTest
{
	private static final byte[] PNG_MAGIC = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
	private static final String TEST_TOKEN = "0123456789abcdef0123456789abcdef";

	@Test
	public void encodePngProducesValidNonEmptyPng()
	{
		byte[] bytes = AccountConnectPlugin.encodePng(syntheticFrame(320, 240));
		assertNotNull("encode returned null", bytes);
		assertTrue("PNG is empty", bytes.length > 0);
		for (int i = 0; i < PNG_MAGIC.length; i++)
		{
			assertEquals("PNG magic byte " + i + " wrong", PNG_MAGIC[i], bytes[i]);
		}
	}

	@Test
	public void toBufferedImagePassesThroughAndEncodesEndToEnd()
	{
		BufferedImage converted = ImageUtil.bufferedImageFromImage(syntheticFrame(64, 48));
		byte[] bytes = AccountConnectPlugin.encodePng(converted);
		assertNotNull(bytes);
		assertTrue(startsWith(bytes, PNG_MAGIC));
	}

	@Test
	public void unlinkedPerformsNoCaptureAndHoldsNoState() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", new AccountConnectConfig() {
});

		plugin.trade.handleTradeContainerChanged(90);
		assertFalse("toggle off must not arm tradeActive", plugin.trade.tradeActive);

		plugin.trade.handleTradeWidgetLoaded(334);
		assertNull("toggle off must not buffer a frame", plugin.trade.pendingTradeFrame.get());

		plugin.trade.handleTradeChat("Accepted trade.");
		assertFalse(plugin.trade.tradeActive);
		assertNull(plugin.trade.pendingTradeFrame.get());
	}

	@Test
	public void togglingOffMidTradeDropsTheBufferedFrame() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", new AccountConnectConfig() {
});
		plugin.trade.tradeActive = true;
		plugin.trade.pendingTradeFrame.set(syntheticFrame(8, 8));

		plugin.trade.handleTradeChat("Accepted trade.");
		assertFalse(plugin.trade.tradeActive);
		assertNull("disabled guard must drop the stale frame", plugin.trade.pendingTradeFrame.get());
	}

	@Test
	public void publicTradeNeverCapturesOrUploadsScreenshots() throws Exception
	{
		java.util.concurrent.BlockingQueue<Capture> received = new java.util.concurrent.LinkedBlockingQueue<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange ->
		{
			byte[] reqBody = readAll(exchange.getRequestBody());
			byte[] resp = "{\"ok\":true,\"id\":1}".getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, resp.length);
			exchange.getResponseBody().write(resp);
			exchange.close();
			received.add(new Capture(exchange.getRequestURI().getPath(),
				exchange.getRequestHeaders().getFirst("Content-Type"), reqBody));
		});
		server.start();
		try
		{
			String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/wp-json/osrsbis/v1";
			AccountConnectPlugin plugin = new AccountConnectPlugin();
			inject(plugin, "config", enabledConfig(base));
			DrawManager drawManager = new DrawManager();
			inject(plugin, "drawManager", drawManager);
			inject(plugin, "executor", Executors.newSingleThreadScheduledExecutor());
			inject(plugin, "okHttpClient", new OkHttpClient());

			plugin.trade.handleTradeContainerChanged(90);
			assertFalse(plugin.trade.tradeActive);

			plugin.trade.handleTradeWidgetLoaded(334);
			drawManager.processDrawComplete(() -> syntheticFrame(320, 240));
			assertNull("public capture must not buffer a frame", plugin.trade.pendingTradeFrame.get());

			plugin.trade.handleTradeChat("Accepted trade.");
			assertFalse(plugin.trade.tradeActive);
			assertNull("commit must consume the buffered frame", plugin.trade.pendingTradeFrame.get());
			drawManager.processDrawComplete(() -> syntheticFrame(320, 240));

			assertNull("public media must not be dispatched", received.poll(300, TimeUnit.MILLISECONDS));
		}
		finally
		{
			server.stop(0);
		}
	}

	@Test
	public void declineDiscardsFrameWithoutUpload() throws Exception
	{
		AccountConnectPlugin plugin = armedPluginWithoutNetwork();
		plugin.trade.handleTradeChat("Other player declined trade.");
		assertFalse(plugin.trade.tradeActive);
		assertNull(plugin.trade.pendingTradeFrame.get());
	}

	@Test
	public void widgetClosedDiscardsFrameWithoutUpload() throws Exception
	{
		AccountConnectPlugin plugin = armedPluginWithoutNetwork();
		plugin.trade.handleTradeWidgetClosed(334);
		assertFalse(plugin.trade.tradeActive);
		assertFalse(plugin.trade.tradeArmed);
		assertNull(plugin.trade.pendingTradeFrame.get());

		plugin = armedPluginWithoutNetwork();
		plugin.trade.handleTradeWidgetClosed(335);
		assertFalse(plugin.trade.tradeActive);
		assertFalse(plugin.trade.tradeArmed);
		assertNull(plugin.trade.pendingTradeFrame.get());
	}

	@Test
	public void firstScreenCloseBeforeConfirmDoesNotKillTheTrade() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", enabledConfig(null));
		plugin.trade.tradeActive = true;

		plugin.trade.handleTradeWidgetClosed(335);
		assertFalse("unavailable media state is cleared", plugin.trade.tradeActive);
	}

	@Test
	public void disconnectClearsPendingFrameWithoutUpload() throws Exception
	{
		AccountConnectPlugin plugin = armedPluginWithoutNetwork();
		GameStateChanged event = new GameStateChanged();
		event.setGameState(GameState.CONNECTION_LOST);
		plugin.onGameStateChanged(event);
		assertFalse(plugin.trade.tradeActive);
		assertNull(plugin.trade.pendingTradeFrame.get());
	}

	@Test
	public void malformedTokenNeverUploads() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return "not-a-valid-token";
			}
		});
		plugin.trade.tradeActive = true;
		plugin.trade.pendingTradeFrame.set(syntheticFrame(8, 8));

		plugin.trade.handleTradeChat("Accepted trade.");
		assertNull(plugin.trade.pendingTradeFrame.get());
		assertFalse(plugin.trade.tradeActive);
	}

	private static AccountConnectPlugin armedPluginWithoutNetwork() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "config", enabledConfig(null));
		plugin.trade.tradeActive = true;
		plugin.trade.tradeArmed = true;
		plugin.trade.pendingTradeFrame.set(syntheticFrame(8, 8));
		return plugin;
	}

	private static AccountConnectConfig enabledConfig(String baseUrl)
	{
		return new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return TEST_TOKEN;
			}

			@Override
			public String apiBaseUrl()
			{
				return baseUrl != null ? baseUrl : AccountConnectConfig.super.apiBaseUrl();
			}
		};
	}

	private static BufferedImage syntheticFrame(int w, int h)
	{
		BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = img.createGraphics();
		g.setColor(Color.RED);
		g.fillRect(0, 0, w, h);
		g.setColor(Color.GREEN);
		g.fillRect(0, 0, w / 2, h / 2);
		g.dispose();
		return img;
	}

	private static byte[] readAll(InputStream in) throws java.io.IOException
	{
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] chunk = new byte[8192];
		int n;
		while ((n = in.read(chunk)) != -1)
		{
			out.write(chunk, 0, n);
		}
		return out.toByteArray();
	}

	private static boolean startsWith(byte[] data, byte[] prefix)
	{
		if (data.length < prefix.length)
		{
			return false;
		}
		for (int i = 0; i < prefix.length; i++)
		{
			if (data[i] != prefix[i])
			{
				return false;
			}
		}
		return true;
	}

	private static final class Capture
	{
		final String path;
		final String contentType;
		final byte[] body;

		Capture(String path, String contentType, byte[] body)
		{
			this.path = path;
			this.contentType = contentType;
			this.body = body;
		}
	}
}
