package com.osrsbestinslot.export;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Player;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.util.Text;
import okhttp3.MultipartBody;
import okhttp3.Response;

@Slf4j
@RequiredArgsConstructor
final class DropRecorder
{
	private final AccountConnectPlugin plugin;

	final DropSessionRecorder dropSession = new DropSessionRecorder();
	volatile DropFrameSegmenter dropSegmenter;
	volatile boolean dropCapturing;
	final FrameSampler sampler = new FrameSampler()
	{
		AccountConnectPlugin plugin()
		{
			return plugin;
		}

		boolean capturing()
		{
			return dropCapturing;
		}

		void frame(byte[] jpeg, long sampledAtMillis)
		{
			acceptDropFrame(jpeg, System.currentTimeMillis());
		}
	};
	volatile DropCaptureRate dropRate;
	final AtomicInteger dropSegmentsSent =
		new AtomicInteger();
	final AtomicInteger dropSegmentsFailed =
		new AtomicInteger();

	@RequiredArgsConstructor
	static final class DropSessionAudit
	{
		final String sessionId;
		final String accountHash;
		final String rsn;
		final String tokenFingerprint;
		final long startedAtMillis;
		final AtomicInteger dropEvents = new AtomicInteger();
		final AtomicInteger removals = new AtomicInteger();
		final AtomicInteger resolvedCounterparties = new AtomicInteger();
		final ConcurrentHashMap<Integer, String> segmentResults = new ConcurrentHashMap<>();
		volatile DropFrameSegmenter segmenter;
		volatile int declaredSegments = -1;
		volatile int declaredDrops = -1;
		volatile int frames;
		volatile int framesRejected;
		volatile boolean truncated;
		volatile boolean recorderComplete;
		volatile int localFailures;
		volatile String recorderReason;
		volatile long endedAtMillis;
		volatile boolean closed;
		volatile boolean finalEmitted;
	}

	final ConcurrentHashMap<String, DropSessionAudit> dropAudits =
		new ConcurrentHashMap<>();
	private final Map<OwnPiles.DroppedGroundItem, int[]> dropPileSeq =
		Collections.synchronizedMap(new LinkedHashMap<>());
	final Map<OwnPiles.DroppedGroundItem, String> dropPileSession =
		Collections.synchronizedMap(new LinkedHashMap<>());
	volatile int pendingDropSeq;
	volatile String pendingDropSessionId;
	private volatile String dropSessionToken;

	static final int DROP_CLIP_FPS = ShopRecorder.CLIP_FPS;

	boolean dropSessionIdentityIntact()
	{
		String bound = dropSessionToken;
		return bound == null || bound.equals(plugin.currentLinkToken());
	}

	void enforceDropSessionTokenIdentity()
	{
		if (dropSessionToken == null || dropSessionIdentityIntact())
		{
			return;
		}
		discardDropSessionOnWithdrawnConsent();
	}

	void onDropActionForRecording()
	{
		if (!plugin.grants.dropRecordingEnabled())
		{
			return;
		}
		long now = System.currentTimeMillis();
		boolean wasActive = dropSession.active();
		boolean inTail = dropSession.stopPending();
		String newId = wasActive ? null : newDropSessionId();
		pendingDropSeq = dropSession.onDropAction(newId, now);
		pendingDropSessionId = dropSession.sessionId();
		if (!wasActive)
		{
			String auditHash = plugin.activeHash;
			String auditRsn = plugin.activeRsn;
			if (plugin.client != null)
			{
				if (auditHash == null)
				{
					auditHash = Long.toString(plugin.client.getAccountHash());
				}
				if (auditRsn == null && plugin.client.getLocalPlayer() != null)
				{
					auditRsn = plugin.client.getLocalPlayer().getName();
				}
			}
			DropSessionAudit audit = new DropSessionAudit(pendingDropSessionId, auditHash, auditRsn,
				plugin.events.currentEventTokenFingerprint(), now);
			dropAudits.put(pendingDropSessionId, audit);
			dropSessionToken = plugin.currentLinkToken();
			startDropCapture();
			audit.segmenter = dropSegmenter;
		}
		markDropMoment(inTail ? DropCaptureRate.Event.TAIL_DROP : DropCaptureRate.Event.DROP_ACTION, now);
	}

