package com.osrsbestinslot.export;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import okhttp3.MultipartBody;
import okhttp3.Response;

@RequiredArgsConstructor
final class ServerGrants
{
	private final AccountConnectPlugin plugin;

	volatile String pluginInventoryGrantToken;
	volatile String collectionGrantAccount;
	volatile boolean collectionAccountRequired;

	boolean collectionAccountMatches()
	{
		if (!collectionAccountRequired) return true;
		return collectionGrantAccount != null && captureAccountMatches(collectionGrantAccount);
	}

	private long lastPluginInventoryMs;
	static final long PLUGIN_INVENTORY_INTERVAL_MS = 15 * 60 * 1000L;

	Map<String, Object> pluginInventoryBlock(long now)
	{
		if (!collectionAccountRequired || !collectionAccountMatches() || !plugin.currentLinkToken().equals(pluginInventoryGrantToken) || plugin.pluginManager == null
			|| now - lastPluginInventoryMs < PLUGIN_INVENTORY_INTERVAL_MS) return null;
		Map<String, Object> result = PluginInventoryCapture.read(plugin.pluginManager, now);
		if (result != null) lastPluginInventoryMs = now;
		return result;
	}

	volatile String gameplayGrantToken;
	volatile long gameplayGrantEpoch;

	private boolean granted(String grantToken)
	{
		String token = plugin.currentLinkToken();
		return token != null && token.matches("[a-f0-9]{32}") && token.equals(grantToken);
	}

	boolean gameplayGranted()
	{
		return granted(gameplayGrantToken) && collectionAccountMatches();
	}

	volatile String progressGrantToken;
	volatile long progressGrantEpoch;

	boolean progressGranted()
	{
		return granted(progressGrantToken) && collectionAccountMatches();
	}

	private volatile String killDetailGrantToken;

	boolean killDetailGranted()
	{
		return granted(killDetailGrantToken) && collectionAccountMatches();
	}

	private volatile String killContextGrantToken;

	boolean killContextGranted()
	{
		return granted(killContextGrantToken) && collectionAccountMatches() && plugin.activityLogActive();
	}

	volatile String verificationGrantToken;
	volatile String verificationFramesGrantToken;

	boolean verificationGranted()
	{
		return granted(verificationGrantToken) && plugin.activityLogActive();
	}

	boolean verificationFramesEnabled()
	{
		return verificationGranted() && plugin.currentLinkToken().equals(verificationFramesGrantToken);
	}

	boolean fullWindowCaptureAllowed()
	{
		return verificationFramesEnabled() && extendedCaptureEnabled();
	}

	void clearCollectionGrants()
	{
		collectionGrantAccount = null;
		pluginInventoryGrantToken = null;
		clearVerificationGrant();
	}

	void clearGameplayGrants()
	{
		progressGrantToken = null;
		progressGrantEpoch++;
		gameplayGrantToken = null;
		gameplayGrantEpoch++;
	}

	void clearVerificationGrant()
	{
		verificationGrantToken = null;
		verificationFramesGrantToken = null;
		plugin.verificationEpoch.incrementAndGet();
		plugin.verificationProbe.reset();
		plugin.eventVerification.reset();
		plugin.verificationDiscovery.reset();
		plugin.lastSnapshotCapturedAtMs = 0;
	}

	volatile boolean serverScreenshotsDisabled;

	volatile boolean serverStoreToolsEnabled;

	volatile boolean serverGameVarsEnabled;
	volatile String broadCaptureToken;

	static boolean storeToolsDevOverride()
	{
		return devOverride("osrsbis.storetools");
	}

	private static boolean devOverride(String property)
	{
		String v = System.getProperty(property);
		return v != null && ("on".equals(v) || "true".equals(v) || "1".equals(v));
	}

	boolean storeToolsEnabled()
	{
		return ((serverStoreToolsEnabled && configuredForGrantApi()) || storeToolsDevOverride()) && plugin.uploadAllowed();
	}

	static final String OFFICIAL_API_BASE = "https://www.osrsbestinslot.com/wp-json/osrsbis/v1";
	String grantApiBase = OFFICIAL_API_BASE;
	private volatile String extendedCaptureGrantToken;
	private volatile String extendedCaptureGrantAccount;

