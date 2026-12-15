package com.osrsbestinslot.export;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.GameState;
import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.Player;
import net.runelite.api.events.GrandExchangeOfferChanged;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.client.config.RuneScapeProfileType;

@Slf4j
@RequiredArgsConstructor
final class GeSlots
{
	private final AccountConnectPlugin plugin;

	void reset()
	{
		observations.clear();
		accountHash = -1L;
		restoredFor = null;
		unkeyed.clear();
		minuteValue = 0;
		minuteStartedAtMs = 0L;
	}

	private int minuteValue;
	private long minuteStartedAtMs;
	static final long MINUTE_FRESH_MS = 65_000L;

	void minuteVarChanged(net.runelite.api.events.VarbitChanged event)
	{
		if (event.getVarpId() != VarPlayerID.DATE_MINUTES || event.getVarbitId() != -1 || plugin.client == null) return;
		int v = event.getValue();
		boolean step = minuteValue > 0 && v == minuteValue + 1 && plugin.client.getGameState() == GameState.LOGGED_IN
			&& plugin.client.getTickCount() - loginTick > LOGIN_BURST_TICKS;
		minuteStartedAtMs = step ? System.currentTimeMillis() : 0L;
		minuteValue = v;
	}

	int loginTick = Integer.MIN_VALUE / 2;
	boolean awaitingLogin = true;
	private long accountHash = -1L;
	static final int LOGIN_BURST_TICKS = 2;
	static final int PROGRESS_MIN_TICKS = 100;
	void seed()
	{
		plugin.refreshProfileType();
		GrandExchangeOffer[] offers = plugin.client == null || plugin.client.getGameState() != GameState.LOGGED_IN
			? null : plugin.client.getGrandExchangeOffers();
		if (offers == null)
		{
			return;
		}
		observations.clear();
		unkeyed.clear();
		prepareContext();
		accountHash = plugin.client.getAccountHash();
		restore();
		for (int slot = 0; slot < offers.length; slot++)
		{
			GrandExchangeOffer o = offers[slot];
			if (o == null || o.getState() == null)
			{
				continue;
			}
			judge(slot, o.getState(), new long[]{o.getItemId(), o.getQuantitySold(),
				o.getTotalQuantity(), o.getPrice(), o.getSpent()}, true, plugin.client.getTickCount(), System.currentTimeMillis());
		}
	}

	void offerChanged(GrandExchangeOfferChanged event)
	{
		GrandExchangeOffer offer = event.getOffer();
		if (offer == null)
		{
			return;
		}
		int slot = event.getSlot();
		if (slot < 0 || slot >= SLOT_COUNT || offer.getState() == null)
		{
			return;
		}
		GrandExchangeOfferState state = offer.getState();
		if (state == GrandExchangeOfferState.EMPTY && plugin.client != null
			&& plugin.client.getGameState() != GameState.LOGGED_IN)
		{
			return;
		}
		int tick = plugin.client == null ? 0 : plugin.client.getTickCount();
		long acct = plugin.client == null ? -1L : plugin.client.getAccountHash();
		long[] nowOffer = {offer.getItemId(), offer.getQuantitySold(), offer.getTotalQuantity(),
			offer.getPrice(), offer.getSpent()};
		if (plugin.client != null && acct == -1L)
		{
			if (unkeyed.containsKey(slot) || unkeyed.size() < SLOT_COUNT)
			{
				unkeyed.put(slot, new Object[]{state, nowOffer, System.currentTimeMillis()});
			}
			return;
		}
		prepareContext();
		resolveUnkeyed(acct);
		if (acct != accountHash)
		{
			observations.clear();
			accountHash = acct;
		}
		restore();
		boolean loginReplay = plugin.client != null
			&& ((awaitingLogin && plugin.client.getGameState() != GameState.LOGGED_IN)
				|| tick - loginTick <= LOGIN_BURST_TICKS);
		judge(slot, state, nowOffer, loginReplay, tick, System.currentTimeMillis());
	}

