package com.osrsbestinslot.export;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import net.runelite.api.GameState;
import net.runelite.api.InventoryID;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.gameval.InterfaceID;

@RequiredArgsConstructor
final class BankVisit
{
	private final AccountConnectPlugin plugin;

	static final int BANK_GROUP_ID = InterfaceID.BANKMAIN;
	static final int COLLECTION_LOG_GROUP_ID = InterfaceID.COLLECTION;

	Map<Integer, Long> bankAtOpen;
	final Map<Integer, Long> bankGrossDeposited = new LinkedHashMap<>();
	final Map<Integer, Long> bankGrossWithdrawn = new LinkedHashMap<>();
	boolean bankBaselinePending;
	private boolean bankClosePending;
	private boolean bankOpeningNow;
	int bankChangeTick = Integer.MIN_VALUE / 2;

	volatile String bankEvidenceToken;
	private String bankVisitId;
	private long bankVisitOpenedMs;
	private boolean bankVisitOpenSent;
	private boolean bankVisitOpenRead;
	private boolean bankVisitPublic;
	private Map<String, Object> publicCloseFields;
	private List<long[]> publicCloseList;
	private int publicCloseTick;
	private static final class WaitingOpen
	{
		final String visit, token, account;
		final long upload;
		final List<long[]> list;

		WaitingOpen(String visit, String token, String account, long upload, List<long[]> list)
		{
			this.visit = visit; this.token = token; this.account = account; this.upload = upload; this.list = list;
		}
	}
	static final int MAX_WAITING_OPENS = 8;
	private final List<WaitingOpen> waitingOpens = new ArrayList<>();
	static final int PUBLIC_CLOSE_WAIT_TICKS = 250;
	static final int BANK_SESSION_ITEM_CAP = 50;

	private int bankOpenTick = Integer.MIN_VALUE / 2;

	private boolean bankReloadedWhileOpen()
	{
		return !bankClosePending && (bankVisitId != null || bankAtOpen != null || bankBaselinePending)
			&& plugin.client != null && plugin.client.getTickCount() - bankOpenTick <= 1;
	}

	void handleCaptureOnOpenWidgetLoaded(int groupId)
	{
		if (groupId == BANK_GROUP_ID)
		{
			finishPendingBankClose();
		}
		if (groupId == BANK_GROUP_ID || groupId == COLLECTION_LOG_GROUP_ID)
		{
			bankOpeningNow = groupId == BANK_GROUP_ID;
			try
			{
				plugin.uploader.forceSendSnapshot();
			}
			finally
			{
				bankOpeningNow = false;
			}
		}
		if (groupId == BANK_GROUP_ID && plugin.activityLogActive() && bankReloadedWhileOpen())
		{
			advanceBankSession(plugin.client.getItemContainer(InventoryID.BANK));
			return;
		}
		if (groupId == BANK_GROUP_ID && plugin.activityLogActive())
		{
			bankOpenTick = plugin.client.getTickCount();
			Map<Integer, Long> b = new LinkedHashMap<>();
			plugin.snapshots.addContainerCounts(b, plugin.client.getItemContainer(InventoryID.BANK));
			advanceBankSession(plugin.client.getItemContainer(InventoryID.BANK));
			endBankSession(false);
			bankAtOpen = b.isEmpty() ? null : b;
			bankBaselinePending = b.isEmpty();
			startBankVisit(b);
		}
	}

	void handleBankContainerChanged(ItemContainer bank)
	{
		if (bankClosePending)
		{
			return;
		}
		if (bankBaselinePending)
		{
			Map<Integer, Long> b = new LinkedHashMap<>();
			plugin.snapshots.addContainerCounts(b, bank);
			if (!b.isEmpty())
			{
				bankAtOpen = b;
				bankBaselinePending = false;
				sendBankVisitOpen(b);
			}
			return;
		}
		advanceBankSession(bank);
	}

	private void advanceBankSession(ItemContainer bank)
	{
		Map<Integer, Long> before = bankAtOpen;
		if (before == null || bank == null)
		{
			return;
		}
		Map<Integer, Long> now = new LinkedHashMap<>();
		plugin.snapshots.addContainerCounts(now, bank);
		if (now.isEmpty())
		{
			return;
		}
		for (Map.Entry<Integer, Long> e : before.entrySet())
		{
			long delta = now.getOrDefault(e.getKey(), 0L) - e.getValue();
			if (delta < 0)
			{
				bankGrossWithdrawn.merge(e.getKey(), -delta, Long::sum);
			}
			else if (delta > 0)
			{
				bankGrossDeposited.merge(e.getKey(), delta, Long::sum);
			}
		}
		for (Map.Entry<Integer, Long> e : now.entrySet())
		{
			if (!before.containsKey(e.getKey()))
			{
				bankGrossDeposited.merge(e.getKey(), e.getValue(), Long::sum);
			}
		}
		bankAtOpen = now;
	}

