package com.osrsbestinslot.export;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.GameState;
import net.runelite.api.Player;
import net.runelite.client.events.ClientShutdown;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

@Slf4j
@RequiredArgsConstructor
final class EventQueue
{
	private final AccountConnectPlugin plugin;

	final List<Map<String, Object>> pendingEvents =
		Collections.synchronizedList(new ArrayList<>());
	static final int MAX_PENDING_EVENTS = 500;
	static final String EVENT_TOKEN_FP = "__upload_token_fp";
	static final String EVENT_QUEUE = "__upload_queue_v1";
	static final String EVENT_PUBLIC_BANK = "__public_bank_receipt";
	static final String EVENT_PUBLIC_OUTBOX = "__public_outbox_context";
	static final String EVENT_PUBLIC_VOLATILE = "__public_outbox_volatile";

	static final int EVENT_BATCH_MAX_EVENTS = 100;
	static final long EVENT_BATCH_MAX_BYTES = 256L * 1024L;
	private final long healthProcessStartedAtMs = System.currentTimeMillis();
	private final AtomicLong healthEventsQueued = new AtomicLong();
	private final AtomicLong healthEventsSent = new AtomicLong();
	final AtomicLong healthEventsLost = new AtomicLong();
	final QueueUploadHealth queueUploadHealth = new QueueUploadHealth();
	private final AtomicLongArray healthOverflowByClass = new AtomicLongArray(3);
	final AtomicLong healthDropSegmentsSent = new AtomicLong();
	final AtomicLong healthDropSegmentsRefused = new AtomicLong();
	final AtomicLong healthDropSegmentsLost = new AtomicLong();
	final AtomicLong healthDropFramesRejected = new AtomicLong();
	final AtomicLong healthLastEventUploadMs = new AtomicLong();
	final AtomicLong healthLastMediaUploadMs = new AtomicLong();
	final AtomicLong healthLastSnapshotUploadMs = new AtomicLong();

	static final long EVENT_RETRY_BASE_BACKOFF_MS = 5_000L;
	static final long EVENT_RETRY_MAX_BACKOFF_MS = 300_000L;
	volatile boolean eventPostInFlight;
	volatile long eventRetryBackoffMs;
	volatile long queueRetryBackoffMs;
	volatile long queueRetryBackoffUntilMs;
	volatile long eventRetryBackoffUntilMs;

	static final long EVENT_UPLOAD_INTERVAL_MS = 60_000L;
	long eventUploadIntervalMs = EVENT_UPLOAD_INTERVAL_MS;
	volatile long lastEventUploadMs;
	private volatile boolean sendNow;

	private boolean uploadDue()
	{
		if (sendNow || plugin.clientClosing || eventUploadIntervalMs <= 0
			|| plugin.grants.captureEnabled() || plugin.spooler.spoolGrantToken != null
			|| pendingEvents.size() >= EVENT_BATCH_MAX_EVENTS
			|| plugin.nowMs() - lastEventUploadMs >= eventUploadIntervalMs)
		{
			return true;
		}
		int n = 0;
		for (Map<String, Object> ev : pendingEvents)
		{
			Object type = ev.get("type");
			if ("login".equals(type) || "logout".equals(type)) return true;
			if (++n >= EVENT_BATCH_MAX_EVENTS) break;
		}
		return false;
	}

	private static final long EVENT_COALESCE_MILLIS = 1000L;
	long eventCoalesceMillis = EVENT_COALESCE_MILLIS;
	private final AtomicBoolean flushScheduled = new AtomicBoolean(false);

	String currentEventTokenFingerprint()
	{
		String token = plugin.validLinkToken();
		return token != null ? EventSpool.sha256Hex("event-token:" + token) : null;
	}

	void trimPending()
	{
		while (pendingEvents.size() > MAX_PENDING_EVENTS) evictOneForOverflow();
	}

	void evictOneForOverflow()
	{
		int i = -1;
		for (int j = pendingEvents.size() - 1; j >= 0 && i < 0; j--) if (pendingEvents.get(j).containsKey(SpoolDriver.EVENT_SPOOL_ROW)) i = j;
		for (int j = 0; j < pendingEvents.size() && i < 0; j++)
		{
			Map<String, Object> row = pendingEvents.get(j);
			if (!journaled(row) && EventPriority.rowClass(row) == EventPriority.P2 && !Boolean.TRUE.equals(row.get(EventPriority.FRAME_BOUND))) i = j;
		}
		for (int j = pendingEvents.size() - 1; j >= 0 && i < 0; j--) if (journaled(pendingEvents.get(j))) i = j;
		Map<String, Object> gone = pendingEvents.remove(i < 0 ? Math.max(0, EventPriority.evictIndex(pendingEvents)) : i);
		plugin.spooler.spoolReleaseFromMemory(gone);
		if (journaled(gone)) return;
		healthOverflowByClass.incrementAndGet(EventPriority.rowClass(gone));
		healthEventsLost.incrementAndGet();
	}

