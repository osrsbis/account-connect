package com.osrsbestinslot.export;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import net.runelite.api.Constants;
import net.runelite.api.GameState;
import net.runelite.api.ItemContainer;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.StatChanged;
import net.runelite.api.events.WorldChanged;

@RequiredArgsConstructor
final class SessionEvents
{
	private final AccountConnectPlugin plugin;

	Map<Integer, Long> equipLast;

	int lastWorld;

	final Map<String, Integer> lastSkillXp = new LinkedHashMap<>();
	final Map<String, Long> xpAccum = new LinkedHashMap<>();
	int xpFlushTicks;
	static final int XP_FLUSH_TICKS = 500;
	Integer lastRegion;
	volatile boolean sessionActive;
	volatile long sessionStartMillis;
	volatile int lastKeyboardIdleTicks;
	volatile int lastMouseIdleTicks;
	private static final long SIX_HOUR_MS = 6L * 60L * 60L * 1000L;
	private static final long SIX_HOUR_SLACK_MS = 3L * 60L * 1000L;
	static final int IDLE_LOGOUT_TICKS = (5 * 60 * 1000 - 10 * 1000) / Constants.CLIENT_TICK_LENGTH;
	final Map<String, Integer> lastSkillLevel = new HashMap<>();

	boolean trackSessionStart()
	{
		if (plugin.clientClosing) return false;
		String rsn = plugin.client.getLocalPlayer().getName();
		String hash = Long.toString(plugin.client.getAccountHash());
		if (!sessionActive || !hash.equals(plugin.activeHash))
		{
			plugin.activeRsn = rsn;
			plugin.activeHash = hash;
			plugin.outbox.endedPublicOwner = null;
			plugin.spooler.syncSpoolState();
			sessionActive = true;
			sessionStartMillis = System.currentTimeMillis();
			plugin.events.emitEvent("login", loginFields());
			return true;
		}
		plugin.activeRsn = rsn;
		return false;
	}

	private Map<String, Object> loginFields()
	{
		Map<String, Object> fields = new LinkedHashMap<>();
		Long netWorth = lastKnownNetWorth();
		if (netWorth != null)
		{
			fields.put("wealth", netWorth);
		}
		return fields;
	}

	Long lastKnownNetWorth()
	{
		Map<String, Object> snap = plugin.uploader.lastBuiltSnapshot;
		if (snap == null)
		{
			return null;
		}
		Object w = snap.get("wealth");
		if (!(w instanceof Map))
		{
			return null;
		}
		Object net = ((Map<?, ?>) w).get("net_worth_gp");
		return net instanceof Number ? ((Number) net).longValue() : null;
	}

	void trackLogout()
	{
		trackLogout(classifyLogoutReason());
	}

	void trackLogout(String reason)
	{
		if (!sessionActive)
		{
			return;
		}
		Map<String, Object> fields = new LinkedHashMap<>();
		if (sessionStartMillis > 0)
		{
			fields.put("session_ms", System.currentTimeMillis() - sessionStartMillis);
		}
		if (reason != null)
		{
			fields.put("reason", reason);
		}
		Long netWorth = lastKnownNetWorth();
		if (netWorth != null)
		{
			fields.put("wealth", netWorth);
		}
		plugin.events.emitEvent("logout", fields);
		plugin.outbox.endedPublicOwner = plugin.outbox.publicQueueContext(true);
		plugin.outbox.endedPublicToken = plugin.currentLinkToken();
		sessionActive = false;
		plugin.eventObservationContext.clear();
	}

	String classifyLogoutReason()
	{
		long sessionMs = sessionStartMillis > 0 ? System.currentTimeMillis() - sessionStartMillis : 0L;
		if (sessionMs >= SIX_HOUR_MS - SIX_HOUR_SLACK_MS)
		{
			return "six_hour_cap";
		}
		if (Math.min(lastKeyboardIdleTicks, lastMouseIdleTicks) >= IDLE_LOGOUT_TICKS)
		{
			return "idle";
		}
		return "manual";
	}

