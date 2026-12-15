package com.osrsbestinslot.export;

import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.RequestBody;

@Slf4j
@RequiredArgsConstructor
final class ShopRecorder
{
	private final AccountConnectPlugin plugin;

	static final int CLIP_FPS = 30;
	static final int CLIP_SECONDS = 12;
	static final int MAX_CLIP_FRAMES = CLIP_FPS * CLIP_SECONDS;
	static final int MAX_FRAME_WIDTH = 704;
	static final int MAX_CLIP_FRAME_BYTES = 1_000_000;
	static final int MAX_CLIP_BURST_BYTES = 16 * 1024 * 1024;
	volatile boolean clipCapturing;
	volatile boolean storeTxThisVisit;
	volatile ShopVisitRecording clipVisit;
	final FrameSampler sampler = new FrameSampler()
	{
		AccountConnectPlugin plugin()
		{
			return plugin;
		}

		boolean capturing()
		{
			return clipCapturing;
		}

		void frame(byte[] jpeg, long sampledAtMillis)
		{
			ShopVisitRecording visit = clipVisit;
			if (visit != null)
			{
				visit.offer(jpeg, sampledAtMillis);
			}
		}
	};

	void startShopRecording()
	{
		if (clipCapturing || !plugin.grants.shopRecordingEnabled())
		{
			return;
		}
		clipVisit = new ShopVisitRecording(MAX_CLIP_FRAMES, MAX_CLIP_BURST_BYTES, MAX_CLIP_FRAME_BYTES);
		storeTxThisVisit = false;
		clipCapturing = true;
		sampler.start();
	}

	void stopShopRecording(boolean upload)
	{
		if (!clipCapturing)
		{
			return;
		}
		clipCapturing = false;
		sampler.stop();
		ShopVisitRecording visit = clipVisit;
		clipVisit = null;
		boolean hadTx = storeTxThisVisit;
		storeTxThisVisit = false;
		if (visit == null)
		{
			return;
		}
		if (!upload || !hadTx)
		{
			visit.clear();
			return;
		}
		ShopVisitRecording.Snapshot snap = visit.snapshot();
		visit.clear();
		if (!snap.frames.isEmpty())
		{
			plugin.submitShopRecordingUpload(snap.frames, snap.capturedAtMillis);
		}
	}

	void markShopRecordingMoment()
	{
		ShopVisitRecording visit = clipVisit;
		if (clipCapturing && visit != null)
		{
			visit.onMoment(System.currentTimeMillis());
		}
	}

	static BufferedImage toRgbFrame(Image img)
	{
		if (img == null)
		{
			return null;
		}
		int w = img.getWidth(null);
		int h = img.getHeight(null);
		if (w <= 0 || h <= 0)
		{
			return null;
		}
		BufferedImage rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = rgb.createGraphics();
		g.drawImage(img, 0, 0, null);
		g.dispose();
		return rgb;
	}

	static BufferedImage downscaleRgb(BufferedImage src, int maxWidth)
	{
		if (src == null || maxWidth <= 0 || src.getWidth() <= maxWidth)
		{
			return src;
		}
		int w = maxWidth;
		int h = Math.max(1, (int) Math.round(src.getHeight() * (maxWidth / (double) src.getWidth())));
		BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = dst.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
			RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		g.drawImage(src, 0, 0, w, h, null);
		g.dispose();
		return dst;
	}

	static final int CLIP_CHUNK_FRAMES = 40;

	static final int CLIP_UPLOAD_TIMEOUT_SECONDS = 90;

	static final int CLIP_CHUNK_ATTEMPTS = 5;

	static final long[] CLIP_CHUNK_RETRY_DELAYS_MS = {15_000L, 45_000L, 120_000L, 240_000L};

	static final long CLIP_RETRY_AFTER_MAX_MS = 240_000L;

	static final long CLIP_RETRY_BYTE_BUDGET = 2L * MAX_CLIP_BURST_BYTES;

	final AtomicLong clipRetryHeldBytes = new AtomicLong();
	final AtomicInteger clipChunksSent = new AtomicInteger();
	final AtomicInteger clipChunksLost = new AtomicInteger();

