package com.osrsbestinslot.export;

import com.google.gson.Gson;
import com.google.inject.Provides;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.GameState;
import net.runelite.api.InventoryID;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.WorldType;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.GrandExchangeOfferChanged;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.events.ScriptPreFired;
import net.runelite.api.events.ScriptPostFired;
import net.runelite.api.events.StatChanged;
import net.runelite.api.events.WidgetClosed;
import net.runelite.api.events.WorldChanged;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ClientShutdown;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.config.RuneScapeProfileType;
import net.runelite.client.events.PlayerLootReceived;
import net.runelite.client.events.ServerNpcLoot;
import net.runelite.client.ui.overlay.infobox.InfoBoxManager;
import net.runelite.client.game.ItemManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.task.Schedule;
import net.runelite.client.ui.DrawManager;
import net.runelite.client.util.Text;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import net.runelite.api.ScriptID;
import net.runelite.api.events.ClientTick;
import net.runelite.api.events.GameObjectDespawned;
import net.runelite.api.events.GameObjectSpawned;
import net.runelite.api.events.GraphicsObjectCreated;
import net.runelite.api.events.ItemDespawned;
import net.runelite.api.events.ItemQuantityChanged;
import net.runelite.api.events.ItemSpawned;
import net.runelite.api.events.NpcDespawned;
import net.runelite.api.events.ProjectileMoved;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.ui.overlay.OverlayManager;

@Slf4j
@PluginDescriptor(
	name = "OSRS Best in Slot",
	description = "Connect your account to auto-fill the osrsbestinslot.com calculators (skills, quests, gear).",
	tags = {"osrs", "bis", "best in slot", "calculator", "gear"}
)
public class AccountConnectPlugin extends Plugin
{
	final ServerGrants grants = new ServerGrants(this);
	final SnapshotUploader uploader = new SnapshotUploader(this);
	final EventQueue events = new EventQueue(this);
	final PublicOutboxDriver outbox = new PublicOutboxDriver(this);
	final SpoolDriver spooler = new SpoolDriver(this);
	final SnapshotBuilder snapshots = new SnapshotBuilder(this);
	final DropRecorder dropRecorder = new DropRecorder(this);
	final OffBookPendings offBook = new OffBookPendings(this);
	final OwnPiles piles = new OwnPiles(this);
	final StoreTools store = new StoreTools(this);
	final SessionEvents session = new SessionEvents(this);
	final BankVisit bankVisit = new BankVisit(this);
	final Verification verify = new Verification(this);
	final KillActivity kills = new KillActivity(this);
	final TradeCapture trade = new TradeCapture(this);
	final ShopRecorder clips = new ShopRecorder(this);
	final WildernessPlayers wilderness = new WildernessPlayers(this);
	final Death death = new Death(this);
	static final int SCHEMA_V = 1;
	static final String PLUGIN_VERSION = "0.7.78";
	static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

	private static final int SCRIPT_CLOG_DRAW = 4100;
	final Set<Integer> clogObtained = new HashSet<>();
	boolean clogSeen = false;
	final AccountProgressCapture accountProgress = new AccountProgressCapture();
	final OwnHouseLayout house = new OwnHouseLayout();
	final AccountProgressCapture collectionScan = new AccountProgressCapture();
	boolean collectionSetupPending;
	int collectionLogOpenTick = -1;
	final OwnGameplayCapture ownGameplay = new OwnGameplayCapture(this::emitOwnGameplayEvent, id -> this.itemManager == null ? -1 : this.itemManager.getItemPrice(id));
	@Inject
	PluginManager pluginManager;

	boolean emitOwnGameplayEvent(Map<String,Object> observation)
	{
		if (!grants.gameplayGranted()) return false;
		String legacyType = String.valueOf(observation.get("type"));
		if (!legacyOwnCombatAllowed(legacyType)) return false;
		if (OwnEvent.handles(legacyType) && OwnEvent.wire(observation) == null) return false;
		Map<String,Object> fields = new LinkedHashMap<>(observation); fields.remove("type");
		events.emitEvent(String.valueOf(observation.get("type")), fields); return true;
	}