	private static boolean journaled(Map<String, Object> event)
	{
		return event.containsKey(SpoolDriver.EVENT_SPOOL_ROW) || event.containsKey(EVENT_PUBLIC_OUTBOX) && !Boolean.TRUE.equals(event.get(EVENT_PUBLIC_VOLATILE));
	}

	private boolean stampedForAnotherAccount(Object stampedHash, Object stampedRsn)
	{
		if (stampedHash == null || plugin.client == null || plugin.client.getGameState() != GameState.LOGGED_IN)
		{
			return false;
		}
		long live = plugin.client.getAccountHash();
		if (live != -1L)
		{
			return !String.valueOf(stampedHash).equals(Long.toString(live));
		}
		Player self = plugin.client.getLocalPlayer();
		String name = self == null ? null : self.getName();
		return name != null && stampedRsn != null && !name.equals(stampedRsn);
	}

	void emitEvent(String type, Map<String, Object> fields)
	{
		emitEventBound(type, fields, currentEventTokenFingerprint());
		if (plugin.grants.verificationGranted() && !EventVerification.TYPES.contains(type) && !"kill_context".equals(type))
			plugin.verificationProbe.occasion(type, fields);
	}

	void emitEventBound(String type, Map<String, Object> fields, String tokenFingerprint)
	{
		if (("verification".equals(type) || "verification_discovery".equals(type)) && !plugin.grants.verificationGranted()) return;
		if (!PublicTransport.allowsEvent(type, plugin.grants.captureEnabled())) return;
		String liveFingerprint = currentEventTokenFingerprint();
		if (tokenFingerprint == null || !tokenFingerprint.equals(liveFingerprint))
		{
			if (tokenFingerprint != null)
			{
				healthEventsLost.incrementAndGet();
			}
			return;
		}
		Map<String, Object> ev = Fields.of("type", type, "ts", System.currentTimeMillis());
		ev.put(EVENT_TOKEN_FP, tokenFingerprint);
		if (plugin.activeHash != null)
		{
			ev.put("account_hash", plugin.activeHash);
		}
		if (plugin.activeRsn != null)
		{
			ev.put("rsn", plugin.activeRsn);
		}
		String profile = plugin.activeProfileType;
		if (profile != null)
		{
			ev.put("profile_type", profile);
		}
		if (fields != null)
		{
			ev.putAll(fields);
		}
		if (stampedForAnotherAccount(ev.get("account_hash"), ev.get("rsn")))
		{
			healthEventsLost.incrementAndGet();
			return;
		}
		String eventId = EventSpool.newEventId();
		ev.put("event_id", eventId);
		ev.remove("observation_context");
		String contextOwner = Objects.equals(plugin.activeHash, ev.get("account_hash"))
			&& Objects.equals(plugin.activeProfileType, ev.get("profile_type")) ? observationOwner() : null;
		Map<String,Object> context = plugin.eventObservationContext.event(contextOwner, AccountConnectPlugin.PLUGIN_VERSION,
			((Number)ev.get("ts")).longValue());
		if (context != null) ev.put("observation_context", context);
		boolean verifyAccount = plugin.grants.verificationGranted() && plugin.client != null && plugin.activeHash != null && plugin.client.getAccountHash() != -1L
			&& plugin.activeHash.equals(Long.toString(plugin.client.getAccountHash()));
		if (verifyAccount)
		{
			plugin.verificationDiscovery.bind(plugin.currentLinkToken(), plugin.activeHash, plugin.verificationEpoch.get());
			if ("activity_counter".equals(type)) plugin.verificationDiscovery.counter(ev, plugin.client.getTickCount());
		}
		boolean eventEvidence = verifyAccount && EventVerification.TYPES.contains(type);
		if (eventEvidence)
		{
			if (plugin.verificationMessage != null && !"verification_discovery".equals(type)) plugin.verificationMessageHandled = true;
			ev.put("verification_tick", plugin.client.getTickCount());
			ev.put("verification_revision", plugin.lastSnapshotCapturedAtMs > 0 ? plugin.lastSnapshotCapturedAtMs : null);
			String text = EventVerification.clean(plugin.verificationMessage);
			if (text != null) ev.put("verification_text", text);
		}
		ev = PublicTransport.event(ev, plugin.grants.captureEnabled());
		if (ev == null) { healthEventsLost.incrementAndGet(); return; }
		if (Boolean.TRUE.equals(fields == null ? null : fields.get(EventPriority.FRAME_BOUND))) ev.put(EventPriority.FRAME_BOUND, true);
		if (eventEvidence && EventVerificationScreen.selectable(type, ev, plugin.verificationMessage))
		{
			EventVerification.Source source = new EventVerification.Source(ev, plugin.currentLinkToken(), plugin.activeHash,
				plugin.verificationEpoch.get(), plugin.client.getTickCount(), plugin.lastSnapshotCapturedAtMs, plugin.verificationMessage);
			source.olderCopies = EventVerificationScreen.chatCopies(plugin.client, source.text).size();
			boolean queued = false;
			plugin.verify.evictExpiredSources();
			if (!plugin.eventVerification.room()) plugin.verify.eventEvidenceUnknown(source, "pending_capacity");
			else if (!plugin.verificationProbe.takeEvent(System.currentTimeMillis()))
			{
				if (plugin.verificationProbe.reportEventBudget()) plugin.verify.eventEvidenceUnknown(source, "event_budget");
			}
			else if (!(queued = plugin.eventVerification.offer(source))) plugin.verify.eventEvidenceUnknown(source, "pending_capacity");
			if ("verification_discovery".equals(type)) plugin.discoveryEvidenceQueued = queued;
		}
		ev.put(EVENT_TOKEN_FP, tokenFingerprint);
		healthEventsQueued.incrementAndGet();
		if (plugin.outbox.capturePublicOutbox(ev))
		{
			plugin.uploader.maybeForceSnapshotForEvent(type, eventId);
			return;
		}
		if (("combat_hit".equals(type) || "combat_npc_end".equals(type) || "own_signal".equals(type)
			|| "own_state".equals(type) || "own_vars".equals(type)) && !plugin.legacyOwnCombatAllowed(type))
		{
			healthEventsLost.incrementAndGet(); return;
		}
		if (!plugin.spooler.spoolCapture(type, ev, eventId))
		{
			synchronized (pendingEvents)
			{
				pendingEvents.add(ev);
				trimPending();
			}
		}
		plugin.uploader.maybeForceSnapshotForEvent(type, eventId);
		scheduleCoalescedFlush();
	}

