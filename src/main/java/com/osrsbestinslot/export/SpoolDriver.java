package com.osrsbestinslot.export;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.RuneLite;

@Slf4j
@RequiredArgsConstructor
final class SpoolDriver
{
	final AccountConnectPlugin plugin;

	static final Set<String> SPOOL_ALLOWLIST = Collections.unmodifiableSet(new HashSet<>(
		Arrays.asList("trade", "ge_offer", "ge_progress", "ge_buy", "ge_sell", "ge_cancel", "ge_collect",
			"store_buy", "store_sell", "shop_item_taken", "drop", "pickup", "ground_removed", "bank_session", "login",
			"logout", "world_hop", "drop_recording_clip", "drop_recording_clip_final", "death",
			"bank_visit_open", "bank_visit_manifest_chunk", "bank_visit_close")));
	static final String EVENT_SPOOL_ROW = "__spool_row";

	@RequiredArgsConstructor
	static final class Restaged
	{
		final String identity;
		final long createdMs;
	}

	private final Object spoolStateLock = new Object();
	volatile String spoolGrantToken;
	private volatile String spoolIdentity;
	private String spoolLastToken;
	private String spoolLastAccount;
	volatile boolean spoolReplayPaused;
	volatile long spoolReplayBackoffUntilMs;
	volatile long spoolReplayBackoffMs;
	private final AtomicBoolean spoolPumpQueued = new AtomicBoolean();
	volatile Path spoolDataRootOverride;
	volatile ExecutorService spoolExec;
	final Map<String, String> spoolMemoryOwned = new ConcurrentHashMap<>();
	volatile LongSupplier wallClock = System::currentTimeMillis;
	private final EventSpool.Counters spoolCounters = new EventSpool.Counters();
	private volatile int spoolPendingSnapshot;
	private volatile long spoolBytesSnapshot;
	private volatile long spoolOldestSnapshotMs = -1L;

	PublicEventOutbox spoolJournal;
	boolean spoolDead;

	Path spoolDataRoot()
	{
		Path o = spoolDataRootOverride;
		return o != null ? o : RuneLite.PLUGIN_DATA;
	}

	private PublicEventOutbox spoolAdapter()
	{
		if (spoolJournal == null) spoolJournal = new PublicEventOutbox(spoolDataRoot(), () -> wallClock.getAsLong(), spoolCounters);
		return spoolJournal;
	}

	EventSpool spool()
	{
		PublicEventOutbox s = spoolJournal;
		return s == null ? null : s.journal;
	}

	private Path spoolRoot()
	{
		return spoolDataRoot().resolve("osrsbis").resolve("spool");
	}

	private static boolean validSpoolAccount(String account)
	{
		return account != null && !account.isEmpty() && !"-1".equals(account);
	}

	private ExecutorService spoolExecutor()
	{
		ExecutorService e = spoolExec;
		if (e == null)
		{
			synchronized (spoolStateLock)
			{
				if (spoolExec == null)
				{
					spoolExec = Executors.newSingleThreadExecutor(r ->
					{
						Thread t = new Thread(r, "osrsbis-event-spool");
						t.setDaemon(true);
						return t;
					});
				}
				e = spoolExec;
			}
		}
		return e;
	}

	boolean onSpoolThread(Runnable op)
	{
		try
		{
			spoolExecutor().execute(() ->
			{
				if (spoolDead)
				{
					return;
				}
				try
				{
					op.run();
				}
				catch (Throwable t)
				{
					log.debug("OSRS BiS event spool operation failed", t);
				}
				finally
				{
					refreshSpoolSnapshot();
				}
			});
		}
		catch (RejectedExecutionException e)
		{
			log.debug("OSRS BiS event spool executor is closed", e);
			return false;
		}
		return true;
	}