	static final int DROP_SESSION_ID_MAX = 24;

	private String newDropSessionId()
	{
		String id = Long.toHexString(System.currentTimeMillis())
			+ Integer.toHexString(ThreadLocalRandom.current().nextInt(1 << 24));
		return id.length() > DROP_SESSION_ID_MAX ? id.substring(0, DROP_SESSION_ID_MAX) : id;
	}

	void startDropCapture()
	{
		if (dropCapturing || !plugin.grants.dropRecordingEnabled())
		{
			return;
		}
		dropSegmenter = new DropFrameSegmenter();
		dropRate = new DropCaptureRate();
		dropSegmentsSent.set(0);
		dropSegmentsFailed.set(0);
		dropCapturing = true;
		sampler.start();
	}

	void acceptDropFrame(byte[] encoded, long nowMillis)
	{
		if (!dropCapturing || !plugin.grants.dropRecordingEnabled())
		{
			return;
		}
		if (!dropSessionIdentityIntact())
		{
			return;
		}
		DropFrameSegmenter seg = dropSegmenter;
		if (seg == null)
		{
			return;
		}
		DropCaptureRate rate = dropRate;
		if (rate != null && rate.offer(encoded, nowMillis) != DropCaptureRate.Decision.KEEP)
		{
			return;
		}
		DropFrameSegmenter.Segment full = seg.add(encoded, nowMillis);
		if (full != null)
		{
			uploadDropSegment(full, dropSession.sessionId());
		}
	}

	void markDropMoment(DropCaptureRate.Event event, long nowMillis)
	{
		DropCaptureRate rate = dropRate;
		DropFrameSegmenter seg = dropSegmenter;
		if (rate == null || seg == null)
		{
			return;
		}
		rate.onEvent(event, nowMillis);
		for (byte[] held : rate.claimPreRoll(nowMillis))
		{
			DropFrameSegmenter.Segment full = seg.add(held, nowMillis);
			if (full != null)
			{
				uploadDropSegment(full, dropSession.sessionId());
			}
		}
	}

	void stopDropCapture(DropSessionRecorder.Outcome outcome, String sessionId, int dropCount,
		long startedAtMillis, String reason)
	{
		if (!dropCapturing)
		{
			return;
		}
		dropCapturing = false;
		sampler.stop();
		DropFrameSegmenter seg = dropSegmenter;
		if (seg == null)
		{
			DropSessionAudit audit = audit(sessionId);
			if (audit != null)
			{
				audit.declaredSegments = 0;
				audit.declaredDrops = dropCount;
				audit.recorderComplete = false;
				audit.recorderReason = reason == null ? "segmenter_missing" : reason;
				audit.localFailures++;
				audit.endedAtMillis = System.currentTimeMillis();
				audit.closed = true;
				maybeEmitFinalDropManifest(sessionId);
			}
			dropSegmenter = null;
			dropRate = null;
			return;
		}
		try
		{
			DropFrameSegmenter.Segment tail = seg.flushRemainder();
			if (tail != null)
			{
				uploadDropSegment(tail, sessionId);
			}
		}
		catch (RuntimeException e)
		{
			dropSegmentsFailed.incrementAndGet();
			plugin.events.healthDropSegmentsLost.incrementAndGet();
			noteDropAuditLocalFailure(sessionId);
			log.debug("OSRS BiS drop tail segment failed to submit", e);
		}
		emitDropSessionManifest(seg, outcome, sessionId, dropCount, startedAtMillis, reason);
		closeDropAudit(seg, outcome, sessionId, dropCount, reason);
		dropSegmenter = null;
		DropCaptureRate done = dropRate;
		dropRate = null;
		if (done != null)
		{
			done.clear();
		}
	}