	void scheduleCoalescedFlush()
	{
		if (plugin.executor == null)
		{
			return;
		}
		if (flushScheduled.compareAndSet(false, true))
		{
			plugin.executor.schedule(() ->
			{
				flushScheduled.set(false);
				flushEvents();
			}, eventCoalesceMillis, TimeUnit.MILLISECONDS);
		}
	}

	void onClientShutdown(ClientShutdown event)
	{
		plugin.clientClosing = true;
		CompletableFuture<Void> done = new CompletableFuture<>();
		finalFlushDone = done;
		finalFlushBatchesLeft.set(FINAL_FLUSH_EXTRA_BATCHES);
		Runnable closeSession = () ->
		{
			if (plugin.client != null && plugin.client.getGameState() == GameState.LOGGED_IN)
			{
				try
				{
					plugin.bankVisit.finishPublicBankClose(true);
					plugin.bankVisit.closeBankVisit("logout", null);
					plugin.bankVisit.endBankSession(false);
				}
				catch (RuntimeException failure)
				{
					log.debug("OSRS BiS bank teardown at client close failed", failure);
				}
				plugin.session.trackLogout("client_close");
			}
			boolean sent = flushEventsNow();
			if (!sent && !eventPostInFlight)
			{
				completeFinalFlush();
			}
		};
		plugin.onClientThread(closeSession);
		event.waitFor(done.handle((v, t) -> null).completeOnTimeout(null, EXIT_FLUSH_WAIT_MS, TimeUnit.MILLISECONDS)
			.thenRun(this::persistPendingEvents));
	}

	static final String EXIT_PENDING_FILE = "pending-events.json";
	static final long EXIT_FLUSH_WAIT_MS = 7_000L;

	private Path exitPendingPath()
	{
		return plugin.spooler.spoolDataRoot().resolve("osrsbis").resolve(EXIT_PENDING_FILE);
	}