	void handleEquipmentChanged(ItemContainer worn)
	{
		if (worn == null)
		{
			return;
		}
		Map<Integer, Long> now = new LinkedHashMap<>();
		plugin.snapshots.addContainerCounts(now, worn);
		Map<Integer, Long> before = equipLast;
		equipLast = now;
		if (before == null || !plugin.activityLogActive())
		{
			return;
		}
		List<Map<String, Object>> equipped = new ArrayList<>();
		List<Map<String, Object>> unequipped = new ArrayList<>();
		for (Map.Entry<Integer, Long> e : now.entrySet())
		{
			if (!before.containsKey(e.getKey()))
			{
				equipped.add(plugin.snapshots.itemMapLong(e.getKey(), e.getValue()));
			}
		}
		for (Map.Entry<Integer, Long> e : before.entrySet())
		{
			if (!now.containsKey(e.getKey()))
			{
				unequipped.add(plugin.snapshots.itemMapLong(e.getKey(), e.getValue()));
			}
		}
		if (equipped.isEmpty() && unequipped.isEmpty())
		{
			return;
		}
		Map<String, Object> fields = new LinkedHashMap<>();
		if (!equipped.isEmpty())
		{
			fields.put("equipped", equipped);
		}
		if (!unequipped.isEmpty())
		{
			fields.put("unequipped", unequipped);
		}
		plugin.events.emitEvent("equip_change", fields);
	}

	void onWorldChanged(WorldChanged event)
	{
		if (plugin.client == null)
		{
			return;
		}
		int w = plugin.client.getWorld();
		int prev = lastWorld;
		lastWorld = w;
		if (prev != 0 && w != prev && plugin.activityLogActive())
		{
			Map<String, Object> fields = Fields.of("from", prev, "to", w);
			GameState state = plugin.client.getGameState();
			if (state == GameState.HOPPING || state == GameState.LOADING)
			{
				pendingWorldHop = fields;
				return;
			}
			plugin.events.emitEvent("world_hop", fields);
		}
	}

	Map<String, Object> pendingWorldHop;

	void finishPendingWorldHop()
	{
		Map<String, Object> hop = pendingWorldHop;
		if (hop == null || plugin.client == null || plugin.client.getGameState() != GameState.LOGGED_IN)
		{
			return;
		}
		pendingWorldHop = null;
		if (plugin.activityLogActive())
		{
			plugin.events.emitEvent("world_hop", hop);
		}
	}

	void onStatChanged(StatChanged event)
	{
		if (event.getSkill() == null)
		{
			return;
		}
		String skill = event.getSkill().getName();
		int level = event.getLevel();
		Integer prev = lastSkillLevel.put(skill, level);
		if (prev != null && level > prev && plugin.activityLogActive())
		{
			Map<String, Object> fields = Fields.of("skill", skill, "level", level);
			if (plugin.client != null)
			{
				fields.put("xp", plugin.client.getSkillExperience(event.getSkill()));
			}
			plugin.events.emitEvent("level_up", fields);
		}
		int nowXp = event.getXp();
		Integer prevXp = lastSkillXp.put(skill, nowXp);
		if (prevXp != null && nowXp > prevXp)
		{
			xpAccum.merge(skill, (long) (nowXp - prevXp), Long::sum);
		}
	}

	void flushXpGain()
	{
		if (xpAccum.isEmpty() || !plugin.activityLogActive())
		{
			return;
		}
		List<Map<String, Object>> gains = new ArrayList<>();
		long total = 0;
		for (Map.Entry<String, Long> e : xpAccum.entrySet())
		{
			Map<String, Object> g = Fields.of("skill", e.getKey(), "xp", e.getValue());
			gains.add(g);
			total += e.getValue();
		}
		xpAccum.clear();
		Map<String, Object> fields = Fields.of("gains", gains, "total", total);
		plugin.events.emitEvent("xp_gain", fields);
	}

	void checkRegionChange()
	{
		WorldPoint wp = plugin.selfLocation();
		if (wp == null)
		{
			return;
		}
		int region = wp.getRegionID();
		Integer prev = lastRegion;
		lastRegion = region;
		if (prev != null && prev != region)
		{
			Map<String, Object> fields = Fields.of("from", prev, "to", region, "x", wp.getX(), "y", wp.getY());
			plugin.events.emitEvent("region", fields);
		}
	}

	private void endWorldSession(String bankReason)
	{
		plugin.offBook.clearInvDeltaPendings();
		plugin.bankVisit.closeBankVisit(bankReason, null);
		plugin.bankVisit.endBankSession(false);
		flushXpGain();
		xpFlushTicks = 0;
		lastSkillXp.clear();
		lastSkillLevel.clear();
		xpAccum.clear();
		lastRegion = null;
		plugin.piles.groundObservationUnreliable = true;
		plugin.piles.clearGroundDrops();
		plugin.piles.clearPendingRemovals();
		plugin.dropRecorder.interruptDropSession();
	}