	private DropSessionAudit audit(String sessionId)
	{
		return sessionId == null ? null : dropAudits.get(sessionId);
	}

	void noteDropAuditEvent(String sessionId)
	{
		DropSessionAudit audit = audit(sessionId);
		if (audit != null)
		{
			audit.dropEvents.incrementAndGet();
		}
	}

	void noteDropAuditRemoval(String sessionId, boolean resolvedCounterparty)
	{
		DropSessionAudit audit = audit(sessionId);
		if (audit != null)
		{
			audit.removals.incrementAndGet();
			if (resolvedCounterparty)
			{
				audit.resolvedCounterparties.incrementAndGet();
			}
		}
	}

	private void noteDropAuditLocalFailure(String sessionId)
	{
		DropSessionAudit audit = audit(sessionId);
		if (audit != null)
		{
			audit.localFailures++;
		}
	}

	private void settleDropAuditSegment(String sessionId, int segmentIndex, String result)
	{
		if (result == null)
		{
			return;
		}
		DropSessionAudit audit = audit(sessionId);
		if (audit != null && audit.segmentResults.putIfAbsent(segmentIndex, result) != null)
		{
			return;
		}
		if ("uploaded".equals(result))
		{
			plugin.events.healthDropSegmentsSent.incrementAndGet();
			plugin.events.healthLastMediaUploadMs.set(System.currentTimeMillis());
		}
		else if ("refused".equals(result))
		{
			plugin.events.healthDropSegmentsRefused.incrementAndGet();
		}
		else
		{
			plugin.events.healthDropSegmentsLost.incrementAndGet();
		}
		if (audit != null)
		{
			maybeEmitFinalDropManifest(sessionId);
			if (audit.finalEmitted && audit.closed && audit.declaredSegments >= 0
				&& audit.segmentResults.size() >= audit.declaredSegments)
			{
				dropAudits.remove(sessionId, audit);
			}
		}
	}

	private void closeDropAudit(DropFrameSegmenter seg, DropSessionRecorder.Outcome outcome,
		String sessionId, int dropCount, String reason)
	{
		DropSessionAudit audit = audit(sessionId);
		if (audit == null || seg == null)
		{
			return;
		}
		audit.declaredSegments = seg.segmentCount();
		audit.declaredDrops = dropCount;
		audit.frames = seg.acceptedFrames();
		audit.framesRejected = seg.rejectedFrames();
		audit.truncated = seg.truncated();
		audit.recorderComplete = outcome == DropSessionRecorder.Outcome.COMPLETE;
		audit.recorderReason = reason;
		audit.endedAtMillis = System.currentTimeMillis();
		audit.closed = true;
		plugin.events.healthDropFramesRejected.addAndGet(audit.framesRejected);
		maybeEmitFinalDropManifest(sessionId);
	}