	void persistPendingEvents()
	{
		List<Map<String, Object>> taken = new ArrayList<>();
		synchronized (pendingEvents)
		{
			Iterator<Map<String, Object>> it = pendingEvents.iterator();
			while (it.hasNext())
			{
				Map<String, Object> ev = it.next();
				Object id = ev.get("event_id");
				if (ev.containsKey(EVENT_PUBLIC_OUTBOX) || ev.containsKey(SpoolDriver.EVENT_SPOOL_ROW) || !(ev.get(EVENT_TOKEN_FP) instanceof String)
					|| id != null && plugin.spooler.spoolMemoryOwned.containsKey(String.valueOf(id)))
				{
					continue;
				}
				taken.add(ev);
				it.remove();
			}
		}
		if (taken.isEmpty())
		{
			return;
		}
		try
		{
			List<Map<String, Object>> all = readExitPending();
			for (Map<String, Object> ev : taken)
			{
				Map<String, Object> row = new LinkedHashMap<>(ev);
				row.remove(EVENT_QUEUE);
				all.add(row);
			}
			while (all.size() > MAX_PENDING_EVENTS)
			{
				all.remove(0);
				healthEventsLost.incrementAndGet();
			}
			writeRows(plugin.gson, exitPendingPath(), all);
		}
		catch (Throwable t)
		{
			log.debug("OSRS BiS pending events could not be written at exit", t);
			synchronized (pendingEvents)
			{
				pendingEvents.addAll(0, taken);
			}
		}
	}

	void restorePendingEvents()
	{
		try
		{
			String fp = currentEventTokenFingerprint();
			List<Map<String, Object>> all = readExitPending();
			Files.deleteIfExists(exitPendingPath());
			long now = System.currentTimeMillis();
			List<Map<String, Object>> keep = new ArrayList<>();
			for (Map<String, Object> ev : all)
			{
				Object ts = ev.get("ts");
				if (fp != null && fp.equals(ev.get(EVENT_TOKEN_FP)) && ts instanceof Number
					&& now - ((Number) ts).longValue() <= EventSpool.MAX_AGE_MS)
				{
					keep.add(ev);
				}
			}
			if (keep.isEmpty())
			{
				return;
			}
			synchronized (pendingEvents)
			{
				pendingEvents.addAll(0, keep);
				trimPending();
			}
			scheduleCoalescedFlush();
		}
		catch (Throwable t)
		{
			log.debug("OSRS BiS pending events could not be restored", t);
		}
	}

	private List<Map<String, Object>> readExitPending() throws IOException
	{
		return readRows(plugin.gson, exitPendingPath(), EventQueue::wholeNumbers, "OSRS BiS pending events file is unreadable and is dropped");
	}

	@SuppressWarnings("unchecked")
	static List<Map<String, Object>> readRows(Gson gson, Path file, UnaryOperator<Object> copy, String unreadable) throws IOException
	{
		List<Map<String, Object>> rows = new ArrayList<>();
		if (gson == null || !Files.exists(file))
		{
			return rows;
		}
		try
		{
			Object parsed = gson.fromJson(new String(Files.readAllBytes(file), StandardCharsets.UTF_8), Object.class);
			if (parsed instanceof List)
			{
				for (Object row : (List<?>) parsed)
				{
					if (row instanceof Map) rows.add((Map<String, Object>) copy.apply(row));
				}
			}
		}
		catch (RuntimeException e)
		{
			log.debug(unreadable, e);
		}
		return rows;
	}

	static void writeRows(Gson gson, Path file, Object value) throws IOException
	{
		Files.createDirectories(file.getParent());
		Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
		Files.write(tmp, gson.toJson(value).getBytes(StandardCharsets.UTF_8));
		Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
	}

