package com.osrsbestinslot.export;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.GameState;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

@Slf4j
@RequiredArgsConstructor
final class SnapshotUploader
{
	private final AccountConnectPlugin plugin;

	private static final long DEFAULT_MIN_UPLOAD_INTERVAL_MILLIS = 120_000L;
	private static final long BACKOFF_START_MILLIS = 60_000L;
	private static final long BACKOFF_CAP_MILLIS = 900_000L;
	private static final long RETRY_AFTER_CAP_SECONDS = 3600L;

	static boolean storedAnswer(String body)
	{
		if (body == null) return false;
		try
		{
			JsonElement e = new JsonParser().parse(body);
			if (!e.isJsonObject()) return false;
			JsonObject o = e.getAsJsonObject();
			return flag(o, "ok") && !flag(o, "stale") && !flag(o, "paused");
		}
		catch (RuntimeException ex)
		{
			return false;
		}
	}

	private static boolean flag(JsonObject o, String key)
	{
		return o.has(key) && o.get(key).isJsonPrimitive() && o.get(key).getAsBoolean();
	}

	long minUploadIntervalMillis = DEFAULT_MIN_UPLOAD_INTERVAL_MILLIS;
	static final long FAST_CAPTURE_INTERVAL_MILLIS = 5_000L;

	long uploadIntervalMillis()
	{
		return plugin.grants.fastCaptureEnabled() && !plugin.grants.uploadsPaused
			? Math.min(minUploadIntervalMillis, FAST_CAPTURE_INTERVAL_MILLIS) : minUploadIntervalMillis;
	}

	int fastRowsRead = -1;

	void fastCaptureTick(String[] rows)
	{
		int read = 0;
		for (int i = 0; i < rows.length; i++) if (AccountCaptureOverlay.SENT.equals(rows[i])) read |= 1 << i;
		boolean send = fastRowsRead == -1 || (read & ~fastRowsRead) != 0;
		fastRowsRead = read;
		if (send && !widgetClosing && snapshotsInFlight.get() == 0) forceSendSnapshot();
	}
	volatile Map<String, Object> lastBuiltSnapshot;
	volatile String lastBuiltHash;
	long snapshotBuildSeq;
	long triggerChangeBuildSeq = -1;
	volatile String lastUploadedHash;
	volatile long lastSendMillis;
	volatile long backoffUntilMillis;
	volatile long nextBackoffMillis = BACKOFF_START_MILLIS;
	volatile String queuedBankToken;
	volatile String queuedBankAccount;
	volatile String queuedBankSha;
	volatile boolean queuedBankTimed;
	volatile long queuedBankUpload;
	final Map<Long, Boolean> answeredUploads = new java.util.LinkedHashMap<Long, Boolean>(32, 0.75f, false)
	{
		@Override
		protected boolean removeEldestEntry(Map.Entry<Long, Boolean> eldest)
		{
			return size() > 16;
		}
	};
	volatile String acceptedBankToken;
	volatile String acceptedBankAccount;
	volatile String acceptedBankSha;
	volatile boolean acceptedBankTimed;
	boolean widgetClosing;
	boolean deferredForce;
	String deferredForceTrigger;
	long deferredForceBuildSeq;
	volatile boolean snapshotRetryPending;
	final java.util.concurrent.atomic.AtomicInteger snapshotsInFlight = new java.util.concurrent.atomic.AtomicInteger();
	private static final Set<String> SNAPSHOT_TRIGGER_EVENTS = new HashSet<>(
		Arrays.asList("trade", "ge_buy", "ge_sell", "ge_cancel", "store_buy", "store_sell", "death", "drop", "alch"));

	void maybeForceSnapshotForEvent(String type, String eventId)
	{
		if (plugin.client != null && SNAPSHOT_TRIGGER_EVENTS.contains(type))
		{
			long changeSeq = triggerChangeBuildSeq;
			String trigger = changeSeq >= 0 && changeSeq == snapshotBuildSeq ? eventId : null;
			if (widgetClosing || snapshotsInFlight.get() > 0)
			{
				if (!deferredForce || deferredForceTrigger == null)
				{
					deferredForceTrigger = trigger;
					deferredForceBuildSeq = snapshotBuildSeq;
				}
				deferredForce = true;
				return;
			}
			forceSendSnapshot(trigger);
		}
	}

	static final long DROP_RECORDING_POLICY_HEARTBEAT_MILLIS = 900_000L;

	void forceSendSnapshot()
	{
		forceSendSnapshot(null);
	}

	void forceSendSnapshot(String triggerEventId)
	{
		if (plugin.clientClosing || plugin.client.getGameState() != GameState.LOGGED_IN || plugin.client.getLocalPlayer() == null)
		{
			return;
		}
		String token = plugin.validLinkToken();
		if (token == null) return;
		if (System.currentTimeMillis() < backoffUntilMillis)
		{
			return;
		}
		if (!plugin.loginSettled())
		{
			return;
		}
		Map<String, Object> snapshot = plugin.snapshots.buildSnapshot();
		if (triggerEventId != null && triggerEventId.matches("^[0-9a-f]{32}$"))
		{
			snapshot.put("trigger_event_id", triggerEventId);
		}
		keepBuilt(snapshot);
		postSnapshot(token, snapshot);
	}