	void maybeEmitFinalDropManifest(String sessionId)
	{
		DropSessionAudit audit = audit(sessionId);
		if (audit == null)
		{
			return;
		}
		Map<String, Object> fields;
		synchronized (audit)
		{
			if (!audit.closed || audit.finalEmitted || audit.declaredSegments < 0
				|| audit.segmentResults.size() < audit.declaredSegments)
			{
				return;
			}
			int uploaded = 0;
			int refused = 0;
			int failed = 0;
			for (String result : audit.segmentResults.values())
			{
				if ("uploaded".equals(result)) uploaded++;
				else if ("refused".equals(result)) refused++;
				else failed++;
			}
			int missing = Math.max(0, audit.declaredSegments - uploaded);
			boolean complete = audit.recorderComplete && !audit.truncated && audit.framesRejected == 0
				&& audit.localFailures == 0 && audit.declaredSegments > 0 && uploaded == audit.declaredSegments
				&& audit.dropEvents.get() == audit.declaredDrops;
			fields = new LinkedHashMap<>();
			fields.put("drop_session_id", audit.sessionId);
			if (audit.accountHash != null) fields.put("account_hash", audit.accountHash);
			if (audit.rsn != null) fields.put("rsn", audit.rsn);
			fields.put("manifest_stage", "FINAL");
			fields.put("recording_status", complete ? "COMPLETE" : "PARTIAL");
			fields.put("session_outcome", audit.recorderComplete ? "COMPLETE" : "INTERRUPTED");
			if (!audit.recorderComplete && audit.recorderReason != null && !audit.recorderReason.isEmpty())
			{
				fields.put("outcome_reason", audit.recorderReason);
			}
			fields.put("drops_declared", audit.declaredDrops);
			fields.put("drop_events", audit.dropEvents.get());
			fields.put("ground_removals", audit.removals.get());
			fields.put("counterparties_resolved", audit.resolvedCounterparties.get());
			fields.put("segments_declared", audit.declaredSegments);
			fields.put("segments_uploaded", uploaded);
			fields.put("segments_refused", refused);
			fields.put("segments_failed", failed);
			fields.put("missing_segments", missing);
			fields.put("frames", audit.frames);
			fields.put("frames_rejected", audit.framesRejected);
			fields.put("local_failures", audit.localFailures);
			fields.put("started_at", audit.startedAtMillis);
			fields.put("ended_at", audit.endedAtMillis);
			fields.put("finalized_at", System.currentTimeMillis());
			fields.put("media_kind", DROP_MEDIA_KIND);
			audit.finalEmitted = true;
		}
		if (audit.tokenFingerprint != null
			&& audit.tokenFingerprint.equals(plugin.events.currentEventTokenFingerprint())
			&& plugin.grants.dropRecordingEnabled())
		{
			plugin.events.emitEventBound("drop_recording_clip_final", fields, audit.tokenFingerprint);
		}
		else
		{
			plugin.events.healthEventsLost.incrementAndGet();
		}
		dropAudits.remove(sessionId, audit);
	}

	private void emitDropSessionManifest(DropFrameSegmenter seg, DropSessionRecorder.Outcome outcome,
		String sessionId, int dropCount, long startedAtMillis, String reason)
	{
		if (sessionId == null)
		{
			return;
		}
		Map<String, Object> fields = Fields.of("drop_session_id", sessionId, "manifest_stage", "PROVISIONAL");
		boolean complete = outcome == DropSessionRecorder.Outcome.COMPLETE;
		fields.put("outcome", complete ? "COMPLETE" : "INTERRUPTED");
		if (!complete)
		{
			fields.put("outcome_reason",
				reason == null || reason.isEmpty() ? DropSessionRecorder.REASON_EXTERNAL : reason);
		}
		fields.put("drops", dropCount);
		fields.put("started_at", startedAtMillis);
		fields.put("ended_at", System.currentTimeMillis());
		fields.put("segments", seg.segmentCount());
		fields.put("segments_uploaded_at_emit", dropSegmentsSent.get());
		fields.put("segments_failed_at_emit", dropSegmentsFailed.get());
		int inFlight = seg.segmentCount() - dropSegmentsSent.get() - dropSegmentsFailed.get();
		if (inFlight > 0)
		{
			fields.put("segments_in_flight_at_emit", inFlight);
		}
		fields.put("frames", seg.acceptedFrames());
		fields.put("frames_dropped", seg.rejectedFrames());
		fields.put("bytes", seg.sessionBytes());
		fields.put("peak_held_bytes", seg.peakHeldBytes());
		fields.put("unsettled_at_emit", seg.unsettledSegments());
		fields.put("fps", DROP_CLIP_FPS);
		fields.put("baseline_fps", DropCaptureRate.BASELINE_FPS);
		DropCaptureRate rate = dropRate;
		if (rate != null)
		{
			fields.put("frames_baseline", rate.keptBaseline());
			fields.put("frames_burst", rate.keptBurst());
			fields.put("bursts", rate.bursts());
		}
		fields.put("media_kind", DROP_MEDIA_KIND);
		if (seg.truncated())
		{
			fields.put("truncated", true);
			fields.put("coverage", "INCOMPLETE_BUDGET_EXCEEDED");
		}
		else
		{
			fields.put("coverage", "FULL");
		}
		plugin.events.emitEvent("drop_recording_clip", fields);
	}