	static Object wholeNumbers(Object v)
	{
		if (v instanceof Double)
		{
			double d = (Double) v;
			return d == Math.rint(d) && Math.abs(d) <= 9_007_199_254_740_992d ? (Object) (long) d : v;
		}
		if (v instanceof Map)
		{
			Map<String, Object> out = new LinkedHashMap<>();
			for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet())
			{
				out.put(String.valueOf(e.getKey()), wholeNumbers(e.getValue()));
			}
			return out;
		}
		if (v instanceof List)
		{
			List<Object> out = new ArrayList<>();
			for (Object o : (List<?>) v)
			{
				out.add(wholeNumbers(o));
			}
			return out;
		}
		return v;
	}

	void completeFinalFlush()
	{
		CompletableFuture<Void> f = finalFlushDone;
		if (f == null || f.isDone())
		{
			return;
		}
		if (plugin.clientClosing && finalFlushBatchesLeft.getAndDecrement() > 0 && plugin.spooler.onSpoolThread(() ->
		{
			boolean before = eventPostInFlight;
			flushEvents();
			if (before || !eventPostInFlight)
			{
				completeFinalFlush();
			}
		}))
		{
			return;
		}
		f.complete(null);
	}

	static final int FINAL_FLUSH_EXTRA_BATCHES = 3;
	private final AtomicInteger finalFlushBatchesLeft = new AtomicInteger();

	volatile CompletableFuture<Void> finalFlushDone;

	boolean flushEventsNow()
	{
		eventRetryBackoffUntilMs = 0L;
		queueRetryBackoffUntilMs = 0L;
		boolean before = eventPostInFlight;
		sendNow = true;
		try
		{
			flushEvents();
		}
		finally
		{
			sendNow = false;
		}
		return !before && eventPostInFlight;
	}

	private String observationOwner()
	{
		String fp = currentEventTokenFingerprint();
		if (!plugin.session.sessionActive || fp == null || plugin.activeHash == null || "-1".equals(plugin.activeHash)
			|| plugin.activeProfileType == null || "UNKNOWN".equals(plugin.activeProfileType)
			|| plugin.configManager == null || plugin.configManager.getProfile() == null) return null;
		return fp + ":" + plugin.activeHash + ":" + plugin.activeProfileType + ":" + plugin.session.sessionStartMillis
			+ ":" + plugin.configManager.getProfile().getId();
	}

	void refreshEventObservationContext()
	{
		String owner = observationOwner();
		if (owner == null || plugin.client == null || plugin.client.getGameState() != GameState.LOGGED_IN
			|| plugin.client.getLocalPlayer() == null || !Long.toString(plugin.client.getAccountHash()).equals(plugin.activeHash))
		{
			plugin.eventObservationContext.clear(); return;
		}
		Integer raw = AccountProgressCapture.bit(plugin.client, plugin.client.getVarps(), SnapshotBuilder.ACCOUNT_TYPE_VARBIT);
		plugin.eventObservationContext.observe(owner, raw == null ? null : SnapshotBuilder.accountTypeName(raw),
			plugin.client.getTickCount(), System.currentTimeMillis());
	}

	void flushEvents()
	{
		if (!plugin.uploadAllowed())
		{
			return;
		}
		String token = plugin.validLinkToken();
		if (token == null) return;
		String tokenFingerprint = EventSpool.sha256Hex("event-token:" + token);
		List<Map<String, Object>> batch;
		synchronized (pendingEvents)
		{
			if (eventPostInFlight)
			{
				return;
			}
			if (pendingEvents.isEmpty() || !uploadDue())
			{
				return;
			}
			batch = new ArrayList<>();
			Iterator<Map<String, Object>> it = pendingEvents.iterator();
			while (it.hasNext() && batch.size() < EVENT_BATCH_MAX_EVENTS)
			{
				Map<String, Object> ev = it.next();
				Object eid = ev.get("event_id");
				int restaged = plugin.spooler.restaged(ev);
				if (restaged == 1) continue;
				if (restaged == 3)
				{
					it.remove();
					continue;
				}
				if (restaged == 2)
				{
					plugin.spooler.spoolReleaseFromMemory(ev);
					it.remove();
					continue;
				}
				if (!PublicTransport.allowsEvent(String.valueOf(ev.get("type")), plugin.grants.captureEnabled()))
				{
					if (!ev.containsKey(SpoolDriver.EVENT_SPOOL_ROW)) healthEventsLost.incrementAndGet();
					plugin.spooler.spoolReleaseFromMemory(ev);
					it.remove();
					continue;
				}
				Object durableOwner = ev.get(EVENT_PUBLIC_OUTBOX);
				if (durableOwner instanceof PublicEventOutbox.Context)
				{
					PublicEventOutbox.Context current = plugin.outbox.publicSendContext();
					if (current == null) continue;
					if (plugin.outbox.stagedPublicScope(ev) == null) continue;
					if (!current.identity.equals(((PublicEventOutbox.Context) durableOwner).identity))
					{
						if (Boolean.TRUE.equals(ev.get(EVENT_PUBLIC_VOLATILE))) healthEventsLost.incrementAndGet();
						plugin.spooler.spoolReleaseFromMemory(ev);
						it.remove();
						continue;
					}
				}
				Object bound = ev.get(EVENT_TOKEN_FP);
				if (bound == null || tokenFingerprint.equals(bound))
				{
					if (!ev.containsKey(EVENT_QUEUE)) ev.put(EVENT_QUEUE,
						token.equals(plugin.grants.eventQueueGrantToken) && !token.equals(plugin.spooler.spoolGrantToken)
						&& !plugin.spooler.spoolMemoryOwned.containsKey(String.valueOf(eid))
						&& EventQueueProtocol.allows(plugin.grants.eventQueueScope, ev));
					boolean queue = Boolean.TRUE.equals(ev.get(EVENT_QUEUE));
					if (plugin.nowMs() < (queue ? queueRetryBackoffUntilMs : eventRetryBackoffUntilMs)) continue;
					if (!batch.isEmpty() && !Objects.equals(batch.get(0).get(EVENT_QUEUE), ev.get(EVENT_QUEUE))) break;
					if (!batch.isEmpty() && !Objects.equals(PublicOutboxDriver.publicOutboxIdentity(batch.get(0)), PublicOutboxDriver.publicOutboxIdentity(ev))) break;
					if (!batch.isEmpty() && !Objects.equals(batch.get(0).get(EVENT_PUBLIC_VOLATILE), ev.get(EVENT_PUBLIC_VOLATILE))) break;
					if (!batch.isEmpty() && !Objects.equals(batch.get(0).get(EVENT_PUBLIC_BANK), ev.get(EVENT_PUBLIC_BANK))) break;
					batch.add(ev);
				}
				else
				{
					healthEventsLost.incrementAndGet();
					plugin.spooler.spoolReleaseFromMemory(ev);
				}
				it.remove();
			}
			if (batch.isEmpty())
			{
				return;
			}
			eventPostInFlight = true;
			lastEventUploadMs = plugin.nowMs();
		}
		if (PublicOutboxDriver.publicOutboxIdentity(batch.get(0)) != null && !Boolean.TRUE.equals(batch.get(0).get(EVENT_PUBLIC_VOLATILE)))
		{
			final List<Map<String, Object>> selected = batch;
			if (!plugin.spooler.onSpoolThread(() -> plugin.outbox.dispatchPublicOutbox(selected, token))) requeueEvents(selected, 0);
			return;
		}
		dispatchEventBatch(batch, token);
	}

	void dispatchEventBatch(List<Map<String, Object>> batch, String token)
	{
		try
		{
			List<String> encoded = new ArrayList<>(batch.size());
			for (Map<String, Object> queued : batch)
			{
				Map<String, Object> wire = PublicTransport.event(queued, plugin.grants.captureEnabled());
				encoded.add(plugin.gson.toJson(wire));
			}
			boolean queue = Boolean.TRUE.equals(batch.get(0).get(EVENT_QUEUE));
			int kept = fitEventBatch(plugin.gson.toJson(token), encoded, queue);
			if (kept < batch.size())
			{
				List<Map<String, Object>> overflow = new ArrayList<>(batch.subList(kept, batch.size()));
				batch = new ArrayList<>(batch.subList(0, kept));
				synchronized (pendingEvents)
				{
					pendingEvents.addAll(0, overflow);
				}
			}
			Request request = new Request.Builder().url(plugin.apiBase() + "/event-ingest").post(RequestBody.create(AccountConnectPlugin.JSON,
				eventBatchBody(plugin.gson.toJson(token), encoded.subList(0, kept), queue))).build();
			String outboxIdentity = PublicOutboxDriver.publicOutboxIdentity(batch.get(0));
			PublicEventOutbox.Context liveOwner = outboxIdentity == null ? null : plugin.outbox.publicSendContext();
			if (outboxIdentity != null && (liveOwner == null || !outboxIdentity.equals(liveOwner.identity)
				|| plugin.outbox.stagedPublicScope(batch.get(0)) == null))
			{
				requeueEvents(batch, 0);
				return;
			}
			final List<Map<String, Object>> sent = batch;
			plugin.okHttpClient.newCall(request).enqueue(answered(e ->
			{
				log.debug("OSRS BiS event sync failed — requeueing {} events", sent.size(), e);
				requeueEvents(sent, 0);
			}, response -> eventAnswer(sent, token, response)));
		}
		catch (Throwable t)
		{
			log.debug("OSRS BiS event sync could not be dispatched — requeueing {} events", batch.size(), t);
			requeueEvents(batch, 0);
		}
	}

	static Callback answered(Consumer<IOException> failed, Consumer<Response> answer)
	{
		return new Callback()
		{
			@Override
			public void onFailure(Call call, IOException e)
			{
				failed.accept(e);
			}

			@Override
			public void onResponse(Call call, Response response)
			{
				try
				{
					answer.accept(response);
				}
				finally
				{
					response.close();
				}
			}
		};
	}

	private void eventAnswer(List<Map<String, Object>> batch, String sentToken, Response response)
	{
		Object receiptScope = batch.get(0).get(EVENT_PUBLIC_BANK);
		boolean bankReceipt = receiptScope instanceof String;
		if ((Boolean.TRUE.equals(batch.get(0).get(EVENT_QUEUE)) || bankReceipt)
			&& response.code() != 403)
		{
			String queueBody = readBody(response);
			EventQueueProtocol.ReceiptSet parsed = EventQueueProtocol.terminalError(response.code(), queueBody)
				? EventQueueProtocol.ReceiptSet.rejected(batch.size()) : bankReceipt
					? PublicBankProtocol.receipts((String) receiptScope, response.code(), queueBody, batch) : EventQueueProtocol.parseReceipts(queueBody, batch);
			List<EventQueueProtocol.Outcome> receipts = parsed.outcomes;
			queueUploadHealth.response(batch, parsed);
			plugin.outbox.settlePublicOutbox(batch, receipts, sentToken);
			List<Map<String, Object>> retry = new ArrayList<>();
			for (int i = 0; i < batch.size(); i++)
			{
				if (receipts.get(i) == EventQueueProtocol.Outcome.RETRY) retry.add(batch.get(i));
				else if (receipts.get(i) == EventQueueProtocol.Outcome.DURABLE) healthEventsSent.incrementAndGet();
				else healthEventsLost.incrementAndGet();
			}
			if (receipts.contains(EventQueueProtocol.Outcome.DURABLE)) healthLastEventUploadMs.set(System.currentTimeMillis());
			if (!retry.isEmpty())
			{
				requeueEvents(retry, retryAfterMillis(response));
			}
			else
			{
				eventPostInFlight = false;
				completeFinalFlush();
				if (bankReceipt) { eventRetryBackoffMs = 0; eventRetryBackoffUntilMs = 0L; }
				else { queueRetryBackoffMs = 0; queueRetryBackoffUntilMs = 0L; }
				if (!pendingEvents.isEmpty()) scheduleCoalescedFlush();
			}
			return;
		}
		if (response.isSuccessful())
		{
			plugin.spooler.spoolOnMemoryBatchDone(batch, sentToken, readBody(response), response.code());
			healthEventsSent.addAndGet(memoryRows(batch));
			healthLastEventUploadMs.set(System.currentTimeMillis());
			eventPostInFlight = false;
			completeFinalFlush();
			eventRetryBackoffMs = 0;
			eventRetryBackoffUntilMs = 0L;
			if (!pendingEvents.isEmpty())
			{
				scheduleCoalescedFlush();
			}
			return;
		}
		int code = response.code();
		if (code == 404 || code == 408 || code == 429 || code >= 500)
		{
			long retryAfterMs = retryAfterMillis(response);
			log.debug("OSRS BiS event sync HTTP {} — requeueing {} events", code, batch.size());
			requeueEvents(batch, retryAfterMs);
		}
		else
		{
			log.debug("OSRS BiS event sync HTTP {} — dropping {} events (not retryable)",
				code, batch.size());
			healthEventsLost.addAndGet(memoryRows(batch));
			plugin.spooler.spoolOnMemoryBatchDone(batch, sentToken, null, code);
			eventPostInFlight = false;
			completeFinalFlush();
		}
	}

	private static int memoryRows(List<Map<String, Object>> batch)
	{
		int n = 0;
		for (Map<String, Object> ev : batch) if (!ev.containsKey(SpoolDriver.EVENT_SPOOL_ROW)) n++;
		return n;
	}

	void requeueEvents(List<Map<String, Object>> batch, long retryAfterMs)
	{
		synchronized (pendingEvents)
		{
			pendingEvents.addAll(0, batch);
			trimPending();
		}
		boolean queue = !batch.isEmpty() && Boolean.TRUE.equals(batch.get(0).get(EVENT_QUEUE));
		long prior = queue ? queueRetryBackoffMs : eventRetryBackoffMs;
		long next = nextBackoff(prior, retryAfterMs);
		if (queue) { queueRetryBackoffMs = next; queueRetryBackoffUntilMs = plugin.nowMs() + next; }
		else { eventRetryBackoffMs = next; eventRetryBackoffUntilMs = plugin.nowMs() + next; }
		eventPostInFlight = false;
		completeFinalFlush();
	}

	static long nextBackoff(long prior, long retryAfterMs)
	{
		long next = prior <= 0 ? EVENT_RETRY_BASE_BACKOFF_MS : Math.min(prior * 2, EVENT_RETRY_MAX_BACKOFF_MS);
		return retryAfterMs > 0 ? Math.max(next, Math.min(retryAfterMs, EVENT_RETRY_MAX_BACKOFF_MS)) : next;
	}

	static long retryAfterMillis(Response response)
	{
		Long seconds = SnapshotUploader.parseRetryAfterSeconds(response.header("Retry-After"));
		return seconds == null ? 0L
			: Math.min(seconds, EVENT_RETRY_MAX_BACKOFF_MS / 1000L) * 1000L;
	}

	static String readBody(Response response)
	{
		try
		{
			return response.body() == null ? null : response.body().string();
		}
		catch (IOException | RuntimeException e)
		{
			return null;
		}
	}

	static int fitEventBatch(String tokenJson, List<String> encoded, boolean queue)
	{
		long bytes = eventBatchBody(tokenJson, Collections.emptyList(), queue).getBytes(StandardCharsets.UTF_8).length;
		int n = 0;
		for (String e : encoded)
		{
			if (n >= EVENT_BATCH_MAX_EVENTS)
			{
				break;
			}
			long add = e.getBytes(StandardCharsets.UTF_8).length + (n > 0 ? 1 : 0);
			if (n > 0 && bytes + add >= EVENT_BATCH_MAX_BYTES)
			{
				break;
			}
			bytes += add;
			n++;
		}
		return Math.max(n, Math.min(1, encoded.size()));
	}

	static String eventBatchBody(String tokenJson, List<String> encoded, boolean queue)
	{
		StringBuilder sb = new StringBuilder("{\"token\":").append(tokenJson);
		if (queue) sb.append(",\"ack_protocol\":\"queue-v1\",\"schema_version\":1");
		return sb.append(",\"events\":[").append(String.join(",", encoded)).append("]}").toString();
	}

	Map<String, Object> captureHealthSnapshot()
	{
		Map<String, Object> h = Fields.of(
			"process_started_at", healthProcessStartedAtMs / 1000L, "events_queued_total", healthEventsQueued.get(),
			"events_sent_total", healthEventsSent.get(), "events_lost_total", healthEventsLost.get(),
			"events_sent_semantics", "legacy_success_or_queue_ownership_not_archive_total",
			"queue_upload", queueUploadHealth.snapshot(),
			"events_overflow_p0_total", healthOverflowByClass.get(EventPriority.P0),
			"events_overflow_p1_total", healthOverflowByClass.get(EventPriority.P1),
			"events_overflow_p2_total", healthOverflowByClass.get(EventPriority.P2));
		synchronized (pendingEvents)
		{
			h.put("events_pending", pendingEvents.size());
		}
		h.put("event_post_in_flight", eventPostInFlight);
		h.put("drop_segments_uploaded_total", healthDropSegmentsSent.get());
		h.put("drop_segments_refused_total", healthDropSegmentsRefused.get());
		h.put("drop_segments_lost_total", healthDropSegmentsLost.get());
		h.put("drop_frames_rejected_total", healthDropFramesRejected.get());
		h.put("shop_recording_chunks_uploaded_total", plugin.clips.clipChunksSent.get());
		h.put("shop_recording_chunks_lost_total", plugin.clips.clipChunksLost.get());
		long eventAt = healthLastEventUploadMs.get();
		long mediaAt = healthLastMediaUploadMs.get();
		long snapshotAt = healthLastSnapshotUploadMs.get();
		if (eventAt > 0) h.put("last_event_upload_at", eventAt / 1000L);
		if (mediaAt > 0) h.put("last_media_upload_at", mediaAt / 1000L);
		if (snapshotAt > 0) h.put("last_snapshot_upload_at", snapshotAt / 1000L);
		h.put("public_outbox_pending", plugin.outbox.publicOutboxPending);
		h.put("public_outbox_bytes", plugin.outbox.publicOutboxBytes);
		h.put("public_outbox_dropped_total", plugin.outbox.publicOutboxDropped);
		h.put("public_outbox_retired_identities_total", plugin.outbox.publicOutboxPurged);
		h.put("public_outbox_not_durable_total", plugin.outbox.publicOutboxUndurable.get());
		h.put("public_outbox_append_pending", plugin.outbox.publicOutboxWrites.get());
		h.put("public_outbox_oldest_age_ms", plugin.outbox.publicOutboxOldestAgeMs());
		plugin.spooler.addSpoolHealth(h);
		return h;
	}
}