	void syncSpoolState()
	{
		String token = plugin.uploadAllowed() ? plugin.currentLinkToken() : null;
		String account = plugin.activeHash;
		String purge = null;
		String activate = null;
		synchronized (spoolStateLock)
		{
			if (spoolGrantToken != null && !spoolGrantToken.equals(token))
			{
				spoolGrantToken = null;
			}
			if (spoolLastToken != null)
			{
				boolean tokenChanged = !spoolLastToken.equals(token);
				boolean accountChanged = validSpoolAccount(account) && !spoolLastAccount.equals(account);
				if (tokenChanged || accountChanged)
				{
					purge = EventSpool.identityKey(spoolLastToken, spoolLastAccount);
					spoolLastToken = null;
					spoolLastAccount = null;
				}
			}
			if (token != null && validSpoolAccount(account))
			{
				spoolLastToken = token;
				spoolLastAccount = account;
			}
			String now = token != null && token.equals(spoolGrantToken) && validSpoolAccount(account)
				? EventSpool.identityKey(token, account) : null;
			if (now != null && !now.equals(spoolIdentity))
			{
				activate = now;
			}
			spoolIdentity = now;
		}
		if (purge != null)
		{
			final String id = purge;
			onSpoolThread(() -> purgeIdentityOnSpoolThread(id, false));
		}
		if (activate != null)
		{
			final String id = activate;
			onSpoolThread(() ->
			{
				try
				{
					ensureSpoolInstance(id);
				}
				catch (IOException e)
				{
					log.debug("OSRS BiS event spool could not be opened", e);
				}
			});
		}
	}

	void spoolOnTokenChangedWithoutAccount()
	{
		final Path root = spoolRoot();
		if (!Files.isDirectory(root))
		{
			return;
		}
		onSpoolThread(() -> purgeIdleIdentitiesExcept(null));
	}

	void setSpoolGrant(String sentToken, boolean on)
	{
		if (on)
		{
			synchronized (spoolStateLock)
			{
				spoolGrantToken = sentToken;
			}
			syncSpoolState();
			return;
		}
		spoolRevoke(sentToken);
	}

	void spoolOnRevoked(String sentToken)
	{
		if (sentToken != null && sentToken.equals(plugin.currentLinkToken()))
		{
			spoolRevoke(sentToken);
			plugin.outbox.revokePublicOutbox(sentToken);
		}
	}

	private void spoolRevoke(String token)
	{
		String account = plugin.activeHash;
		synchronized (spoolStateLock)
		{
			spoolGrantToken = null;
			spoolIdentity = null;
		}
		if (token != null && validSpoolAccount(account))
		{
			final String id = EventSpool.identityKey(token, account);
			onSpoolThread(() -> purgeIdentityOnSpoolThread(id, true));
		}
	}

	private boolean ensureSpoolInstance(String id) throws IOException
	{
		if (!id.equals(spoolIdentity))
		{
			return false;
		}
		if (spoolAdapter().isOpen(id))
		{
			return true;
		}
		spoolAdapter().close();
		purgeIdleIdentitiesExcept(id);
		return spoolAdapter().openSpool(id);
	}

	private void purgeIdleIdentitiesExcept(String keep)
	{
		String current = spoolIdentity;
		for (String other : EventSpool.identities(spoolRoot()))
		{
			if (!other.equals(keep) && !other.equals(current))
			{
				purgeIdentityOnSpoolThread(other, false);
			}
		}
	}

	private void forget(String id)
	{
		spoolMemoryOwned.values().removeIf(id::equals);
		synchronized (plugin.events.pendingEvents)
		{
			plugin.events.pendingEvents.removeIf(ev ->
				ev.get(EVENT_SPOOL_ROW) instanceof Restaged && id.equals(((Restaged) ev.get(EVENT_SPOOL_ROW)).identity));
		}
	}

	private void purgeIdentityOnSpoolThread(String id, boolean withdrawn)
	{
		try
		{
			if (id.equals(spoolAdapter().openId))
			{
				spoolJournal.closeOwn();
			}
			forget(id);
			if (spoolAdapter().drop(id, withdrawn))
			{
				spoolCounters.purged.incrementAndGet();
			}
		}
		catch (IOException e)
		{
			log.debug("OSRS BiS event spool purge failed", e);
		}
	}