	static final String DROP_MEDIA_KIND = "drop_frames";

	static final int DROP_SEGMENT_RETRIES = 3;

	private void finishDropSegment(DropFrameSegmenter.Segment segment, String sessionId, String result)
	{
		if (segment == null || result == null)
		{
			return;
		}
		DropSessionAudit audit = audit(sessionId);
		DropFrameSegmenter owner = audit != null && audit.segmenter != null ? audit.segmenter : dropSegmenter;
		boolean legacyCurrent = audit == null || !audit.closed;
		if ("uploaded".equals(result))
		{
			if (legacyCurrent) dropSegmentsSent.incrementAndGet();
			if (owner != null) owner.segmentAcknowledged(segment.index);
		}
		else
		{
			if (legacyCurrent) dropSegmentsFailed.incrementAndGet();
			if (owner != null) owner.segmentAbandoned(segment.index);
		}
		settleDropAuditSegment(sessionId, segment.index, result);
	}

	private void uploadDropSegment(DropFrameSegmenter.Segment segment, String sessionId)
	{
		if (segment == null)
		{
			return;
		}
		if (!plugin.uploadAllowed() || segment.frames.isEmpty() || sessionId == null)
		{
			finishDropSegment(segment, sessionId, "failed");
			return;
		}
		if (!plugin.grants.dropRecordingEnabled())
		{
			finishDropSegment(segment, sessionId, "refused");
			return;
		}
		String token = plugin.currentLinkToken();
		if (!token.matches("^[a-f0-9]{32}$"))
		{
			finishDropSegment(segment, sessionId, "failed");
			return;
		}
		final String base = plugin.apiBase();
		if (plugin.executor == null)
		{
			finishDropSegment(segment, sessionId, "failed");
			return;
		}
		try
		{
			final String captureAccount = plugin.activeHash;
			plugin.executor.submit(() -> postDropSegment(base, token, segment, sessionId, 0, captureAccount));
		}
		catch (RuntimeException e)
		{
			finishDropSegment(segment, sessionId, "failed");
			log.debug("OSRS BiS drop segment {} could not be scheduled", segment.index, e);
		}
	}

	void postDropSegment(String base, String token, DropFrameSegmenter.Segment segment,
		String sessionId, int attempt, String captureAccount)
	{
		if (!plugin.uploadAllowed() || !plugin.grants.dropRecordingEnabled()
			|| !token.equals(plugin.currentLinkToken()) || !plugin.grants.captureAccountMatches(captureAccount))
		{
			finishDropSegment(segment, sessionId, "refused");
			return;
		}
		try
		{
			FramesUpload.post(plugin.okHttpClient, base, buildDropSegmentBody(segment, token, sessionId), captureAccount, new FramesUpload.Answer()
			{
				@Override
				public void stored(boolean refused)
				{
					if (refused)
					{
						finishDropSegment(segment, sessionId, "refused");
						log.debug("OSRS BiS drop segment {} refused by the server with a 200",
							segment.index);
						return;
					}
					finishDropSegment(segment, sessionId, "uploaded");
				}

				@Override
				public void rejected(int code)
				{
					if (code == 403)
					{
						plugin.grants.serverDropRecordingEnabled = false;
						log.debug("OSRS BiS drop segment {} got a 403: treating the grant as "
							+ "withdrawn", segment.index);
					}
					finishDropSegment(segment, sessionId, code == 403 ? "refused" : "failed");
					log.debug("OSRS BiS drop segment {} rejected: {}", segment.index, code);
				}

				@Override
				public void retry(String why, long retryAfterMs)
				{
					if (attempt + 1 >= DROP_SEGMENT_RETRIES)
					{
						finishDropSegment(segment, sessionId, "failed");
						log.debug("OSRS BiS drop segment {} lost after {} attempts: {}",
							segment.index, DROP_SEGMENT_RETRIES, why);
						return;
					}
					try
					{
						plugin.executor.submit(() -> postDropSegment(base, token, segment, sessionId, attempt + 1, captureAccount));
					}
					catch (RuntimeException e)
					{
						finishDropSegment(segment, sessionId, "failed");
						log.debug("OSRS BiS drop segment {} retry could not be scheduled", segment.index, e);
					}
				}
			});
		}
		catch (RuntimeException e)
		{
			finishDropSegment(segment, sessionId, "failed");
			log.debug("OSRS BiS drop segment {} could not build or enqueue request", segment.index, e);
		}
	}