	final GeObservationTracker observations = new GeObservationTracker();
	private String profileType;
	private String tokenFingerprint;

	static final String FILE = "ge-slots.json";
	static final int MAX_ENTRIES = 8;
	private String restoredFor;

	private String key()
	{
		String fp = plugin.events.currentEventTokenFingerprint();
		if (fp == null || accountHash == -1L || profileType == null)
		{
			return null;
		}
		return fp + "|" + accountHash + "|" + profileType;
	}

	private Path path()
	{
		return plugin.spooler.spoolDataRoot().resolve("osrsbis").resolve(FILE);
	}

	void restore()
	{
		String key = key();
		if (key == null || key.equals(restoredFor))
		{
			return;
		}
		restoredFor = key;
		try
		{
			for (Map<String, Object> entry : read())
			{
				if (key.equals(entry.get("key")) && entry.get("slots") instanceof List)
				{
					observations.restore((List<?>) entry.get("slots"));
					return;
				}
			}
		}
		catch (Throwable t)
		{
			log.debug("OSRS BiS GE slots could not be restored", t);
		}
	}

	void save()
	{
		String key = key();
		if (key == null || !key.equals(restoredFor) || plugin.gson == null)
		{
			return;
		}
		try
		{
			List<Map<String, Object>> all = read();
			all.removeIf(e -> key.equals(e.get("key")));
			Map<String, Object> entry = Fields.of(
				"key", key, "saved_at", System.currentTimeMillis(), "slots", observations.export());
			all.add(entry);
			all.sort(Comparator.comparingLong(e -> e.get("saved_at") instanceof Number ? ((Number) e.get("saved_at")).longValue() : 0L));
			while (all.size() > MAX_ENTRIES)
			{
				all.remove(0);
			}
			EventQueue.writeRows(plugin.gson, path(), all);
		}
		catch (Throwable t)
		{
			log.debug("OSRS BiS GE slots could not be written", t);
		}
	}

	@SuppressWarnings("unchecked")
	private List<Map<String, Object>> read() throws IOException
	{
		return EventQueue.readRows(plugin.gson, path(), row -> new LinkedHashMap<>((Map<String, Object>) row), "OSRS BiS GE slots file unreadable; starting fresh");
	}

	private void prepareContext()
	{
		String profile = plugin.client == null || plugin.client.getWorldType() == null ? "UNKNOWN" : RuneScapeProfileType.getCurrent(plugin.client).name();
		String token = plugin.events.currentEventTokenFingerprint();
		if (!Objects.equals(profile, profileType)
			|| !Objects.equals(token, tokenFingerprint))
		{
			if (profileType != null && plugin.client != null)
			{
				loginTick = plugin.client.getTickCount();
			}
			observations.clear();
			restoredFor = null;
			profileType = profile;
			tokenFingerprint = token;
		}
	}

	final TreeMap<Integer, Object[]> unkeyed = new TreeMap<>();
	static final int SLOT_COUNT = 8;

	void resolveUnkeyed(long acct)
	{
		if (unkeyed.isEmpty() || acct == -1L)
		{
			return;
		}
		prepareContext();
		List<Map.Entry<Integer, Object[]>> held = new ArrayList<>(unkeyed.entrySet());
		unkeyed.clear();
		int tick = plugin.client == null ? 0 : plugin.client.getTickCount();
		if (acct != accountHash)
		{
			observations.clear();
			accountHash = acct;
		}
		restore();
		for (Map.Entry<Integer, Object[]> e : held)
		{
			judge(e.getKey(), (GrandExchangeOfferState) e.getValue()[0],
				(long[]) e.getValue()[1], true, tick, (Long) e.getValue()[2]);
		}
	}

	private void judge(int slot, GrandExchangeOfferState state, long[] value, boolean replay, int tick, long observedAt)
	{
		Map<String, Object> fields = observations.observe(slot, state, value, replay, tick, observedAt);
		save();
		emit(slot, fields);
	}