	private boolean retireIfMarked() throws IOException
	{
		EventSpool spool = spool();
		if (spool == null || !spool.purgeRequested())
		{
			return false;
		}
		String id = spoolJournal.openId;
		Path dir = spool.dir();
		spoolJournal.closeOwn();
		synchronized (spoolStateLock)
		{
			if (id.equals(spoolIdentity))
			{
				spoolGrantToken = null;
				spoolIdentity = null;
			}
		}
		forget(id);
		EventSpool.purgeIfIdle(dir);
		return true;
	}

	static final long DURABILITY_GATE_MAX_MS = 3_000L;
	volatile long durabilityGateMaxMs = DURABILITY_GATE_MAX_MS;

	boolean spoolCapture(String type, Map<String, Object> ev, String eventId)
	{
		if (spoolGrantToken == null)
		{
			return false;
		}
		syncSpoolState();
		final String id = spoolIdentity;
		if (id == null)
		{
			return false;
		}
		final boolean durable = SPOOL_ALLOWLIST.contains(type);
		Map<String, Object> wire = new LinkedHashMap<>(ev);
		wire.remove(EventQueue.EVENT_TOKEN_FP);
		final String json = plugin.gson.toJson(wire);
		long nowMs = wallClock.getAsLong();
		Object ts = ev.get("ts");
		final long created = ts instanceof Number ? Math.min(((Number) ts).longValue(), nowMs) : nowMs;
		final AtomicBoolean handed = new AtomicBoolean();
		if (plugin.executor != null)
		{
			plugin.executor.schedule(() ->
			{
				if (handed.compareAndSet(false, true))
				{
					if (durable) spoolCounters.gateTimeout.incrementAndGet();
					stage(ev, eventId, durable ? id : null);
				}
			}, durabilityGateMaxMs, TimeUnit.MILLISECONDS);
		}
		boolean queued = onSpoolThread(() ->
		{
			boolean forced = false;
			try
			{
				forced = durable && ensureSpoolInstance(id) && !retireIfMarked() && spool().append(eventId, type, created, json);
			}
			catch (IOException | RuntimeException e)
			{
				log.debug("OSRS BiS event spool append failed", e);
			}
			if (handed.compareAndSet(false, true))
			{
				if (durable && !forced) spoolCounters.appendFailed.incrementAndGet();
				stage(ev, eventId, forced ? id : null);
			}
		});
		if (!queued && handed.compareAndSet(false, true))
		{
			if (durable) spoolCounters.appendFailed.incrementAndGet();
			stage(ev, eventId, null);
		}
		return true;
	}

	private void stage(Map<String, Object> ev, String eventId, String owner)
	{
		if (owner != null)
		{
			spoolMemoryOwned.put(eventId, owner);
		}
		synchronized (plugin.events.pendingEvents)
		{
			plugin.events.pendingEvents.add(ev);
			plugin.events.trimPending();
		}
		plugin.events.scheduleCoalescedFlush();
	}

	void spoolReleaseFromMemory(Map<String, Object> ev)
	{
		if (ev != null && ev.containsKey(EventQueue.EVENT_PUBLIC_OUTBOX))
			plugin.outbox.publicOutboxMemoryIds.remove(String.valueOf(ev.get("event_id")));
		Object id = ev == null ? null : ev.get("event_id");
		if (id != null)
		{
			spoolMemoryOwned.remove(String.valueOf(id));
		}
	}

	int restaged(Map<String, Object> ev)
	{
		Object tag = ev.get(EVENT_SPOOL_ROW);
		if (!(tag instanceof Restaged))
		{
			return 0;
		}
		Restaged r = (Restaged) tag;
		if (!r.identity.equals(spoolMemoryOwned.get(String.valueOf(ev.get("event_id")))))
		{
			return 3;
		}
		if (wallClock.getAsLong() - r.createdMs > EventSpool.MAX_AGE_MS)
		{
			spoolCounters.replayAgedAtDispatch.incrementAndGet();
			return 2;
		}
		String account = plugin.activeHash;
		return spoolReplayPaused || !r.identity.equals(spoolIdentity) || !validSpoolAccount(account)
			|| !r.identity.equals(EventSpool.identityKey(plugin.currentLinkToken(), account)) ? 1 : 0;
	}