	static boolean dropSegmentWasRefused(Response response)
	{
		if (response == null)
		{
			return false;
		}
		try
		{
			String body = response.peekBody(DROP_REFUSAL_PEEK_BYTES).string();
			return body != null && body.contains("\"dropped\"");
		}
		catch (IOException | RuntimeException e)
		{
			return false;
		}
	}

	static final long DROP_REFUSAL_PEEK_BYTES = 512L;

	static MultipartBody buildDropSegmentBody(DropFrameSegmenter.Segment segment, String token,
		String sessionId)
	{
		MultipartBody.Builder builder = ShopRecorder.framesForm(token, segment.firstFrameMillis / 1000L, DROP_CLIP_FPS)
			.addFormDataPart("kind", DROP_MEDIA_KIND)
			.addFormDataPart("drop_session_id", sessionId)
			.addFormDataPart("segment_index", Integer.toString(segment.index));
		return ShopRecorder.addFrames(builder, segment.frames)
			.addFormDataPart("segment_frame_total", Integer.toString(segment.frameCount())).build();
	}

	private boolean inDropSession(OwnPiles.DroppedGroundItem g, String sid, int seq)
	{
		return g != null && dropSession.active() && sid != null && seq > 0 && sid.equals(dropSession.sessionId());
	}

	void attachPileToDropSession(OwnPiles.DroppedGroundItem g, String sid, int seq)
	{
		if (!inDropSession(g, sid, seq))
		{
			return;
		}
		dropPileSeq.put(g, new int[]{seq});
		dropPileSession.put(g, sid);
		dropSession.pileActive(DropSessionRecorder.pileKey(g.item, g.x, g.y, g.plane, seq), seq);
		markDropMoment(DropCaptureRate.Event.PILE_SPAWN, System.currentTimeMillis());
	}

	void adoptMergedPileIntoDropSession(OwnPiles.DroppedGroundItem existing, String sid, int seq)
	{
		if (!inDropSession(existing, sid, seq))
		{
			return;
		}
		if (sid.equals(dropPileSession.get(existing)))
		{
			dropSession.pendingDropResolved(seq);
			markDropMoment(DropCaptureRate.Event.PILE_SPAWN, System.currentTimeMillis());
			return;
		}
		attachPileToDropSession(existing, sid, seq);
	}

	void abandonPileFromDropSession(OwnPiles.DroppedGroundItem g)
	{
		if (g == null)
		{
			return;
		}
		dropSession.pileAbandoned(detachPile(g), System.currentTimeMillis());
	}

	private String detachPile(OwnPiles.DroppedGroundItem g)
	{
		int seq = dropSeqForPile(g);
		dropPileSeq.remove(g);
		dropPileSession.remove(g);
		return seq > 0 ? DropSessionRecorder.pileKey(g.item, g.x, g.y, g.plane, seq) : null;
	}

	int dropSeqForPile(OwnPiles.DroppedGroundItem g)
	{
		int[] v = dropPileSeq.get(g);
		return v == null ? -1 : v[0];
	}