	void flushPendingSnapshot()
	{
		Map<String, Object> snapshot = lastBuiltSnapshot;
		String hash = lastBuiltHash;
		if (snapshot == null || hash == null || hash.equals(lastUploadedHash))
		{
			return;
		}
		String token = plugin.validLinkToken();
		if (token == null) return;
		if (System.currentTimeMillis() < backoffUntilMillis)
		{
			return;
		}
		lastSendMillis = System.currentTimeMillis();
		postSnapshot(token, snapshot);
	}

	void refreshSnapshotCacheAfterTrade()
	{
		if (plugin.client.getGameState() != GameState.LOGGED_IN || plugin.client.getLocalPlayer() == null)
		{
			return;
		}
		String token = plugin.validLinkToken();
		if (token == null) return;
		keepBuilt(plugin.snapshots.buildSnapshot());
	}

	private String keepBuilt(Map<String, Object> snapshot)
	{
		String hash = plugin.snapshots.canonicalHash(snapshot);
		lastBuiltSnapshot = snapshot;
		return lastBuiltHash = hash;
	}

	static void stripBroadCapture(Map<String, Object> snapshot)
	{
		snapshot.remove("game_vars");
		snapshot.remove("group_storage");
		snapshot.remove("poh_layout");
		for (String key : SnapshotBuilder.OWN_STORAGE_CONTAINERS.keySet()) snapshot.remove(key);
	}

	void postSnapshot(String token, Map<String, Object> snapshot)
	{
		if (!plugin.uploadAllowed() || !token.equals(plugin.currentLinkToken()))
		{
			return;
		}
		final Map<String, Object> sentSnapshot = new LinkedHashMap<>(snapshot);
		if (!plugin.grants.broadCaptureEnabled()) stripBroadCapture(sentSnapshot);
		sentSnapshot.remove("group_storage");
		if (!plugin.grants.progressGranted() || !token.equals(plugin.grants.progressGrantToken)) sentSnapshot.remove("account_progress");
		if (!plugin.grants.gameplayGranted() || !token.equals(plugin.grants.gameplayGrantToken)) sentSnapshot.remove("own_gameplay");
		if (!plugin.grants.collectionAccountRequired || !plugin.grants.collectionAccountMatches() || !token.equals(plugin.grants.pluginInventoryGrantToken)) sentSnapshot.remove("plugin_inventory");
		final String sentHash = plugin.snapshots.canonicalHash(sentSnapshot);
		Object sentBank = sentSnapshot.get("bank");
		Object sentBankSha = sentBank instanceof Map ? ((Map<?, ?>) sentBank).get("manifest_sha256") : null;
		Object sentAccount = sentSnapshot.get("account");
		Object sentHashValue = sentAccount instanceof Map ? ((Map<?, ?>) sentAccount).get("account_hash") : null;
		final String bankAccount = sentHashValue instanceof String ? (String) sentHashValue : null;
		final String bankSha = sentBankSha instanceof String ? (String) sentBankSha : null;
		final boolean bankTimed = sentBank instanceof Map && ((Map<?, ?>) sentBank).get("observed_at") != null;
		queuedBankToken = token;
		queuedBankAccount = bankAccount;
		queuedBankSha = bankSha;
		queuedBankTimed = bankTimed;
		final long bankUpload = ++queuedBankUpload;
		Map<String, Object> body = Fields.of("token", token, "snapshot", sentSnapshot);

		String base = plugin.apiBase();
		Request request = new Request.Builder()
			.url(base + "/account-ingest")
			.post(RequestBody.create(AccountConnectPlugin.JSON, plugin.gson.toJson(body)))
			.build();

		snapshotsInFlight.incrementAndGet();
		plugin.okHttpClient.newCall(request).enqueue(EventQueue.answered(e ->
		{
			try
			{
				if (token.equals(plugin.currentLinkToken()))
				{
					plugin.grants.clearCollectionGrants();
					snapshotRetryPending = true;
					applyRateLimitBackoff(null);
				}
				forgetQueuedBank(bankSha);
				bankAnswer(bankUpload, false);
				log.debug("OSRS BiS sync failed", e);
			}
			finally
			{
				snapshotsInFlight.decrementAndGet();
			}
		}, response ->
		{
			try
			{
				answerSnapshot(response, token, sentSnapshot, sentHash, bankUpload, bankSha, bankAccount, bankTimed);
			}
			finally
			{
				snapshotsInFlight.decrementAndGet();
			}
		}));
	}