	void spoolOnMemoryBatchDone(List<Map<String, Object>> batch, String sentToken, String body, int code)
	{
		final Map<String, String> spooled = new LinkedHashMap<>();
		for (Map<String, Object> ev : batch)
		{
			Object raw = ev.get("event_id");
			String owner = raw == null ? null : spoolMemoryOwned.get(String.valueOf(raw));
			if (owner != null)
			{
				spooled.put(String.valueOf(raw), owner);
			}
		}
		if (code == 403)
		{
			spoolMemoryOwned.keySet().removeAll(spooled.keySet());
			spoolOnRevoked(sentToken);
			return;
		}
		if (spooled.isEmpty())
		{
			return;
		}
		onSpoolThread(() ->
		{
			spoolMemoryOwned.keySet().removeAll(spooled.keySet());
			settleOnSpoolThread(spooled, code, body);
		});
	}

	private void settleOnSpoolThread(Map<String, String> sent, int code, String body)
	{
		EventSpool spool = spool();
		if (spool == null)
		{
			return;
		}
		List<String> mine = new ArrayList<>();
		for (Map.Entry<String, String> e : sent.entrySet())
		{
			if (e.getValue().equals(spoolJournal.openId) && spool.get(e.getKey()) != null)
			{
				mine.add(e.getKey());
			}
		}
		if (mine.isEmpty())
		{
			return;
		}
		try
		{
			if (code >= 200 && code < 300)
			{
				Map<String, String> results = PublicBankProtocol.results(body, false);
				List<String> ack = new ArrayList<>();
				int filtered = 0;
				if (results != null)
				{
					for (String eid : mine)
					{
						String status = results.get(eid);
						if (status != null)
						{
							ack.add(eid);
							if ("filtered".equals(status))
							{
								filtered++;
							}
						}
					}
				}
				int done = spool.ack(ack);
				spoolCounters.acked.addAndGet(done);
				spoolCounters.filtered.addAndGet(filtered);
				if (done > 0)
				{
					spoolCounters.lastAckMs.set(System.currentTimeMillis());
				}
				int unacked = mine.size() - ack.size();
				if (unacked > 0)
				{
					spoolCounters.unacked2xx.addAndGet(unacked);
					long next = EventQueue.nextBackoff(spoolReplayBackoffMs, 0L);
					spoolReplayBackoffMs = next;
					spoolReplayBackoffUntilMs = plugin.nowMs() + next;
				}
				else
				{
					spoolReplayBackoffMs = 0L;
					spoolReplayBackoffUntilMs = 0L;
				}
				spool.maybeCompact();
			}
			else if (code >= 400 && code != 403)
			{
				spool.quarantine(mine);
			}
		}
		catch (IOException e)
		{
			log.debug("OSRS BiS event spool settle failed", e);
		}
	}

	List<EventSpool.Record> spoolReplayCandidates()
	{
		List<EventSpool.Record> out = new ArrayList<>();
		EventSpool spool = spool();
		if (spool == null)
		{
			return out;
		}
		try
		{
			spool.enforceBoundsNow();
		}
		catch (IOException e)
		{
			log.debug("OSRS BiS event spool age-out failed", e);
			return out;
		}
		for (EventSpool.Record r : spool.pending())
		{
			if (!spoolMemoryOwned.containsKey(r.eventId))
			{
				out.add(r);
			}
		}
		return out;
	}

	void pumpSpool()
	{
		if (spoolGrantToken == null)
		{
			return;
		}
		syncSpoolState();
		final String id = spoolIdentity;
		if (id == null || spoolReplayPaused || plugin.nowMs() < spoolReplayBackoffUntilMs || !spoolPumpQueued.compareAndSet(false, true))
		{
			return;
		}
		if (!onSpoolThread(() ->
		{
			try
			{
				stageFromDisk(id);
			}
			catch (IOException | RuntimeException e)
			{
				log.debug("OSRS BiS event spool recovery failed", e);
			}
			finally
			{
				spoolPumpQueued.set(false);
			}
		}))
		{
			spoolPumpQueued.set(false);
		}
	}