	String dropSessionForPile(OwnPiles.DroppedGroundItem g)
	{
		return dropPileSession.get(g);
	}

	boolean dropSessionHoldsOwnedPile()
	{
		String sid = dropSession.sessionId();
		if (sid == null)
		{
			return false;
		}
		synchronized (plugin.piles.groundDrops)
		{
			for (OwnPiles.DroppedGroundItem g : plugin.piles.groundDrops)
			{
				if (sid.equals(dropPileSession.get(g)))
				{
					return true;
				}
			}
		}
		return false;
	}

	void releasePileFromDropSession(OwnPiles.DroppedGroundItem g)
	{
		if (g == null)
		{
			return;
		}
		String key = detachPile(g);
		if (key != null)
		{
			markDropMoment(DropCaptureRate.Event.PILE_REMOVED, System.currentTimeMillis());
			dropSession.pileRemoved(key, System.currentTimeMillis());
		}
	}

	private void endDropSessionTracking()
	{
		synchronized (plugin.piles.groundDrops)
		{
			List<OwnPiles.DroppedGroundItem> owned = new ArrayList<>();
			for (OwnPiles.DroppedGroundItem g : plugin.piles.groundDrops)
			{
				if (dropPileSession.get(g) != null || dropPileSeq.get(g) != null)
				{
					owned.add(g);
				}
			}
			plugin.piles.groundDrops.removeAll(owned);
		}
		dropPileSeq.clear();
		dropPileSession.clear();
		pendingDropSessionId = null;
		pendingDropSeq = 0;
		dropSessionToken = null;
	}

	void pollDropSession()
	{
		if (!dropSession.active())
		{
			return;
		}
		long now = System.currentTimeMillis();
		if (!plugin.grants.dropRecordingEnabled())
		{
			discardDropSessionOnWithdrawnConsent();
			return;
		}
		if (!dropSessionIdentityIntact())
		{
			enforceDropSessionTokenIdentity();
			return;
		}
		for (Integer expiredSeq : dropSession.settle(now))
		{
			if (expiredSeq != null && expiredSeq == pendingDropSeq)
			{
				pendingDropSeq = 0;
				pendingDropSessionId = null;
			}
		}
		releaseSessionPilesGoneFromScene(now);
		dropSession.enforceBackstops(now, dropSessionHoldsOwnedPile());
		if (!dropSession.shouldStop(now))
		{
			return;
		}
		String sid = dropSession.sessionId();
		int drops = dropSession.dropCount();
		long started = dropSession.startedAtMillis();
		String reason = dropSession.reason();
		DropSessionRecorder.Outcome outcome = dropSession.finish();
		endDropSessionTracking();
		stopDropCapture(outcome, sid, drops, started, reason);
	}

	private static List<OwnPiles.DroppedGroundItem> pilesGoneByQuantity(List<OwnPiles.DroppedGroundItem> own,
		OwnPiles.SceneTileItems scene, int release)
	{
		List<OwnPiles.DroppedGroundItem> candidates = new ArrayList<>(own);
		if (scene.quantities != null)
		{
			for (long q : scene.quantities)
			{
				for (Iterator<OwnPiles.DroppedGroundItem> it = candidates.iterator(); it.hasNext(); )
				{
					if (it.next().qty == q)
					{
						it.remove();
						break;
					}
				}
			}
		}
		List<OwnPiles.DroppedGroundItem> out = new ArrayList<>();
		for (OwnPiles.DroppedGroundItem g : candidates)
		{
			if (out.size() >= release)
			{
				break;
			}
			out.add(g);
		}
		return out;
	}