	private boolean onGrantApi(String url)
	{
		String base = grantApiBase.replaceAll("/+$", "");
		String u = url == null ? "" : url.trim().replaceAll("/+$", "");
		return u.equals(base) || u.startsWith(base + "/");
	}

	private boolean configuredForGrantApi()
	{
		return plugin.config != null && onGrantApi(plugin.config.apiBaseUrl());
	}

	void clearExtendedCaptureGrant()
	{
		extendedCaptureGrantToken = null;
		extendedCaptureGrantAccount = null;
	}

	void setExtendedCapture(String token, String account)
	{
		extendedCaptureGrantToken = token;
		extendedCaptureGrantAccount = account;
	}

	boolean extendedCaptureEnabled()
	{
		return accountGrant(extendedCaptureGrantToken, extendedCaptureGrantAccount);
	}

	private boolean accountGrant(String token, String account)
	{
		return token != null && account != null && plugin.uploadAllowed() && configuredForGrantApi()
			&& token.equals(plugin.currentLinkToken()) && captureAccountMatches(account);
	}

	volatile String accountCaptureGrant;

	boolean accountCaptureEnabled()
	{
		String g = accountCaptureGrant;
		int i = g == null ? -1 : g.indexOf(':');
		return i > 0 && accountGrant(g.substring(0, i), g.substring(i + 1)) && broadCaptureEnabled();
	}

	volatile String fastCaptureGrant;
	volatile List<String> accountCaptureSaved = Collections.emptyList();
	volatile boolean uploadsPaused;

	boolean fastCaptureEnabled()
	{
		String g = fastCaptureGrant;
		return g != null && g.equals(accountCaptureGrant) && accountCaptureEnabled();
	}

	boolean saved(String part)
	{
		List<String> s = accountCaptureSaved;
		return !s.isEmpty() && s.get(0).equals(accountCaptureGrant) && s.indexOf(part) > 0;
	}

	boolean captureEnabled()
	{
		return extendedCaptureEnabled();
	}


	boolean captureAccountMatches(String account)
	{
		if (!Objects.equals(account, plugin.activeHash)) return false;
		long live = plugin.client == null ? -1L : plugin.client.getAccountHash();
		return live == -1L || Objects.equals(account, Long.toString(live));
	}

	static MultipartBody withMediaAccount(MultipartBody original, String account)
	{
		MultipartBody.Builder builder = new MultipartBody.Builder().setType(original.type());
		for (MultipartBody.Part part : original.parts()) builder.addPart(part);
		builder.addFormDataPart("account_hash", account == null ? "" : account);
		return builder.build();
	}
	volatile String eventQueueGrantToken;
	volatile String eventQueueScope;
	volatile String bankJournalGrantToken;
	volatile String ownJournalGrantToken;

	boolean screenshotsEnabled()
	{
		return extendedCaptureEnabled() && !serverScreenshotsDisabled;
	}

	volatile boolean serverClipsDisabled;

	volatile boolean serverDropRecordingEnabled;

	boolean dropRecordingEnabled()
	{
		return (extendedCaptureEnabled() && storeToolsEnabled() && serverDropRecordingEnabled
			&& (!serverClipsDisabled || dropRecordingDevOverride()));
	}

	static boolean dropRecordingDevOverride()
	{
		return devOverride("osrsbis.droprecording");
	}

	boolean shopRecordingEnabled()
	{
		return extendedCaptureEnabled() && !serverClipsDisabled;
	}

	boolean broadCaptureEnabled()
	{
		return serverGameVarsEnabled && broadCaptureToken != null
			&& broadCaptureToken.equals(plugin.currentLinkToken()) && collectionAccountMatches();
	}

	void setBroadCaptureGrant(String token, boolean enabled)
	{
		broadCaptureToken = enabled ? token : null;
		serverGameVarsEnabled = enabled;
		if (!enabled)
		{
			plugin.snapshots.lastGameVarsSentMs = 0;
			Map<String, Object> cached = plugin.uploader.lastBuiltSnapshot;
			if (cached != null)
			{
				Map<String, Object> clean = new LinkedHashMap<>(cached);
				SnapshotUploader.stripBroadCapture(clean);
				plugin.uploader.lastBuiltSnapshot = clean;
				plugin.uploader.lastBuiltHash = plugin.snapshots.canonicalHash(clean);
			}
		}
	}