	void onGameStateChanged(GameStateChanged event)
	{
		GameState state = event.getGameState();
		if (state == GameState.LOADING) { plugin.accountProgress.storageRecovery.gap(); plugin.ownGameplay.sceneGap(); plugin.house.loading(); }
		if (state != GameState.LOGGED_IN && state != GameState.LOADING)
		{
			plugin.grants.clearVerificationGrant();
			plugin.bankVisit.finishPublicBankClose(true);
			plugin.collectionSetupPending = false;
			plugin.uploader.deferredForce = false;
			plugin.uploader.queuedBankSha = null;
			plugin.uploader.acceptedBankSha = null;
			plugin.collectionLogOpenTick = -1;
			plugin.snapshots.containerObservedAtMs.clear();
			plugin.snapshots.lastBankItems = null;
			plugin.bankVisit.bankChangeTick = Integer.MIN_VALUE / 2;
			plugin.accountProgress.reset();
			plugin.collectionScan.reset();
			plugin.ownGameplay.reset();
			plugin.house.reset();
			plugin.ge.observations.gap();
			plugin.slayerTasks.reset();
			plugin.activityCounters.reset();
		}
		if (plugin.clips.clipCapturing
			&& (state == GameState.HOPPING || state == GameState.LOGIN_SCREEN
				|| state == GameState.CONNECTION_LOST || state == GameState.LOGGING_IN))
		{
			plugin.clips.stopShopRecording(true);
		}
		if (state == GameState.HOPPING || state == GameState.LOGIN_SCREEN
			|| state == GameState.CONNECTION_LOST || state == GameState.LOGGING_IN)
		{
			plugin.store.shopOpen = false;
			plugin.store.storeResetAnchorMs = 0;
			plugin.store.clearResetPhaseEvidence();
			plugin.store.removeResetTimer();
		}
		switch (event.getGameState())
		{
			case LOADING:
				plugin.kills.chestLooted = false;
				plugin.kills.lastChestEmitKey = null;
				plugin.offBook.clearInvDeltaPendings();
				plugin.piles.groundObservationUnreliable = true;
				plugin.piles.clearGroundDrops();
				plugin.piles.clearPendingRemovals();
				plugin.dropRecorder.interruptDropSession();
				break;
			case HOPPING:
			case LOGGING_IN:
				plugin.clogObtained.clear();
				plugin.clogSeen = false;
				plugin.ge.awaitingLogin = true;
				plugin.trade.resetTradeState();
				equipLast = null;
				endWorldSession(BankVisit.teardownReason(event.getGameState()));
				plugin.store.shopVisitNearby.clear();
				plugin.store.shopStock.clear();
				plugin.store.storeResetAnchorMs = 0;
				plugin.store.lastStockChangeMs = 0;
				plugin.store.clearResetPhaseEvidence();
				plugin.store.storeProbeItem = 0;
				plugin.store.soldThisVisit.clear();
				plugin.store.defaultStockSoldThisVisit.clear();
				plugin.store.lastSellTickThisVisit.clear();
				plugin.store.lastOwnStoreClickMs = 0;
				plugin.store.shopkeeperName = null;
				plugin.store.shopkeeperIndex = -1;
				plugin.store.nearbyAtTx = null;
				plugin.kills.chestLooted = false;
				plugin.kills.lastChestEmitKey = null;
				break;
			case CONNECTION_LOST:
				pendingWorldHop = null;
				plugin.clogObtained.clear();
				plugin.clogSeen = false;
				plugin.ge.awaitingLogin = true;
				plugin.trade.resetTradeState();
				equipLast = null;
				endWorldSession("disconnect");
				plugin.death.resolveDeathPending(null, false);
				trackLogout("connection_lost");
				break;
			case LOGIN_SCREEN:
				plugin.ge.awaitingLogin = true;
				plugin.ge.unkeyed.clear();
				lastWorld = 0;
				pendingWorldHop = null;
				endWorldSession("logout");
				plugin.death.resolveDeathPending(null, false);
				trackLogout();
				plugin.uploader.flushPendingSnapshot();
				break;
			case LOGGED_IN:
				plugin.outbox.endedPublicOwner = null;
				plugin.refreshProfileType();
				plugin.piles.groundObservationUnreliable = false;
				if (lastWorld == 0 && plugin.client != null)
				{
					lastWorld = plugin.client.getWorld();
				}
				if (plugin.client != null && plugin.ge.awaitingLogin)
				{
					plugin.ge.loginTick = plugin.client.getTickCount();
					plugin.worldLoginTick = plugin.ge.loginTick;
				}
				plugin.ge.awaitingLogin = false;
				break;
			default:
				break;
		}
		if (state == GameState.HOPPING || state == GameState.LOGGING_IN
			|| state == GameState.LOGIN_SCREEN || state == GameState.CONNECTION_LOST)
		{
			plugin.activeProfileType = null;
			plugin.eventObservationContext.clear();
		}
	}
}