	void releaseSessionPilesGoneFromScene(long nowMillis)
	{
		String sid = dropSession.sessionId();
		if (sid == null)
		{
			return;
		}
		List<OwnPiles.DroppedGroundItem> gone = null;
		synchronized (plugin.piles.groundDrops)
		{
			Map<String, List<OwnPiles.DroppedGroundItem>> byTile = new LinkedHashMap<>();
			for (OwnPiles.DroppedGroundItem g : plugin.piles.groundDrops)
			{
				if (!sid.equals(dropPileSession.get(g)))
				{
					continue;
				}
				byTile.computeIfAbsent(g.item + ":" + g.x + ":" + g.y + ":" + g.plane,
					k -> new ArrayList<>()).add(g);
			}
			for (List<OwnPiles.DroppedGroundItem> own : byTile.values())
			{
				OwnPiles.DroppedGroundItem first = own.get(0);
				OwnPiles.SceneTileItems scene = plugin.piles.sceneTileItems(first.item, first.x, first.y, first.plane, null);
				if (scene.state == OwnPiles.ScenePileState.UNKNOWN)
				{
					continue;
				}
				int release = own.size() - scene.count;
				if (release <= 0)
				{
					continue;
				}
				for (OwnPiles.DroppedGroundItem g : pilesGoneByQuantity(own, scene, release))
				{
					if (gone == null)
					{
						gone = new ArrayList<>();
					}
					gone.add(g);
				}
			}
			if (gone != null)
			{
				plugin.piles.groundDrops.removeAll(gone);
			}
		}
		if (gone == null)
		{
			return;
		}
		for (OwnPiles.DroppedGroundItem g : gone)
		{
			dropSession.pileGoneFromScene(detachPile(g), nowMillis);
		}
	}

	void interruptDropSession()
	{
		if (!dropSession.active())
		{
			return;
		}
		String sid = dropSession.sessionId();
		int drops = dropSession.dropCount();
		long started = dropSession.startedAtMillis();
		dropSession.interrupt();
		String reason = dropSession.reason();
		DropSessionRecorder.Outcome outcome = dropSession.finish();
		endDropSessionTracking();
		stopDropCapture(outcome, sid, drops, started, reason);
	}

	void discardDropSessionOnWithdrawnConsent()
	{
		String discardedSessionId = dropSession.sessionId();
		DropSessionAudit discardedAudit = discardedSessionId == null ? null : dropAudits.get(discardedSessionId);
		if (dropSession.active())
		{
			dropSession.interrupt();
			dropSession.finish();
		}
		endDropSessionTracking();
		dropCapturing = false;
		sampler.stop();
		DropFrameSegmenter seg = dropSegmenter;
		dropSegmenter = null;
		if (discardedAudit != null)
		{
			synchronized (discardedAudit)
			{
				discardedAudit.segmenter = seg;
				discardedAudit.declaredSegments = seg == null
					? discardedAudit.segmentResults.size() : seg.segmentCount();
				discardedAudit.finalEmitted = true;
				discardedAudit.closed = true;
			}
			if (discardedAudit.segmentResults.size() >= discardedAudit.declaredSegments)
			{
				dropAudits.remove(discardedSessionId, discardedAudit);
			}
		}
		if (seg != null)
		{
			seg.discardAll();
		}
		DropCaptureRate rate = dropRate;
		dropRate = null;
		if (rate != null)
		{
			rate.clear();
		}
	}

	void onDropRecordingCapabilityChanged()
	{
		if (!plugin.grants.dropRecordingEnabled())
		{
			if (dropSession.active() || dropCapturing)
			{
				discardDropSessionOnWithdrawnConsent();
			}
		}
	}

	List<DropCandidates.Observed> observedPlayers()
	{
		if (!plugin.grants.captureEnabled()) return Collections.emptyList();

		List<DropCandidates.Observed> out = new ArrayList<>();
		if (plugin.client == null)
		{
			return out;
		}
		for (Player p : WildernessPlayers.otherPlayers(plugin.client))
		{
			WorldPoint loc = p.getWorldLocation();
			out.add(new DropCandidates.Observed(Text.removeTags(p.getName()),
				loc.getX(), loc.getY(), loc.getPlane(), p.getCombatLevel(), p.getAnimation()));
		}
		return out;
	}
}