	boolean legacyOwnCombatAllowed(String type)
	{
		if (!"combat_hit".equals(type) && !"combat_npc_end".equals(type) && !"own_signal".equals(type)
			&& !"own_state".equals(type) && !"own_vars".equals(type)) return false;
		if (!grants.gameplayGranted() || grants.eventQueueScope != null) return false;
		return client == null || (client.getGameState() == GameState.LOGGED_IN && client.getLocalPlayer() != null
			&& Long.toString(client.getAccountHash()).equals(activeHash)
			&& RuneScapeProfileType.getCurrent(client).name().equals(activeProfileType));
	}

	boolean gameplayReady()
	{
		if (!grants.gameplayGranted()) { ownGameplay.reset(); return false; }
		return ownGameplay.ready(client, currentLinkToken() + ":" + grants.gameplayGrantEpoch);
	}

	Map<String,Object> gameplayBlock()
	{
		return gameplayReady() ? ownGameplay.snapshot() : null;
	}

	final RewardLootCapture rewardLoot = new RewardLootCapture();

	final KillContext.SlayerTasks slayerTasks = new KillContext.SlayerTasks();
	final KillContext.ActivityCounters activityCounters = new KillContext.ActivityCounters();
	final AtomicLong verificationEpoch = new AtomicLong();
	final VerificationProbe verificationProbe = new VerificationProbe();
	final EventVerification eventVerification = new EventVerification();
	final VerificationDiscovery verificationDiscovery = new VerificationDiscovery();
	String verificationMessage;
	boolean verificationMessageHandled;
	boolean discoveryEvidenceQueued;
	volatile long lastSnapshotCapturedAtMs;

	boolean progressReady()
	{
		if (!grants.progressGranted())
		{
			accountProgress.reset();
			return false;
		}
		return accountProgress.ready(client, currentLinkToken() + ":" + grants.progressGrantEpoch);
	}

	boolean collectionScanReady()
	{
		if (grants.progressGranted() || !uploadAllowed())
		{
			collectionScan.reset();
			return false;
		}
		return collectionScan.ready(client, currentLinkToken() + ":collection");
	}

	AccountProgressCapture activeCollection()
	{
		return progressReady() ? accountProgress : collectionScanReady() ? collectionScan : null;
	}

	Map<String, Object> progressBlock()
	{
		return progressReady() ? accountProgress.snapshot(client) : null;
	}
	static final int SHOP_GROUP_ID = InterfaceID.SHOPMAIN;
	static final MediaType JPEG = MediaType.parse("image/jpeg");
	final GeSlots ge = new GeSlots(this);

	@Inject
	Client client;

	@Inject
	AccountConnectConfig config;

	@Inject
	Gson gson;

	@Inject
	OkHttpClient okHttpClient;

	@Inject
	ItemManager itemManager;

	@Inject
	DrawManager drawManager;

	@Inject
	ScheduledExecutorService executor;

	@Inject
	InfoBoxManager infoBoxManager;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	ConfigManager configManager;

	@Inject
	private FlipperController flipper;

	@Inject
	ClientThread clientThread;

	static final String CONFIG_GROUP = "osrsbisexport";

