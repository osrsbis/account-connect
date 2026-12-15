package com.osrsbestinslot.export;

import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;

final class FramesUpload
{
	private FramesUpload()
	{
	}

	interface Answer
	{
		void stored(boolean refused);

		void retry(String why, long retryAfterMs);

		void rejected(int code);
	}

	static void post(OkHttpClient client, String base, MultipartBody body, String account, Answer answer)
	{
		Request request = new Request.Builder()
			.url(base + "/shop-frames-ingest")
			.post(ServerGrants.withMediaAccount(body, account))
			.build();
		ShopRecorder.uploadClient(client).newCall(request).enqueue(EventQueue.answered(
			e -> answer.retry(e == null ? "io" : String.valueOf(e.getMessage()), 0L),
			response ->
			{
				int code = response.code();
				if (response.isSuccessful())
				{
					answer.stored(DropRecorder.dropSegmentWasRefused(response));
				}
				else if (code == 429 || code >= 500)
				{
					Long ra = code == 429 ? SnapshotUploader.parseRetryAfterSeconds(response.header("Retry-After")) : null;
					answer.retry("http " + code, ra == null ? 0L : ra * 1000L);
				}
				else
				{
					answer.rejected(code);
				}
			}));
	}
}