	boolean bankCloseIsTeardown()
	{
		GameState s = plugin.client == null ? null : plugin.client.getGameState();
		return s == GameState.HOPPING || s == GameState.LOGIN_SCREEN || s == GameState.CONNECTION_LOST
			|| s == GameState.LOGGING_IN;
	}

	void handleBankWidgetClosed(int groupId, boolean unload)
	{
		if (groupId != BANK_GROUP_ID)
		{
			return;
		}
		bankChangeTick = Integer.MIN_VALUE / 2;
		if (unload)
		{
			closeBankVisit(teardownReason(plugin.client == null ? null : plugin.client.getGameState()), null);
			endBankSession(false);
			return;
		}
		if (bankClosePending)
		{
			return;
		}
		ItemContainer bank = plugin.client == null ? null : plugin.client.getItemContainer(InventoryID.BANK);
		Map<Integer, Long> read = new LinkedHashMap<>();
		plugin.snapshots.addContainerCounts(read, bank);
		if (read.isEmpty() && (bankVisitId != null || bankAtOpen != null || bankBaselinePending))
		{
			bankClosePending = true;
			return;
		}
		advanceBankSession(bank);
		closeBankVisit("closed", bank);
		endBankSession(true);
	}

	void finishPendingBankClose()
	{
		if (!bankClosePending)
		{
			return;
		}
		boolean teardown = bankCloseIsTeardown();
		closeBankVisit(teardown ? teardownReason(plugin.client == null ? null : plugin.client.getGameState()) : "closed", null);
		endBankSession(false);
	}

	boolean bankEvidenceEnabled()
	{
		String t = bankEvidenceToken;
		return t != null && t.equals(plugin.currentLinkToken()) && plugin.uploadAllowed();
	}

	private void startBankVisit(Map<Integer, Long> atOpen)
	{
		bankVisitId = null;
		if (!bankEvidenceEnabled())
		{
			return;
		}
		bankVisitId = EventSpool.newEventId();
		bankVisitOpenedMs = System.currentTimeMillis();
		bankVisitOpenSent = false;
		bankVisitOpenRead = false;
		finishPublicBankClose(true);
		bankVisitPublic = publicBankVisit();
		if (!atOpen.isEmpty())
		{
			sendBankVisitOpen(atOpen);
			return;
		}
		Map<String, Object> o = Fields.of(
			"visit_id", bankVisitId, "opened_at_ms", bankVisitOpenedMs, "bank_state", "unloaded_unknown",
			"plugin_version", AccountConnectPlugin.PLUGIN_VERSION);
		plugin.events.emitEvent("bank_visit_open", o);
		bankVisitOpenSent = true;
	}

	private void sendBankVisitOpen(Map<Integer, Long> read)
	{
		if (bankVisitId == null || bankVisitOpenRead)
		{
			return;
		}
		List<long[]> list = BankVisitManifest.canonical(read);
		if (bankVisitOpenSent)
		{
			bankVisitOpenRead = true;
			emitBankVisitChunks("open", list);
			return;
		}
		Map<String, Object> f = Fields.of(
			"visit_id", bankVisitId, "opened_at_ms", bankVisitOpenedMs, "read_at_ms", System.currentTimeMillis(),
			"bank_state", "loaded", "item_stacks", list.size(), "manifest_sha256", BankVisitManifest.sha256(list),
			"plugin_version", AccountConnectPlugin.PLUGIN_VERSION);
		long upload = plugin.uploader.queuedBankUpload;
		Boolean answer = plugin.uploader.answeredUploads.get(upload);
		boolean answered = answer != null;
		boolean inSnapshot = bankVisitPublic && snapshotQueuedWithBank(BankVisitManifest.sha256(list), false)
			&& (answered ? answer : waitingOpens.size() < MAX_WAITING_OPENS);
		if (inSnapshot)
		{
			f.put("manifest_in_snapshot", true);
			if (!answered) waitingOpens.add(new WaitingOpen(bankVisitId, plugin.currentLinkToken(), plugin.activeHash, upload, list));
		}
		plugin.events.emitEvent("bank_visit_open", f);
		bankVisitOpenSent = true;
		bankVisitOpenRead = true;
		if (!inSnapshot)
		{
			emitBankVisitChunks("open", list);
		}
	}

