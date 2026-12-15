package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.inject;

import com.sun.net.httpserver.HttpServer;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import net.runelite.client.ui.DrawManager;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okio.Buffer;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class ShopRecordingUploadTest
{
	private static List<byte[]> selectShopRecordingFrames(List<byte[]> encoded, int maxFrames, int maxFrameBytes, int maxBurstBytes)
	{
		List<byte[]> out = new ArrayList<>();
		for (int i : ShopRecorder.selectShopRecordingFrameIndexes(encoded, maxFrames, maxFrameBytes, maxBurstBytes)) out.add(encoded.get(i));
		return out;
	}

	private static final String TEST_TOKEN = "0123456789abcdef0123456789abcdef";
	private static final byte[] JPEG_SOI = {(byte) 0xFF, (byte) 0xD8};

	@Test
	public void encodeJpegProducesSoiAndRoundTrips() throws Exception
	{
		byte[] bytes = AccountConnectPlugin.encodeJpeg(rgbFrame(48, 36));
		assertNotNull("encodeJpeg returned null", bytes);
		assertTrue("JPEG too short", bytes.length > 2);
		assertEquals("SOI byte 0", JPEG_SOI[0], bytes[0]);
		assertEquals("SOI byte 1", JPEG_SOI[1], bytes[1]);

		BufferedImage back = javax.imageio.ImageIO.read(new ByteArrayInputStream(bytes));
		assertNotNull("JPEG did not decode", back);
		assertEquals("width not preserved", 48, back.getWidth());
		assertEquals("height not preserved", 36, back.getHeight());
	}

	@Test
	public void buildShopRecordingBodyFrameCountMatchesAttachedParts() throws Exception
	{
		List<byte[]> kept = new ArrayList<>();
		kept.add(new byte[]{1, 2, 3});
		kept.add(new byte[]{4, 5, 6});
		kept.add(new byte[]{7, 8, 9});

		MultipartBody mb = ShopRecorder.buildShopRecordingBody(kept, TEST_TOKEN, 1700000000L, ShopRecorder.CLIP_FPS);

		int frameParts = 0;
		int declaredCount = -1;
		boolean hasToken = false;
		boolean hasCapturedAt = false;
		boolean hasFps = false;
		for (int i = 0; i < mb.size(); i++)
		{
			MultipartBody.Part p = mb.part(i);
			String cd = p.headers().get("Content-Disposition");
			assertNotNull("part missing Content-Disposition", cd);
			if (cd.contains("name=\"frames[]\""))
			{
				frameParts++;
			}
			else if (cd.contains("name=\"frame_count\""))
			{
				declaredCount = Integer.parseInt(readPartUtf8(p).trim());
			}
			else if (cd.contains("name=\"token\""))
			{
				hasToken = TEST_TOKEN.equals(readPartUtf8(p).trim());
			}
			else if (cd.contains("name=\"captured_at\""))
			{
				hasCapturedAt = true;
			}
			else if (cd.contains("name=\"fps\""))
			{
				hasFps = true;
			}
		}
		assertEquals("expected 3 frames[] parts", 3, frameParts);
		assertEquals("frame_count must equal attached parts", 3, declaredCount);
		assertTrue("token field missing/mismatched", hasToken);
		assertTrue("captured_at field missing", hasCapturedAt);
		assertTrue("fps field missing", hasFps);
	}

	@Test
	public void overPerFrameCapFramesDroppedAndCountMatches() throws Exception
	{
		List<byte[]> encoded = new ArrayList<>();
		encoded.add(sized(500_000, 0));
		encoded.add(sized(ShopRecorder.MAX_CLIP_FRAME_BYTES + 1, 1));
		encoded.add(sized(500_000, 2));

		List<byte[]> kept = selectShopRecordingFrames(
			encoded, ShopRecorder.MAX_CLIP_FRAMES,
			ShopRecorder.MAX_CLIP_FRAME_BYTES, ShopRecorder.MAX_CLIP_BURST_BYTES);

		assertEquals("oversized frame not dropped", 2, kept.size());
		assertEquals("wrong survivor 0", 0, kept.get(0)[0]);
		assertEquals("wrong survivor 1", 2, kept.get(1)[0]);

		MultipartBody mb = ShopRecorder.buildShopRecordingBody(kept, TEST_TOKEN, 1700000000L, ShopRecorder.CLIP_FPS);
		int frameParts = 0;
		int declaredCount = -1;
		for (int i = 0; i < mb.size(); i++)
		{
			String cd = mb.part(i).headers().get("Content-Disposition");
			if (cd != null && cd.contains("name=\"frames[]\""))
			{
				frameParts++;
			}
			else if (cd != null && cd.contains("name=\"frame_count\""))
			{
				declaredCount = Integer.parseInt(readPartUtf8(mb.part(i)).trim());
			}
		}
		assertEquals("attached parts wrong after drop", 2, frameParts);
		assertEquals("frame_count must match attached after drop", 2, declaredCount);
	}

	@Test
	public void truncationKeepsNewestSuffix() throws Exception
	{
		List<byte[]> encoded = new ArrayList<>();
		for (int i = 0; i < 20; i++)
		{
			encoded.add(sized(1_000_000, i));
		}
		List<byte[]> kept = selectShopRecordingFrames(
			encoded, ShopRecorder.MAX_CLIP_FRAMES,
			ShopRecorder.MAX_CLIP_FRAME_BYTES, ShopRecorder.MAX_CLIP_BURST_BYTES);

		assertEquals("16 MiB cap must keep exactly 16 x 1MB frames", 16, kept.size());
		assertEquals("kept set must start at the tail (index 4)", 4, kept.get(0)[0]);
		assertEquals("kept set must end at the newest (index 19)", 19, kept.get(15)[0]);
		for (int i = 0; i < kept.size(); i++)
		{
			assertEquals("kept order broken at " + i, 4 + i, kept.get(i)[0]);
		}
	}

	@Test
	public void noStoreTransactionUploadsNothing() throws Exception
	{
		final boolean[] uploaded = {false};
		AccountConnectPlugin plugin = new AccountConnectPlugin()
		{
			@Override
			void submitShopRecordingUpload(List<byte[]> frames, List<Long> capturedAtMillis)
			{
				uploaded[0] = true;
			}
		};
		inject(plugin, "config", enabledConfig(null));
		inject(plugin, "drawManager", new DrawManager());
		ShopVisitRecording ring = newVisit();
		ring.offer(jpeg(16, 12), 1_000L);
		ring.offer(jpeg(16, 12), 1_033L);
		plugin.clips.clipVisit = ring;
		plugin.clips.clipCapturing = true;
		plugin.clips.storeTxThisVisit = false;

		plugin.clips.stopShopRecording(true);

		assertFalse("no-transaction visit must NEVER upload", uploaded[0]);
		assertEquals("frames must be discarded", 0, ring.size());

		final boolean[] uploaded2 = {false};
		AccountConnectPlugin plugin2 = new AccountConnectPlugin()
		{
			@Override
			void submitShopRecordingUpload(List<byte[]> frames, List<Long> capturedAtMillis)
			{
				uploaded2[0] = true;
			}
		};
		inject(plugin2, "config", enabledConfig(null));
		inject(plugin2, "drawManager", new DrawManager());
		ShopVisitRecording ring2 = newVisit();
		ring2.offer(jpeg(16, 12), 1_000L);
		plugin2.clips.clipVisit = ring2;
		plugin2.clips.clipCapturing = true;
		plugin2.clips.storeTxThisVisit = true;

		plugin2.clips.stopShopRecording(true);

		assertTrue("a visit with a transaction must upload", uploaded2[0]);
	}

	@Test
	public void publicShopRecordingUploadRefusesEncodedBurst() throws Exception
	{
		BlockingQueue<Capture> received = new LinkedBlockingQueue<>();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange ->
		{
			byte[] reqBody = readAll(exchange.getRequestBody());
			byte[] resp = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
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
			inject(plugin, "executor", Executors.newSingleThreadScheduledExecutor());
			inject(plugin, "okHttpClient", new OkHttpClient());

			List<byte[]> frames = new ArrayList<>();
			frames.add(jpeg(40, 30));
			frames.add(jpeg(40, 30));
			frames.add(jpeg(40, 30));
			plugin.submitShopRecordingUpload(frames, java.util.Arrays.asList(1_700_000_000_000L,
				1_700_000_000_033L, 1_700_000_000_066L));

			assertNull("encoded frames must not leave the public artifact", received.poll(300, TimeUnit.MILLISECONDS));
		}
		finally
		{
			server.stop(0);
		}
	}

	private static ShopVisitRecording newVisit()
	{
		return new ShopVisitRecording(ShopRecorder.MAX_CLIP_FRAMES,
			ShopRecorder.MAX_CLIP_BURST_BYTES, ShopRecorder.MAX_CLIP_FRAME_BYTES);
	}

	private static byte[] sized(int len, int tag)
	{
		byte[] b = new byte[len];
		b[0] = (byte) tag;
		return b;
	}

	private static BufferedImage rgbFrame(int w, int h)
	{
		BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = img.createGraphics();
		g.setColor(Color.BLUE);
		g.fillRect(0, 0, w, h);
		g.setColor(Color.YELLOW);
		g.fillRect(0, 0, w / 2, h / 2);
		g.dispose();
		return img;
	}

	@Test
	public void clipUploadTimeoutIsSizedForTheChunkNotThePageFetchDefault()
	{
		final int okhttpDefaultSeconds = 10;
		assertTrue("CLIP_UPLOAD_TIMEOUT_SECONDS=" + ShopRecorder.CLIP_UPLOAD_TIMEOUT_SECONDS
				+ " is at or under OkHttp's " + okhttpDefaultSeconds
				+ "s default; a real chunk cannot upload that fast and the burst is destroyed mid-body",
			ShopRecorder.CLIP_UPLOAD_TIMEOUT_SECONDS > okhttpDefaultSeconds);

		final int worstCaseSecondsForAChunk = 45;
		assertTrue("timeout must cover a slow uplink's worst case (" + worstCaseSecondsForAChunk + "s)",
			ShopRecorder.CLIP_UPLOAD_TIMEOUT_SECONDS >= worstCaseSecondsForAChunk);

		assertTrue("an effectively-infinite timeout would hang the upload executor on a dead socket",
			ShopRecorder.CLIP_UPLOAD_TIMEOUT_SECONDS <= 300);
	}

	@Test
	public void chunkSizeStaysInsideTheServerSubrequestBudget()
	{
		final int serverPerRequestMax = 40;
		assertTrue("CLIP_CHUNK_FRAMES=" + ShopRecorder.CLIP_CHUNK_FRAMES
				+ " exceeds the server's " + serverPerRequestMax
				+ "-frame per-request budget; the worker dies mid-write and the clip is lost silently",
			ShopRecorder.CLIP_CHUNK_FRAMES <= serverPerRequestMax);
		assertTrue("a zero/negative chunk size would loop forever or upload nothing",
			ShopRecorder.CLIP_CHUNK_FRAMES >= 1);
	}

	@Test
	public void aFullBurstIsSplitIntoWholeChunksWithNoFrameLost()
	{
		int total = ShopRecorder.MAX_CLIP_FRAMES;
		int chunk = ShopRecorder.CLIP_CHUNK_FRAMES;
		assertTrue("CLIP_CHUNK_FRAMES must be >= 1; " + chunk + " would never advance the upload loop",
			chunk >= 1);
		int sent = 0, chunks = 0;
		for (int off = 0; off < total; off += chunk)
		{
			sent += Math.min(chunk, total - off);
			chunks++;
		}
		assertEquals("chunking must cover every captured frame exactly once", total, sent);
		assertTrue("a full visit should split into more than one chunk at this size", chunks > 1);
	}

	private static byte[] jpeg(int w, int h)
	{
		return AccountConnectPlugin.encodeJpeg(rgbFrame(w, h));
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

	private static String readPartUtf8(MultipartBody.Part part) throws java.io.IOException
	{
		Buffer buffer = new Buffer();
		part.body().writeTo(buffer);
		return buffer.readUtf8();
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