	void applyServerPolicy(Response response)
	{
		applyServerPolicy(response, plugin.currentLinkToken());
	}

	static Boolean policyFlag(Response response, String name)
	{
		return flagValue(response.header(name));
	}

	static Boolean flagValue(String v)
	{
		v = v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
		if (v.equals("on") || v.equals("enabled") || v.equals("true") || v.equals("1")) return Boolean.TRUE;
		if (v.equals("off") || v.equals("disabled") || v.equals("false") || v.equals("0")) return Boolean.FALSE;
		return null;
	}

	static boolean offValue(String v)
	{
		v = v.trim().toLowerCase(Locale.ROOT);
		return v.equals("off") || v.equals("disabled") || v.equals("false");
	}

	static String grantFor(Response response, String name, String sentToken)
	{
		String v = response.header(name);
		return response.isSuccessful() && v != null && "on".equalsIgnoreCase(v.trim()) ? sentToken : null;
	}

	void applyServerPolicy(Response response, String sentToken)
	{
		if (sentToken == null || !sentToken.equals(plugin.currentLinkToken())) return;
		if (response.code() == 429 || response.code() >= 500) return;
		String collectionAccount = response.header("X-Collection-Account");
		if (collectionAccount != null) collectionAccountRequired = true;
		if (collectionAccountRequired) collectionGrantAccount = response.isSuccessful()
			&& collectionAccount != null && collectionAccount.matches("-?[0-9]{1,19}") ? collectionAccount : null;
		String queueScope = response.header("X-Event-Queue");
		if (response.isSuccessful() && ("ge-v1".equals(queueScope) || "own-history-v1".equals(queueScope)))
		{
			eventQueueScope = queueScope;
			eventQueueGrantToken = sentToken;
		}
		else { eventQueueGrantToken = null; eventQueueScope = null; }

		String gameplayGrant = grantFor(response, "X-Own-Gameplay", sentToken);
		if (!Objects.equals(gameplayGrant, gameplayGrantToken)) gameplayGrantEpoch++;
		gameplayGrantToken = gameplayGrant;

		String progress = response.header("X-Account-Progress");
		if (progress != null && sentToken.equals(plugin.currentLinkToken()))
		{
			String grant = "on".equalsIgnoreCase(progress.trim()) && response.isSuccessful() ? sentToken : null;
			if (!Objects.equals(grant, progressGrantToken))
			{
				progressGrantEpoch++;
			}
			progressGrantToken = grant;
		}
		if (response.code() == 403 && sentToken.equals(progressGrantToken)) clearGameplayGrants();
		String contextGrant = grantFor(response, "X-Kill-Context", sentToken);
		if (!Objects.equals(contextGrant, killContextGrantToken))
		{
			plugin.slayerTasks.reset();
			plugin.activityCounters.reset();
		}
		killContextGrantToken = contextGrant;
		String verificationGrant = grantFor(response, "X-Verification", sentToken);
		if (!Objects.equals(verificationGrant, verificationGrantToken))
		{
			plugin.verificationEpoch.incrementAndGet();
			plugin.verificationProbe.reset();
			if (verificationGrant != null) plugin.verificationProbe.occasion("verification_ready", null);
		}
		verificationGrantToken = verificationGrant;
		String frameGrant = verificationGrant != null && "on".equalsIgnoreCase(response.header("X-Verification-Frames", "").trim())
			? sentToken : null;
		if (!Objects.equals(frameGrant, verificationFramesGrantToken)) plugin.verificationEpoch.incrementAndGet();
		verificationFramesGrantToken = frameGrant;
		killDetailGrantToken = grantFor(response, "X-Kill-Detail", sentToken);
		Boolean eventSpool = policyFlag(response, "X-Event-Spool");
		if (eventSpool != null) plugin.spooler.setSpoolGrant(sentToken, eventSpool);

		plugin.bankVisit.bankEvidenceToken = Boolean.TRUE.equals(policyFlag(response, "X-Bank-Evidence")) ? sentToken : null;
		bankJournalGrantToken = response.isSuccessful() && sentToken.equals(plugin.bankVisit.bankEvidenceToken)
			&& !sentToken.equals(plugin.spooler.spoolGrantToken) && "event-id-v1".equals(response.header("X-Bank-Receipt"))
			? sentToken : null;
		ownJournalGrantToken = response.isSuccessful() && !sentToken.equals(plugin.spooler.spoolGrantToken)
			&& PublicBankProtocol.OWN_SCOPE.equals(response.header("X-Event-Receipt")) ? sentToken : null;

		boolean previouslyGranted = captureEnabled();
		boolean official = configuredForGrantApi() && onGrantApi(response.request().url().toString());
		String captureAccount = official && response.isSuccessful()
			&& "on".equalsIgnoreCase(response.header("X-Account-Capture", "").trim())
			? response.header("X-Account-Capture-Account", "").trim() : "";
		String capture = captureAccount.matches("-?[0-9]{1,19}") ? sentToken + ":" + captureAccount : null;
		boolean sameGrant = capture != null && capture.equals(accountCaptureGrant);
		accountCaptureGrant = capture;
		fastCaptureGrant = capture != null && "on".equalsIgnoreCase(response.header("X-Fast-Capture", "").trim()) ? capture : null;
		String saved = response.header("X-Account-Capture-Saved");
		if (!sameGrant || saved != null)
		{
			List<String> parts = new ArrayList<>();
			if (capture != null) parts.add(capture);
			for (String p : saved == null ? new String[0] : saved.split(",")) parts.add(p.trim().toLowerCase(Locale.ROOT));
			accountCaptureSaved = parts;
		}
		if (!official)
		{
			clearExtendedCaptureGrant();
		}
		else if (response.isSuccessful())
		{
			String captureHeader = response.header("X-Extended-Capture");
			String accountHeader = response.header("X-Extended-Capture-Account");
			if ("on".equalsIgnoreCase(captureHeader == null ? "" : captureHeader.trim())
				&& accountHeader != null && accountHeader.trim().matches("-?[0-9]{1,19}"))
			{
				setExtendedCapture(sentToken, accountHeader.trim());
			}
			else
			{
				clearExtendedCaptureGrant();
			}
		}
		else if (response.code() >= 400 && response.code() < 500 && response.code() != 429)
		{
			clearExtendedCaptureGrant();
		}
		if (response.header("X-Screenshots") != null)
		{
			serverScreenshotsDisabled = offValue(response.header("X-Screenshots"));
		}
		if (response.header("X-Store-Tools") != null)
		{
			serverStoreToolsEnabled = Boolean.TRUE.equals(policyFlag(response, "X-Store-Tools"));
			if (!serverStoreToolsEnabled) plugin.store.removeResetTimer();
		}
		if (previouslyGranted && !captureEnabled())
		{
			plugin.clips.stopShopRecording(false);
			plugin.store.removeResetTimer();
		}


		String inventoryGrant = grantFor(response, "X-Plugin-Inventory", sentToken);
		if (!Objects.equals(pluginInventoryGrantToken, inventoryGrant)) lastPluginInventoryMs = 0;
		pluginInventoryGrantToken = inventoryGrant;
		setBroadCaptureGrant(sentToken, response.isSuccessful() && Boolean.TRUE.equals(policyFlag(response, "X-Broad-Capture")));
		if (response.header("X-Clips") != null)
		{
			serverClipsDisabled = offValue(response.header("X-Clips"));
		}

		String dropRecording = response.header("X-Drop-Recording");
		if (dropRecording != null)
		{
			serverDropRecordingEnabled = Boolean.TRUE.equals(flagValue(dropRecording));
		}
		plugin.dropRecorder.onDropRecordingCapabilityChanged();

		boolean paused = false;
		String uploadsEnabled = response.header("X-Uploads-Enabled");
		if (uploadsEnabled != null)
		{
			String v = uploadsEnabled.trim().toLowerCase(Locale.ROOT);
			paused = "false".equals(v) || "0".equals(v) || "off".equals(v);
			plugin.spooler.spoolReplayPaused = paused;
			uploadsPaused = paused;
		}

		String interval = response.header("X-Sync-Interval");
		if (paused)
		{
			plugin.uploader.minUploadIntervalMillis = 600_000L;
		}
		else if (interval != null)
		{
			try
			{
				long s = Long.parseLong(interval.trim());
				plugin.uploader.minUploadIntervalMillis = Math.max(5L, Math.min(s, 600L)) * 1000L;
			}
			catch (NumberFormatException ignored)
			{
			}
		}
		plugin.outbox.pumpPublicOutbox();
	}
}