	void flushDue()
	{
		if (plugin.client == null || plugin.client.getGameState() != GameState.LOGGED_IN || !unkeyed.isEmpty()) return;
		if (plugin.client.getAccountHash() != accountHash || accountHash == -1L) return;
		prepareContext();
		restore();
		if (observations.isEmpty()) return;
		int tick = plugin.client.getTickCount();
		if (tick - loginTick <= LOGIN_BURST_TICKS || accountHash == -1L) return;
		String key = key();
		if (key == null || !key.equals(restoredFor)) return;
		List<Map.Entry<Integer, Map<String, Object>>> due = observations.due(tick);
		if (due.isEmpty()) return;
		save();
		for (Map.Entry<Integer, Map<String, Object>> e : due) emit(e.getKey(), e.getValue());
	}

	void taxVarChanged(net.runelite.api.events.VarbitChanged event)
	{
		int varp = event.getVarpId();
		int slot = varp - VarPlayerID.GE_TAX_SLOT_LONG_0;
		if (slot < 0 || slot >= SLOT_COUNT || event.getVarbitId() != -1 || plugin.client == null
			|| plugin.client.getGameState() != GameState.LOGGED_IN
			|| plugin.client.getAccountHash() != accountHash || accountHash == -1L) return;
		if (plugin.client.getTickCount() - loginTick <= LOGIN_BURST_TICKS) return;
		long server;
		try { server = plugin.client.getServerVarpLongValue(varp); }
		catch (RuntimeException e) { server = GeObservationTracker.NO_TAX; }
		observations.taxChanged(slot, event.getLongValue(), server, plugin.client.getTickCount(), System.currentTimeMillis());
		save();
	}

	private void emit(int slot, Map<String, Object> fields)
	{
		if (fields != null)
		{
			String type = (String) fields.remove("type");
			fields.put("profile_type", profileType);
			nativeTax(slot, fields.get("ge_observation"));
			serverClock(fields.get("ge_observation"));
			Player self = plugin.client == null ? null : plugin.client.getLocalPlayer();
			fields.put("rsn", self == null ? null : self.getName());
			if (accountHash != -1L)
			{
				fields.put("account_hash", Long.toString(accountHash));
			}
			plugin.events.emitEvent(type, fields);
		}
	}

	private void nativeTax(int slot, Object observation)
	{
		if (!(observation instanceof Map) || plugin.client == null || slot < 0 || slot >= SLOT_COUNT) return;
		@SuppressWarnings("unchecked") Map<String, Object> o = (Map<String, Object>) observation;
		try
		{
			o.put("native_tax_gp", plugin.client.getVarpLongValue(VarPlayerID.GE_TAX_SLOT_LONG_0 + slot));
		}
		catch (RuntimeException e)
		{
		}
		try
		{
			o.put("native_tax_server_gp", plugin.client.getServerVarpLongValue(VarPlayerID.GE_TAX_SLOT_LONG_0 + slot));
		}
		catch (RuntimeException e)
		{
		}
	}

	private void serverClock(Object observation)
	{
		if (!(observation instanceof Map) || plugin.client == null) return;
		@SuppressWarnings("unchecked") Map<String, Object> o = (Map<String, Object>) observation;
		try
		{
			int minutes = plugin.client.getVarpValue(VarPlayerID.DATE_MINUTES);
			long now = System.currentTimeMillis();
			if (minutes <= 0 || minutes != minuteValue || minuteStartedAtMs <= 0L || now - minuteStartedAtMs > MINUTE_FRESH_MS
				|| now < minuteStartedAtMs) return;
			o.put("server_date_minutes", minutes);
			o.put("server_clock_read_ms", now);
			o.put("server_minute_seen_at_ms", minuteStartedAtMs);
		}
		catch (RuntimeException e)
		{
		}
	}

	static String side(GrandExchangeOfferState s)
	{
		if (s == null)
		{
			return null;
		}
		switch (s)
		{
			case BUYING:
			case BOUGHT:
			case CANCELLED_BUY:
				return "buy";
			case SELLING:
			case SOLD:
			case CANCELLED_SELL:
				return "sell";
			default:
				return null;
		}
	}
}