	private void answerSnapshot(Response response, String token, Map<String, Object> sentSnapshot, String sentHash,
		long bankUpload, String bankSha, String bankAccount, boolean bankTimed)
	{
		{
			if (!token.equals(plugin.currentLinkToken()))
			{
				bankAnswer(bankUpload, false);
				return;
			}
			int code = response.code();
			plugin.grants.applyServerPolicy(response, token);
			if (code == 403)
			{
				plugin.spooler.spoolOnRevoked(token);
			}
			if (response.isSuccessful())
			{
				boolean stored = storedAnswer(EventQueue.readBody(response));
				if (stored)
				{
					acceptedBankToken = token;
					acceptedBankAccount = bankAccount;
					acceptedBankSha = bankSha;
					acceptedBankTimed = bankTimed;
				}
				else
				{
					forgetQueuedBank(bankSha);
				}
				bankAnswer(bankUpload, stored);
				onUploadAccepted(sentHash);
				Object gv = sentSnapshot.get("game_vars");
				if (gv instanceof Map)
				{
					plugin.snapshots.lastGameVarsSentMs = System.currentTimeMillis();
				}
			}
			else
			{
				snapshotRetryPending = true;
				applyRateLimitBackoff(response.header("Retry-After"));
				forgetQueuedBank(bankSha);
				bankAnswer(bankUpload, false);
			}
			log.debug("OSRS BiS sync response: {}", code);
		}
	}

	private void bankAnswer(long upload, boolean stored)
	{
		Runnable r = () ->
		{
			answeredUploads.put(upload, stored);
			plugin.bankVisit.snapshotAnswer(upload, stored);
		};
		plugin.onClientThread(r);
	}

	private void forgetQueuedBank(String sha)
	{
		if (sha != null && sha.equals(queuedBankSha))
		{
			queuedBankSha = null;
		}
	}

	private void onUploadAccepted(String hash)
	{
		snapshotRetryPending = false;
		lastUploadedHash = hash;
		plugin.events.healthLastSnapshotUploadMs.set(System.currentTimeMillis());
		backoffUntilMillis = 0L;
		nextBackoffMillis = BACKOFF_START_MILLIS;
	}

	private void applyRateLimitBackoff(String retryAfterHeader)
	{
		long now = System.currentTimeMillis();
		Long retryAfterSeconds = parseRetryAfterSeconds(retryAfterHeader);
		if (retryAfterSeconds != null)
		{
			long capped = Math.min(retryAfterSeconds, RETRY_AFTER_CAP_SECONDS);
			backoffUntilMillis = now + capped * 1000L;
			return;
		}
		long wait = Math.min(nextBackoffMillis, BACKOFF_CAP_MILLIS);
		backoffUntilMillis = now + wait;
		nextBackoffMillis = Math.min(nextBackoffMillis * 2, BACKOFF_CAP_MILLIS);
	}

	static Long parseRetryAfterSeconds(String header)
	{
		if (header == null)
		{
			return null;
		}
		try
		{
			long seconds = Long.parseLong(header.trim());
			return seconds < 0 ? null : seconds;
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}

	void syncTask()
	{
		if (plugin.clientClosing || plugin.client.getGameState() != GameState.LOGGED_IN || plugin.client.getLocalPlayer() == null)
		{
			return;
		}
		String token = plugin.validLinkToken();
		if (token == null) return;
		plugin.session.lastKeyboardIdleTicks = plugin.client.getKeyboardIdleTicks();
		plugin.session.lastMouseIdleTicks = plugin.client.getMouseIdleTicks();
		if (plugin.death.deathPending != null && plugin.client.getTickCount() - plugin.death.deathPending.tick >= Death.DEATH_SETTLE_TICKS)
		{
			plugin.death.resolveDeathPendingViaLiveContainers();
		}
		if (!plugin.loginSettled())
		{
			return;
		}
		plugin.refreshProfileType();
		Map<String, Object> snapshot = plugin.snapshots.buildSnapshot();
		String hash = keepBuilt(snapshot);

		boolean newLogin = plugin.session.trackSessionStart();

		long now = System.currentTimeMillis();
		if (now < backoffUntilMillis)
		{
			return;
		}
		if (newLogin)
		{
			lastSendMillis = now;
			postSnapshot(token, snapshot);
			return;
		}
		long interval = uploadIntervalMillis();
		if (interval < minUploadIntervalMillis && snapshotsInFlight.get() > 0) return;
		if (hash.equals(lastUploadedHash) && (snapshot.containsKey("game_vars") || snapshotRetryPending))
		{
			if (now - lastSendMillis < interval) return;
			lastSendMillis = now;
			postSnapshot(token, snapshot);
			return;
		}
		if (hash.equals(lastUploadedHash))
		{
			if (!plugin.grants.dropRecordingEnabled() && !plugin.grants.captureEnabled()
				|| now - lastSendMillis < SnapshotUploader.DROP_RECORDING_POLICY_HEARTBEAT_MILLIS)
			{
				return;
			}
			lastSendMillis = now;
			postSnapshot(token, snapshot);
			return;
		}
		if (now - lastSendMillis < interval)
		{
			return;
		}
		lastSendMillis = now;
		postSnapshot(token, snapshot);
	}
}