	void postShopRecordingChunk(String base, String token, List<byte[]> chunk, long capturedAt,
		int attempt, boolean held, String captureAccount)
	{
		if (!plugin.grants.captureAccountMatches(captureAccount) || !plugin.grants.shopRecordingEnabled() || !plugin.uploadAllowed() || !token.equals(plugin.currentLinkToken()))
		{
			endShopRecordingChunk(chunk, held, false, "upload no longer allowed for this token", attempt);
			return;
		}
		FramesUpload.post(plugin.okHttpClient, base, buildShopRecordingBody(chunk, token, capturedAt, CLIP_FPS), captureAccount, new FramesUpload.Answer()
		{
			@Override
			public void stored(boolean refused)
			{
				if (refused)
				{
					log.debug("OSRS BiS shop recording chunk refused by the server with a 200");
				}
				endShopRecordingChunk(chunk, held, !refused, null, attempt);
			}

			@Override
			public void rejected(int code)
			{
				endShopRecordingChunk(chunk, held, false, "http " + code, attempt);
			}

			@Override
			public void retry(String why, long retryAfterMs)
			{
				if (attempt + 1 >= CLIP_CHUNK_ATTEMPTS)
				{
					endShopRecordingChunk(chunk, held, false, why, attempt);
					return;
				}
				if (retryAfterMs > CLIP_RETRY_AFTER_MAX_MS)
				{
					endShopRecordingChunk(chunk, held, false, why + ", Retry-After " + (retryAfterMs / 1000L)
						+ "s is longer than the retry window", attempt);
					return;
				}
				if (!held && !reserveClipRetryBytes(chunkBytes(chunk)))
				{
					endShopRecordingChunk(chunk, false, false, why + ", retry memory budget full", attempt);
					return;
				}
				long delay = Math.max(CLIP_CHUNK_RETRY_DELAYS_MS[attempt], retryAfterMs);
				plugin.scheduleClipRetry(() -> postShopRecordingChunk(base, token, chunk, capturedAt, attempt + 1, true, captureAccount),
					delay);
			}
		});
	}

	boolean reserveClipRetryBytes(long bytes)
	{
		while (true)
		{
			long cur = clipRetryHeldBytes.get();
			if (cur + bytes > CLIP_RETRY_BYTE_BUDGET)
			{
				return false;
			}
			if (clipRetryHeldBytes.compareAndSet(cur, cur + bytes))
			{
				return true;
			}
		}
	}

	static long chunkBytes(List<byte[]> chunk)
	{
		long n = 0;
		for (byte[] b : chunk)
		{
			n += b == null ? 0 : b.length;
		}
		return n;
	}

	private void endShopRecordingChunk(List<byte[]> chunk, boolean held, boolean stored,
		String lossReason, int attempt)
	{
		if (held)
		{
			clipRetryHeldBytes.addAndGet(-chunkBytes(chunk));
		}
		if (stored)
		{
			clipChunksSent.incrementAndGet();
			plugin.events.healthLastMediaUploadMs.set(System.currentTimeMillis());
			return;
		}
		if (lossReason != null)
		{
			clipChunksLost.incrementAndGet();
			log.warn("OSRS BiS store-clip chunk ({} frames) lost after {} attempt(s): {}",
				chunk.size(), attempt + 1, lossReason);
		}
	}

	static List<Integer> selectShopRecordingFrameIndexes(List<byte[]> encoded, int maxFrames, int maxFrameBytes, int maxBurstBytes)
	{
		List<Integer> valid = new ArrayList<>(encoded.size());
		for (int i = 0; i < encoded.size(); i++)
		{
			byte[] b = encoded.get(i);
			if (b != null && b.length > 0 && b.length <= maxFrameBytes)
			{
				valid.add(i);
			}
		}
		int start = valid.size();
		long total = 0;
		int kept = 0;
		while (start > 0 && kept < maxFrames && total + encoded.get(valid.get(start - 1)).length <= maxBurstBytes)
		{
			total += encoded.get(valid.get(start - 1)).length;
			start--;
			kept++;
		}
		return new ArrayList<>(valid.subList(start, valid.size()));
	}

	static MultipartBody buildShopRecordingBody(List<byte[]> kept, String token, long capturedAt, int fps)
	{
		return addFrames(framesForm(token, capturedAt, fps), kept).build();
	}

	static MultipartBody.Builder framesForm(String token, long capturedAt, int fps)
	{
		return new MultipartBody.Builder()
			.setType(MultipartBody.FORM)
			.addFormDataPart("token", token)
			.addFormDataPart("captured_at", Long.toString(capturedAt))
			.addFormDataPart("fps", Integer.toString(fps));
	}

	static MultipartBody.Builder addFrames(MultipartBody.Builder builder, List<byte[]> frames)
	{
		for (int i = 0; i < frames.size(); i++)
		{
			builder.addFormDataPart("frames[]", String.format("frame-%03d.jpg", i),
				RequestBody.create(AccountConnectPlugin.JPEG, frames.get(i)));
		}
		return builder.addFormDataPart("frame_count", Integer.toString(frames.size()));
	}

	static OkHttpClient uploadClient(OkHttpClient base)
	{
		return base.newBuilder()
			.writeTimeout(CLIP_UPLOAD_TIMEOUT_SECONDS, TimeUnit.SECONDS)
			.readTimeout(CLIP_UPLOAD_TIMEOUT_SECONDS, TimeUnit.SECONDS)
			.callTimeout(CLIP_UPLOAD_TIMEOUT_SECONDS, TimeUnit.SECONDS)
			.build();
	}
}