	void snapshotAnswer(long upload, boolean stored)
	{
		for (java.util.Iterator<WaitingOpen> it = waitingOpens.iterator(); it.hasNext(); )
		{
			WaitingOpen w = it.next();
			if (w.upload != upload) continue;
			it.remove();
			if (!stored && Objects.equals(w.token, plugin.currentLinkToken()) && Objects.equals(w.account, plugin.activeHash))
				emitChunkList(w.visit, "open", w.list, chunksFor("open", w.list));
		}
	}

	private void clearOpenInSnapshot()
	{
		waitingOpens.clear();
	}

	private boolean publicBankVisit()
	{
		String token = plugin.currentLinkToken();
		return token.equals(plugin.grants.bankJournalGrantToken) && !token.equals(plugin.spooler.spoolGrantToken);
	}

	private boolean snapshotAcceptedWithBank(String sha)
	{
		return plugin.currentLinkToken().equals(plugin.uploader.acceptedBankToken) && plugin.activeHash != null && plugin.activeHash.equals(plugin.uploader.acceptedBankAccount)
			&& sha.equals(plugin.uploader.acceptedBankSha) && plugin.uploader.acceptedBankTimed;
	}

	private boolean snapshotQueuedWithBank(String sha, boolean timed)
	{
		return plugin.currentLinkToken().equals(plugin.uploader.queuedBankToken) && plugin.activeHash != null && plugin.activeHash.equals(plugin.uploader.queuedBankAccount)
			&& sha.equals(plugin.uploader.queuedBankSha) && (!timed || plugin.uploader.queuedBankTimed);
	}

	void finishPublicBankClose(boolean now)
	{
		Map<String, Object> f = publicCloseFields;
		List<long[]> endList = publicCloseList;
		if (f == null)
		{
			return;
		}
		String sha = BankVisitManifest.sha256(endList);
		boolean accepted = snapshotAcceptedWithBank(sha);
		if (!accepted && !now && plugin.client != null && plugin.client.getTickCount() - publicCloseTick < PUBLIC_CLOSE_WAIT_TICKS)
		{
			return;
		}
		publicCloseFields = null;
		publicCloseList = null;
		if (accepted)
		{
			f.put("end_item_stacks", endList.size());
			f.put("manifest_in_snapshot", true);
		}
		else
		{
			List<List<long[]>> endChunks = chunksFor("close", endList);
			f.put("end_chunks", endChunks.size());
			emitChunkList((String) f.get("visit_id"), "close", endList, endChunks);
		}
		plugin.events.emitEvent("bank_visit_close", f);
	}

	void closeBankVisit(String reason, ItemContainer bankAtClose)
	{
		if (bankVisitId == null)
		{
			return;
		}
		boolean normal = "closed".equals(reason);
		Map<Integer, Long> end = new LinkedHashMap<>();
		if (normal)
		{
			plugin.snapshots.addContainerCounts(end, bankAtClose);
		}
		List<long[]> endList = BankVisitManifest.canonical(end);
		boolean endRead = normal && !endList.isEmpty();
		List<long[]> dep = BankVisitManifest.canonical(bankGrossDeposited);
		List<long[]> wd = BankVisitManifest.canonical(bankGrossWithdrawn);

		Map<String, Object> f = Fields.of(
			"visit_id", bankVisitId, "closed_at_ms", System.currentTimeMillis(), "close_reason", reason,
			"manifest_complete", bankVisitOpenRead);
		f.put("moves_complete", normal && bankVisitOpenRead && endRead);
		f.put("deposited_sha256", BankVisitManifest.sha256(dep));
		f.put("withdrawn_sha256", BankVisitManifest.sha256(wd));
		boolean publicClose = endRead && bankVisitPublic;
		List<List<long[]>> endChunks = endRead && !publicClose ? chunksFor("close", endList)
			: Collections.emptyList();
		if (endRead)
		{
			f.put("end_manifest_sha256", BankVisitManifest.sha256(endList));
			if (!publicClose)
			{
				f.put("end_chunks", endChunks.size());
			}
		}
		Map<String, Object> inline = new LinkedHashMap<>(f);
		inline.put("deposited", dep);
		inline.put("withdrawn", wd);
		boolean movesInline = encodedFieldsLength(inline) <= BankVisitManifest.FIELDS_BUDGET;
		List<List<long[]>> depChunks = movesInline ? Collections.emptyList() : chunksFor("deposited", dep);
		List<List<long[]>> wdChunks = movesInline ? Collections.emptyList() : chunksFor("withdrawn", wd);
		if (!movesInline)
		{
			f.put("deposited_chunks", depChunks.size());
			f.put("withdrawn_chunks", wdChunks.size());
			f.put("moves_chunks", depChunks.size() + wdChunks.size());
		}
		String id = bankVisitId;
		emitChunkList(id, "close", endList, endChunks);
		emitChunkList(id, "deposited", dep, depChunks);
		emitChunkList(id, "withdrawn", wd, wdChunks);
		if (publicClose)
		{
			publicCloseFields = movesInline ? inline : f;
			publicCloseList = endList;
			publicCloseTick = plugin.client == null ? 0 : plugin.client.getTickCount();
		}
		else
		{
			plugin.events.emitEvent("bank_visit_close", movesInline ? inline : f);
		}
		bankVisitId = null;
	}