	@Provides
	AccountConnectConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(AccountConnectConfig.class);
	}

	private StoreNearbyOverlay nearbyOverlay;
	private StoreResetOverlay resetOverlay;
	final AccountCaptureOverlay accountCaptureOverlay = new AccountCaptureOverlay(this);

	@Override
	protected void startUp()
	{
		if (flipper != null)
		{
			flipper.startUp(this);
		}
		outbox.publicOutboxPaused = false;
		clientClosing = false;
		removeOrphanedKeys();
		events.restorePendingEvents();
		ge.awaitingLogin = client == null || client.getGameState() != GameState.LOGGED_IN;
		if (!ge.awaitingLogin)
		{
			onClientThread(ge::seed);
		}
		if (overlayManager != null)
		{
			resetOverlay = new StoreResetOverlay(this);
			overlayManager.add(resetOverlay);
			nearbyOverlay = new StoreNearbyOverlay(this);
			overlayManager.add(nearbyOverlay);
			overlayManager.add(accountCaptureOverlay);
		}
	}

	void clearClientThreadStateOnShutdown()
	{
		grants.clearCollectionGrants();
		store.shopOpen = false;
		ge.reset();
		session.lastSkillLevel.clear();
		session.lastSkillXp.clear();
		accountProgress.reset();
		collectionScan.reset();
		ownGameplay.reset();
		store.clearResetPhaseEvidence();
	}

	static final String ORPHAN_SCREENSHOT_KEY = "uploadTradeScreenshots";

	void removeOrphanedKeys()
	{
		if (configManager == null)
		{
			return;
		}
		configManager.unsetConfiguration(CONFIG_GROUP, ORPHAN_SCREENSHOT_KEY);
	}

	@Override
	protected void shutDown()
	{
		if (flipper != null)
		{
			flipper.shutDown();
		}
		if (overlayManager != null && nearbyOverlay != null)
		{
			overlayManager.remove(nearbyOverlay);
		}
		if (overlayManager != null && resetOverlay != null)
		{
			overlayManager.remove(resetOverlay);
		}
		if (overlayManager != null) overlayManager.remove(accountCaptureOverlay);
		nearbyOverlay = null;
		resetOverlay = null;
		clips.stopShopRecording(false);
		dropRecorder.interruptDropSession();
		store.storeResetAnchorMs = 0;
		onClientThread(this::clearClientThreadStateOnShutdown);
		store.removeResetTimer();
		bankVisit.bankAtOpen = null;
		bankVisit.bankBaselinePending = false;
		bankVisit.bankGrossDeposited.clear();
		bankVisit.bankGrossWithdrawn.clear();
		bankVisit.dropBankVisit();
		events.persistPendingEvents();
		spooler.closeSpool();
	}
	volatile boolean clientClosing;
	volatile String activeRsn;
	volatile String activeProfileType;
	volatile String activeHash;
	final EventObservationContext eventObservationContext = new EventObservationContext();
	int worldLoginTick = Integer.MIN_VALUE / 2;
	static final int LOGIN_SETTLE_TICKS = 5;

	boolean loginSettled()
	{
		return client.getTickCount() - worldLoginTick >= LOGIN_SETTLE_TICKS;
	}
	static final int MEMBERS_SETTLE_TICKS = 5;
	static final Pattern MENU_TAG = Pattern.compile("<[^>]*>");
	static final int INVENTORY_CONTAINER_ID = net.runelite.api.gameval.InventoryID.INV;
	static final int EQUIP_CONTAINER_ID = net.runelite.api.gameval.InventoryID.WORN;
	static final int BANK_CONTAINER_ID = net.runelite.api.gameval.InventoryID.BANK;

	void onClientThread(Runnable r)
	{
		if (clientThread != null) clientThread.invoke(r);
		else r.run();
	}

	String currentLinkToken()
	{
		if (config == null || config.linkToken() == null)
		{
			return "";
		}
		return config.linkToken().trim();
	}

	String apiBase()
	{
		return config.apiBaseUrl() == null ? "" : config.apiBaseUrl().replaceAll("/+$", "");
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		dropRecorder.enforceDropSessionTokenIdentity();
		if (grants.broadCaptureToken != null && !grants.broadCaptureToken.equals(currentLinkToken()))
		{
			grants.setBroadCaptureGrant(null, false);
		}
		spooler.syncSpoolState();
		if (event != null && CONFIG_GROUP.equals(event.getGroup()) && "linkToken".equals(event.getKey())
			&& !trimmed(event.getOldValue()).equals(trimmed(event.getNewValue())))
		{
			grants.clearCollectionGrants();
			spooler.spoolOnTokenChangedWithoutAccount();
			outbox.revokePublicOutbox(null);
			grants.clearGameplayGrants();
			grants.setBroadCaptureGrant(null, false);
			grants.clearExtendedCaptureGrant();
			grants.accountCaptureGrant = null;
			grants.serverStoreToolsEnabled = false;
			store.removeResetTimer();
			uploader.snapshotRetryPending = false;
			bankVisit.bankEvidenceToken = null;
			bankVisit.dropBankVisit();
		}
	}

	private static String trimmed(String s)
	{
		return s == null ? "" : s.trim();
	}

	void submitShopRecordingUpload(List<byte[]> frames, List<Long> capturedAtMillis)
	{
		if (!uploadAllowed())
		{
			return;
		}
		String token = currentLinkToken();
		if (!token.matches("^[a-f0-9]{32}$") || frames == null || frames.isEmpty()
			|| capturedAtMillis == null || capturedAtMillis.size() != frames.size())
		{
			return;
		}
		final String captureAccount = activeHash;
		final List<byte[]> allFrames = new ArrayList<>(frames);
		final List<Long> allTimes = new ArrayList<>(capturedAtMillis);
		executor.submit(() ->
		{
			List<Integer> kept = ShopRecorder.selectShopRecordingFrameIndexes(
				allFrames, ShopRecorder.MAX_CLIP_FRAMES, ShopRecorder.MAX_CLIP_FRAME_BYTES, ShopRecorder.MAX_CLIP_BURST_BYTES);
			if (kept.isEmpty())
			{
				return;
			}
			String base = apiBase();
			for (int off = 0; off < kept.size(); off += ShopRecorder.CLIP_CHUNK_FRAMES)
			{
				List<Integer> idx = kept.subList(off, Math.min(off + ShopRecorder.CLIP_CHUNK_FRAMES, kept.size()));
				List<byte[]> chunk = new ArrayList<>(idx.size());
				for (int i : idx)
				{
					chunk.add(allFrames.get(i));
				}
				long chunkAtMillis = allTimes.get(idx.get(0));
				clips.postShopRecordingChunk(base, token, chunk, chunkAtMillis / 1000L, 0, false, captureAccount);
			}
		});
	}

	void scheduleClipRetry(Runnable retry, long delayMs)
	{
		executor.schedule(retry, delayMs, TimeUnit.MILLISECONDS);
	}

	String validLinkToken()
	{
		String token = currentLinkToken();
		return token.matches("^[a-f0-9]{32}$") ? token : null;
	}

	WorldPoint selfLocation()
	{
		Player self = client == null ? null : client.getLocalPlayer();
		return self == null ? null : self.getWorldLocation();
	}

	boolean activityLogActive()
	{
		return validLinkToken() != null;
	}

	boolean uploadAllowed()
	{
		return activityLogActive();
	}

	@Subscribe
	public void onClientShutdown(ClientShutdown event)
	{
		events.onClientShutdown(event);
	}

	long nowMs()
	{
		return System.currentTimeMillis();
	}

	@Schedule(period = 5, unit = ChronoUnit.SECONDS)
	public void eventFlushTask()
	{
		outbox.pumpPublicOutbox();
		spooler.pumpSpool();
		events.flushEvents();
	}

	@Schedule(period = 5, unit = ChronoUnit.SECONDS)
	public void syncTask()
	{
		uploader.syncTask();
	}

	@Subscribe
	public void onScriptPostFired(ScriptPostFired event)
	{
		if (event.getScriptId() == ScriptID.BANKMAIN_BUILD && gameplayReady())
			ownGameplay.bankTabs.built(client, System.currentTimeMillis());
		if (event.getScriptId() == 7797 && activeCollection() != null)
		{
			collectionSetupPending = true;
		}
	}

	@Subscribe
	public void onScriptPreFired(ScriptPreFired event)
	{
		if (event.getScriptId() != SCRIPT_CLOG_DRAW)
		{
			return;
		}
		if (client == null || !Integer.valueOf(0).equals(AccountProgressCapture.bit(client, client.getVarps(), 12061)))
		{
			return;
		}
		Object[] args = event.getScriptEvent() == null ? null : event.getScriptEvent().getArguments();
		AccountProgressCapture collection = activeCollection();
		if (collection != null)
		{
			collection.collectionSlot(client, args, System.currentTimeMillis() / 1000L);
		}
		if (args != null && args.length > 2 && args[1] instanceof Integer && (Integer) args[1] > 0
			&& args[2] instanceof Integer && (Integer) args[2] > 0)
		{
			clogObtained.add((Integer) args[1]);
			clogSeen = true;
		}
	}

	void refreshProfileType()
	{
		activeProfileType = client == null || client.getWorldType() == null ? "UNKNOWN"
			: RuneScapeProfileType.getCurrent(client).name();
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		session.onGameStateChanged(event);
	}

	@Subscribe
	public void onItemContainerChanged(ItemContainerChanged event)
	{
		if (OwnLootKeysCapture.supports(event.getContainerId()) && gameplayReady())
			ownGameplay.lootKeys.container(client, event.getContainerId(), event.getItemContainer(), System.currentTimeMillis());
		if (event.getContainerId() == BANK_CONTAINER_ID && gameplayReady())
			ownGameplay.bankTabs.container(event.getContainerId(), event.getItemContainer(), client.getTickCount(), System.currentTimeMillis());
		if (progressReady()) accountProgress.storageRecovery.container(client, event.getContainerId(),
			event.getItemContainer(), System.currentTimeMillis());
		snapshots.containerObservedAtMs.put(event.getContainerId(), System.currentTimeMillis());
		if (event.getContainerId() == net.runelite.api.gameval.InventoryID.POH_COSTUMES && grants.broadCaptureEnabled()) house.costumes(client);
		trade.handleTradeContainerChanged(event.getContainerId());
		if (store.shopOpen && event.getContainerId() != INVENTORY_CONTAINER_ID)
		{
			store.handleShopStockChanged(event.getItemContainer());
		}
		if (event.getContainerId() == INVENTORY_CONTAINER_ID)
		{
			ItemContainer inv = event.getItemContainer();
			long coinsAfter = snapshots.countItem(inv, SnapshotBuilder.COINS_ID);
			int tick = client == null ? 0 : client.getTickCount();
			uploader.triggerChangeBuildSeq = uploader.snapshotBuildSeq;
			try
			{
				store.resolveStorePendingsOnInventoryChange(coinsAfter, inv == null ? null : id -> snapshots.countItem(inv, id), tick);
				offBook.resolveInvDeltaPendings(inv, coinsAfter, tick);
			}
			finally
			{
				uploader.triggerChangeBuildSeq = -1;
			}
		}
		if (event.getContainerId() == INVENTORY_CONTAINER_ID && rewardLoot.armed())
		{
			kills.emitRewardLoot(client == null ? 0 : client.getTickCount(), KillActivity.inventoryCounts(event.getItemContainer()));
		}
		if (event.getContainerId() == EQUIP_CONTAINER_ID)
		{
			session.handleEquipmentChanged(event.getItemContainer());
		}
		if (event.getContainerId() == BANK_CONTAINER_ID)
		{
			snapshots.rememberBank(event.getItemContainer());
			Item[] changed = event.getItemContainer() == null ? null : event.getItemContainer().getItems();
			if (client != null && changed != null && Arrays.stream(changed).anyMatch(snapshots::realItem))
			{
				bankVisit.bankChangeTick = client.getTickCount();
			}
			bankVisit.handleBankContainerChanged(event.getItemContainer());
		}
	}

	@Subscribe
	public void onWorldChanged(WorldChanged event)
	{
		session.onWorldChanged(event);
	}

	@Subscribe
	public void onGameTick(GameTick event)
	{
		kills.trackSlayerTask();
		kills.trackActivityCounters();
		kills.readMinigameScreens();
		kills.readMinigameDialogue();
		verify.runVerification();
		events.refreshEventObservationContext();
		session.finishPendingWorldHop();
		bankVisit.finishPendingBankClose();
		bankVisit.finishPublicBankClose(false);
		if (uploader.deferredForce && uploader.snapshotsInFlight.get() == 0 && System.currentTimeMillis() >= uploader.backoffUntilMillis)
		{
			uploader.deferredForce = false;
			uploader.forceSendSnapshot(uploader.deferredForceBuildSeq == uploader.snapshotBuildSeq ? uploader.deferredForceTrigger : null);
		}
		if (!grants.fastCaptureEnabled()) uploader.fastRowsRead = -1;
		else if (loginSettled()) uploader.fastCaptureTick(accountCaptureOverlay.rows());
		if (collectionSetupPending || collectionLogOpenTick >= 0 && client.getTickCount() - collectionLogOpenTick >= 2)
		{
			collectionSetupPending = false;
			AccountProgressCapture collection = activeCollection();
			if (collection != null)
			{
				collection.collectionSetup(client, System.currentTimeMillis());
			}
		}
		AccountProgressCapture page = collectionLogOpenTick >= 0 ? activeCollection() : null;
		if (page != null) page.collectionPage(client, System.currentTimeMillis() / 1000L);
		if (gameplayReady()) ownGameplay.poll(client, System.currentTimeMillis());
		if (grants.broadCaptureEnabled()) house.tick(client, System.currentTimeMillis());
		if (progressReady())
		{
			accountProgress.poll(client, System.currentTimeMillis());
		}
		else if (collectionScanReady())
		{
			collectionScan.pollCollection(client, System.currentTimeMillis());
		}
		if (trade.tradeMainOpen && activityLogActive())
		{
			trade.captureOtherOfferWhileMainOpen();
		}
		if (store.shopOpen && activityLogActive())
		{
			store.accumulateShopNearby();
		}
		if (!ge.unkeyed.isEmpty() && client != null && client.getGameState() == GameState.LOGGED_IN)
		{
			ge.resolveUnkeyed(client.getAccountHash());
		}
		ge.flushDue();
		if (activityLogActive())
		{
			if (++session.xpFlushTicks >= SessionEvents.XP_FLUSH_TICKS)
			{
				session.xpFlushTicks = 0;
				session.flushXpGain();
			}
			session.checkRegionChange();
		}
		if (store.shopOpen && store.resetTimer == null && StoreTools.resetPhaseKnown(store.storeResetAnchorMs))
		{
			store.reArmAttempts++;
			store.showResetTimer();
		}
		if (client != null)
		{
			piles.settlePendingRemovals(client.getTickCount(), true, false);
			dropRecorder.pollDropSession();
		}
	}

	@Subscribe
	public void onWidgetLoaded(WidgetLoaded event)
	{
		trade.handleTradeWidgetLoaded(event.getGroupId());
		handleActivityWidgetLoaded(event.getGroupId());
		bankVisit.handleCaptureOnOpenWidgetLoaded(event.getGroupId());
		kills.handleChestLootWidgetLoaded(event.getGroupId());
		if (MinigameLines.SCREEN_GROUPS.contains(event.getGroupId()) && client != null)
		{
			kills.pendingMinigameScreens.put(event.getGroupId(), client.getTickCount());
		}
		if (event.getGroupId() == BankVisit.COLLECTION_LOG_GROUP_ID && client != null)
		{
			collectionLogOpenTick = client.getTickCount();
		}
	}

	void handleActivityWidgetLoaded(int groupId)
	{
		if (!activityLogActive())
		{
			return;
		}
		if (groupId == SHOP_GROUP_ID)
		{
			store.shopOpen = true;
			if (resetOverlay != null)
			{
				resetOverlay.resetAnchorForVisit();
			}
			if (nearbyOverlay != null)
			{
				nearbyOverlay.resetAnchorForVisit();
			}
			store.shopVisitNearby.clear();
			store.shopStock.clear();
			store.storeResetAnchorMs = 0;
			store.lastStockChangeMs = 0;
			store.clearResetPhaseEvidence();
			store.storeProbeItem = 0;
			store.soldThisVisit.clear();
			store.defaultStockSoldThisVisit.clear();
			store.lastSellTickThisVisit.clear();
			store.lastOwnStoreClickMs = 0;
			store.shopkeeperName = store.currentShopkeeperName();
			store.shopkeeperIndex = store.currentShopkeeperIndex();
			store.nearbyAtTx = null;
			store.accumulateShopNearby();
			clips.startShopRecording();
		}
		else if (groupId == TradeCapture.TRADE_MAIN_GROUP_ID)
		{
			trade.mainLoaded();
		}
		else if (groupId == TradeCapture.TRADE_CONFIRM_GROUP_ID)
		{
			trade.confirmLoaded();
		}
	}

	@Subscribe
	public void onWidgetClosed(WidgetClosed event)
	{
		uploader.widgetClosing = true;
		try
		{
			widgetClosed(event);
		}
		finally
		{
			uploader.widgetClosing = false;
		}
	}

	private void widgetClosed(WidgetClosed event)
	{
		if (event.getGroupId() == BankVisit.COLLECTION_LOG_GROUP_ID)
		{
			collectionSetupPending = false;
			collectionLogOpenTick = -1;
			accountProgress.collectionClosed();
			collectionScan.collectionClosed();
		}
		if (event.getGroupId() == BankVisit.BANK_GROUP_ID) accountProgress.storageRecovery.gap();
		trade.handleTradeWidgetClosed(event.getGroupId());
		bankVisit.handleBankWidgetClosed(event.getGroupId(), bankVisit.bankCloseIsTeardown());
		if (event.getGroupId() == SHOP_GROUP_ID)
		{
			store.shopOpen = false;
			store.flushStorePendingOnShopClose();
			clips.stopShopRecording(true);
			store.storeResetAnchorMs = 0;
			store.clearResetPhaseEvidence();
			store.removeResetTimer();
		}
	}

	@Subscribe
	public void onChatMessage(ChatMessage event)
	{
		if (event.getType() == ChatMessageType.GAMEMESSAGE || event.getType() == ChatMessageType.SPAM)
		{
			if (gameplayReady()) ownGameplay.activities.chat(client, event, System.currentTimeMillis());
			if (progressReady())
			{
				accountProgress.chat(event.getMessage(), System.currentTimeMillis() / 1000L);
			}
			verificationMessage = EventVerification.clean(event.getMessage());
			verificationMessageHandled = false;
			try
			{
				kills.emitParsedMilestones(Text.removeTags(event.getMessage() == null ? "" : event.getMessage()).trim());
				kills.emitKillDetail(event.getMessage());
				kills.emitProgressAndFailure(event.getMessage());
				if (!verificationMessageHandled && verify.discoveryReady())
					verify.emitDiscovery(verificationDiscovery.message(client, event.getType(), event.getMessage(), System.currentTimeMillis()));
			}
			finally { verificationMessage = null; verificationMessageHandled = false; }
			return;
		}
		if (event.getType() != ChatMessageType.TRADE)
		{
			return;
		}
		if (TradeCapture.TRADE_ACCEPTED_MESSAGE.equalsIgnoreCase(
			Text.removeTags(event.getMessage() == null ? "" : event.getMessage()).trim()))
		{
			uploader.refreshSnapshotCacheAfterTrade();
			trade.emitTradeEvent();
		}
		trade.handleTradeChat(event.getMessage());
	}

	@Subscribe
	public void onNpcDespawned(NpcDespawned event)
	{
		if (gameplayReady()) ownGameplay.endNpc(client, event.getNpc(), false, System.currentTimeMillis());
	}

	@Subscribe
	public void onHitsplatApplied(HitsplatApplied event)
	{
		if (gameplayReady()) ownGameplay.hit(client, event.getActor(), event.getHitsplat(), System.currentTimeMillis());
	}

	@Subscribe
	public void onClientTick(ClientTick event)
	{
		if (verify.discoveryReady())
			for (Map<String, Object> source : verificationDiscovery.poll(client, System.currentTimeMillis())) verify.emitDiscovery(source);
		verify.pollEventVerification();
		if (gameplayReady()) ownGameplay.interfaces.clientTick(client, System.currentTimeMillis());
	}

	@Subscribe
	public void onGameObjectSpawned(GameObjectSpawned event)
	{
		if (gameplayReady()) ownGameplay.scene.spawned(client, event.getGameObject(), System.currentTimeMillis());
	}

	@Subscribe
	public void onGameObjectDespawned(GameObjectDespawned event)
	{
		if (gameplayReady()) ownGameplay.scene.despawned(event.getGameObject());
	}

	void putWorldContext(Map<String, Object> fields)
	{
		if (fields == null || client == null)
		{
			return;
		}
		int world = client.getWorld();
		if (world > 0)
		{
			fields.put("world", world);
		}
		Set<WorldType> types = client.getWorldType();
		if (types != null)
		{
			fields.put("world_members", types.contains(WorldType.MEMBERS));
		}
	}

	@Subscribe
	public void onMenuOptionClicked(MenuOptionClicked event)
	{
		if (gameplayReady()) ownGameplay.consumption.menu(client, event);
		if (progressReady()) accountProgress.storageRecovery.menu(client, event, System.currentTimeMillis());
		if (clips.clipCapturing && store.shopOpen && StoreTools.isStoreBuyOrSell(event))
		{
			clips.storeTxThisVisit = true;
			clips.markShopRecordingMoment();
		}
		offBook.maybeArmInvDeltaPending(event);
		if (!store.shopOpen || !activityLogActive())
		{
			return;
		}
		String type = StoreTools.storeTxType(event);
		if (type == null)
		{
			return;
		}
		store.lastOwnStoreClickMs = nowMs();
		if ("store_buy".equals(type))
		{
			store.lastSelfBuyItem = event.getItemId();
			store.lastSelfBuyAtMs = System.currentTimeMillis();
		}
		int item = event.getItemId();
		if (item <= 0)
		{
			return;
		}
		String opt = event.getMenuOption();
		ItemContainer invNow = client == null ? null : client.getItemContainer(InventoryID.INVENTORY);
		long coinsBefore = snapshots.countItem(invNow, SnapshotBuilder.COINS_ID);
		long itemBefore = invNow == null ? StoreTools.UNKNOWN_ITEM_COUNT : snapshots.countItem(invNow, item);
		int tick = client == null ? 0 : client.getTickCount();
		int qty = OffBookPendings.parseTrailingQty(opt);
		store.nearbyAtTx = store.nearbyPlayersSnapshot(StoreTools.NEARBY_FIELD_CAP);
		if ("store_sell".equals(type))
		{
			if (store.soldThisVisit.add(item) && store.shopStock.getOrDefault(item, 0) > 0)
			{
				store.defaultStockSoldThisVisit.add(item);
			}
			store.lastSellTickThisVisit.put(item, tick);
			if (store.storeProbeItem == 0)
			{
				store.storeProbeItem = item;
			}
		}
		store.storePendings.values().removeIf(p -> tick - p.tick > StoreTools.STORE_PENDING_MAX_TICKS);
		StoreTools.StorePending prev = store.storePendings.remove(item);
		store.storePendings.put(item, StoreTools.mergeStorePending(prev, type, item, qty, coinsBefore, itemBefore, tick));
	}
	static final String EVENT_ID_PLACEHOLDER = "00000000000000000000000000000000";

	@Subscribe
	public void onItemSpawned(ItemSpawned event)
	{
		offBook.onItemSpawned(event);
	}

	@Subscribe
	public void onItemQuantityChanged(ItemQuantityChanged event)
	{
		offBook.onItemQuantityChanged(event);
	}

	@Subscribe
	public void onProjectileMoved(ProjectileMoved event)
	{
		piles.onProjectileMoved(event);
	}

	@Subscribe
	public void onGraphicsObjectCreated(GraphicsObjectCreated event)
	{
		piles.onGraphicsObjectCreated(event);
	}

	@Subscribe
	public void onItemDespawned(ItemDespawned event)
	{
		piles.onItemDespawned(event);
	}

	@Subscribe
	public void onActorDeath(ActorDeath event)
	{
		death.onActorDeath(event);
	}

	@Subscribe
	public void onStatChanged(StatChanged event)
	{
		session.onStatChanged(event);
	}

	@Subscribe
	public void onGrandExchangeOfferChanged(GrandExchangeOfferChanged event)
	{
		ge.offerChanged(event);
	}

	@Subscribe
	public void onVarbitChanged(net.runelite.api.events.VarbitChanged event)
	{
		ge.taxVarChanged(event);
		ge.minuteVarChanged(event);
	}

	@Subscribe
	public void onServerNpcLoot(ServerNpcLoot event)
	{
		kills.onServerNpcLoot(event);
	}

	@Subscribe
	public void onPlayerLootReceived(PlayerLootReceived event)
	{
		kills.onPlayerLootReceived(event);
	}

	static byte[] encodePng(BufferedImage image)
	{
		ByteArrayOutputStream buf = new ByteArrayOutputStream();
		try
		{
			ImageIO.write(image, "png", buf);
		}
		catch (IOException e)
		{
			log.debug("OSRS BiS image encode ({}) failed", "png", e);
			return null;
		}
		return buf.toByteArray();
	}

	static byte[] encodeJpeg(BufferedImage image)
	{
		ImageWriter writer = null;
		try (ByteArrayOutputStream buf = new ByteArrayOutputStream();
			ImageOutputStream ios = ImageIO.createImageOutputStream(buf))
		{
			writer = ImageIO.getImageWritersByFormatName("jpg").next();
			writer.setOutput(ios);
			ImageWriteParam param = writer.getDefaultWriteParam();
			param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
			param.setCompressionQuality(0.55f);
			writer.write(null, new IIOImage(image, null, null), param);
			ios.flush();
			return buf.toByteArray();
		}
		catch (Exception e)
		{
			log.debug("OSRS BiS shop recording JPEG encode failed", e);
			return null;
		}
		finally
		{
			if (writer != null)
			{
				writer.dispose();
			}
		}
	}
}