	private void stageFromDisk(String id) throws IOException
	{
		if (!ensureSpoolInstance(id) || retireIfMarked())
		{
			return;
		}
		spool().maybeCompact();
		String fp = plugin.events.currentEventTokenFingerprint();
		if (fp == null || spoolReplayPaused || !id.equals(spoolIdentity))
		{
			return;
		}
		int room;
		synchronized (plugin.events.pendingEvents)
		{
			room = Math.min(EventQueue.EVENT_BATCH_MAX_EVENTS, EventQueue.MAX_PENDING_EVENTS - plugin.events.pendingEvents.size());
		}
		List<String> privacyRejected = new ArrayList<>();
		List<Map<String, Object>> staged = new ArrayList<>();
		for (EventSpool.Record r : spoolReplayCandidates())
		{
			if (staged.size() >= room) break;
			Map<String, Object> row = PublicTransport.event(plugin.gson.fromJson(r.eventJson, Map.class), plugin.grants.captureEnabled());
			if (row == null)
			{
				privacyRejected.add(r.eventId);
				continue;
			}
			row.put(EventQueue.EVENT_TOKEN_FP, fp);
			row.put(EVENT_SPOOL_ROW, new Restaged(id, r.createdMs));
			spoolMemoryOwned.put(r.eventId, id);
			staged.add(row);
		}
		spool().quarantine(privacyRejected);
		if (staged.isEmpty())
		{
			return;
		}
		spoolCounters.replayed.addAndGet(staged.size());
		synchronized (plugin.events.pendingEvents)
		{
			plugin.events.pendingEvents.addAll(staged);
			plugin.events.trimPending();
		}
		plugin.events.scheduleCoalescedFlush();
	}

	private void refreshSpoolSnapshot()
	{
		EventSpool s = spool();
		spoolPendingSnapshot = s == null ? 0 : s.pendingCount();
		spoolBytesSnapshot = s == null ? 0L : s.pendingPayloadBytes();
		spoolOldestSnapshotMs = s == null ? -1L : s.oldestCreatedMs();
	}

	void addSpoolHealth(Map<String, Object> h)
	{
		long oldest = spoolOldestSnapshotMs;
		EventSpool.Counters c = spoolCounters;
		h.putAll(Fields.of("spool_active", spoolIdentity != null, "spool_records_pending", spoolPendingSnapshot,
			"spool_bytes", spoolBytesSnapshot,
			"spool_oldest_age_s", oldest > 0 ? Math.max(0L, (wallClock.getAsLong() - oldest) / 1000L) : 0L,
			"spool_replayed_total", c.replayed.get(), "spool_acked_total", c.acked.get(),
			"spool_dropped_total", c.dropped.get(), "spool_corrupt_total", c.corrupt.get(),
			"spool_quarantined_total", c.quarantined.get(), "spool_filtered_total", c.filtered.get(),
			"spool_unacked_2xx_total", c.unacked2xx.get(), "spool_purged_total", c.purged.get(),
			"spool_append_failed_total", c.appendFailed.get(), "spool_reopen_failed_total", c.reopenFailed.get(),
			"spool_gate_timeout_total", c.gateTimeout.get(), "spool_replay_aged_at_dispatch_total", c.replayAgedAtDispatch.get()));
		long ack = c.lastAckMs.get();
		if (ack > 0)
		{
			h.put("last_spool_ack_at", ack / 1000L);
		}
	}

	void closeSpool()
	{
		plugin.outbox.publicOutboxPaused = true;
		plugin.outbox.endedPublicOwner = null;
		synchronized (spoolStateLock)
		{
			spoolGrantToken = null;
			plugin.outbox.clearJournalGrants();
			spoolIdentity = null;
		}
		if (spoolExec == null)
		{
			return;
		}
		onSpoolThread(() ->
		{
			for (PublicEventOutbox o : new PublicEventOutbox[]{plugin.outbox.publicOutbox, plugin.outbox.publicBankOutbox, plugin.outbox.publicOwnOutbox})
				if (o != null) o.close();
			if (spoolJournal != null) spoolJournal.close();
		});
	}
}