	void dropBankVisit()
	{
		publicCloseFields = null;
		publicCloseList = null;
		clearOpenInSnapshot();
		bankClosePending = false;
		bankVisitId = null;
		bankVisitOpenSent = false;
		bankVisitOpenRead = false;
	}

	static String teardownReason(GameState s)
	{
		if (s == GameState.HOPPING)
		{
			return "hop";
		}
		if (s == GameState.CONNECTION_LOST)
		{
			return "disconnect";
		}
		return "logout";
	}

	private void emitBankVisitChunks(String phase, List<long[]> list)
	{
		emitChunkList(bankVisitId, phase, list, chunksFor(phase, list));
	}

	private List<List<long[]>> chunksFor(String phase, List<long[]> list)
	{
		Map<String, Object> probe = Fields.of(
			"visit_id", bankVisitId == null ? AccountConnectPlugin.EVENT_ID_PLACEHOLDER : bankVisitId, "phase", phase, "chunk", 99_999,
			"chunks", 99_999, "manifest_sha256", BankVisitManifest.sha256(list), "items", new ArrayList<>());
		return BankVisitManifest.chunk(list, encodedFieldsLength(probe));
	}

	private void emitChunkList(String visitId, String phase, List<long[]> list, List<List<long[]>> chunks)
	{
		String sha = BankVisitManifest.sha256(list);
		for (int i = 0; i < chunks.size(); i++)
		{
			Map<String, Object> c = Fields.of(
				"visit_id", visitId, "phase", phase, "chunk", i, "chunks", chunks.size(), "manifest_sha256", sha,
				"items", chunks.get(i));
			plugin.events.emitEvent("bank_visit_manifest_chunk", c);
		}
	}

	private int encodedFieldsLength(Map<String, Object> fields)
	{
		Map<String, Object> wire = new LinkedHashMap<>(fields);
		wire.put("event_id", AccountConnectPlugin.EVENT_ID_PLACEHOLDER);
		return plugin.gson.toJson(wire).length();
	}

	void endBankSession(boolean complete)
	{
		bankClosePending = false;
		bankAtOpen = null;
		bankBaselinePending = false;
		if ((bankGrossDeposited.isEmpty() && bankGrossWithdrawn.isEmpty()) || !plugin.activityLogActive())
		{
			bankGrossDeposited.clear();
			bankGrossWithdrawn.clear();
			return;
		}
		boolean[] truncated = {false};
		Map<String, Object> f = Fields.of(
			"deposited", cappedItemList(bankGrossDeposited, truncated),
			"withdrawn", cappedItemList(bankGrossWithdrawn, truncated), "complete", complete);
		if (truncated[0])
		{
			f.put("truncated", true);
		}
		bankGrossDeposited.clear();
		bankGrossWithdrawn.clear();
		plugin.events.emitEvent("bank_session", f);
	}

	private List<Map<String, Object>> cappedItemList(Map<Integer, Long> totals, boolean[] truncated)
	{
		List<Map<String, Object>> out = new ArrayList<>();
		for (Map.Entry<Integer, Long> e : totals.entrySet())
		{
			if (out.size() >= BANK_SESSION_ITEM_CAP)
			{
				truncated[0] = true;
				break;
			}
			out.add(plugin.snapshots.itemMapLong(e.getKey(), e.getValue()));
		}
		return out;
	}

	boolean bankOpenAtCapture(ItemContainer liveBank)
	{
		if (liveBank == null || bankClosePending || plugin.client == null)
		{
			return false;
		}
		boolean confirmed = bankOpeningNow
			? bankChangeTick == plugin.client.getTickCount()
			: bankAtOpen != null && !bankBaselinePending && bankChangeTick >= bankOpenTick;
		if (!confirmed)
		{
			return false;
		}
		Item[] items = liveBank.getItems();
		return items != null && Arrays.stream(items).anyMatch(plugin.snapshots::realItem);
	}

	boolean bankReadUnconfirmed(ItemContainer liveBank)
	{
		if (liveBank == null || plugin.client == null || bankClosePending)
		{
			return false;
		}
		if (bankOpeningNow)
		{
			return bankChangeTick != plugin.client.getTickCount();
		}
		return (bankAtOpen != null || bankBaselinePending) && bankChangeTick < bankOpenTick;
	}
}
