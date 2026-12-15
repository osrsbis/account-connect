package com.osrsbestinslot.export;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import java.lang.reflect.Field;
import java.util.EnumSet;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.InventoryID;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.WorldType;
import net.runelite.api.events.GameStateChanged;
import net.runelite.client.game.ItemManager;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class UploadGatingTest
{
	private static final String TOKEN = "0123456789abcdef0123456789abcdef";

	private MockWebServer server;
	private AccountConnectPlugin plugin;
	private Client client;
	private ItemManager itemManager;

	@Before
	public void setUp() throws Exception
	{
		server = new MockWebServer();
		server.start();
	}

	@After
	public void tearDown() throws Exception
	{
		server.shutdown();
	}

	private void inject(String fieldName, Object value) throws Exception
	{
		Field field = AccountConnectPlugin.class.getDeclaredField(fieldName);
		field.setAccessible(true);
		field.set(plugin, value);
	}

	private void buildPlugin() throws Exception
	{
		plugin = new AccountConnectPlugin();

		client = mock(Client.class);
		Player player = mock(Player.class);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getLocalPlayer()).thenReturn(player);
		when(client.getWorldType()).thenReturn(EnumSet.noneOf(WorldType.class));
		when(player.getName()).thenReturn("TestPlayer");
		when(player.getCombatLevel()).thenReturn(100);

		itemManager = mock(ItemManager.class);

		String baseUrl = server.url("/").toString();
		AccountConnectConfig config = new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return TOKEN;
			}

			@Override
			public String apiBaseUrl()
			{
				return baseUrl;
			}
		};

		inject("client", client);
		inject("config", config);
		inject("gson", new Gson());
		inject("okHttpClient", new OkHttpClient());
		inject("itemManager", itemManager);
	}

	private void setSkillXp(int xp)
	{
		when(client.getSkillExperience(Skill.ATTACK)).thenReturn(xp);
	}

	@Test
	public void failedGameVarsUploadDoesNotResendEveryIdleTick() throws Exception
	{
		buildPlugin();
		when(client.getRealSkillLevel(Skill.HITPOINTS)).thenReturn(10);
		when(client.getVarps()).thenReturn(new int[]{1,2});
		server.enqueue(new MockResponse().setResponseCode(200).setHeader("X-Broad-Capture", "on"));
		plugin.syncTask();
		assertNotNull(server.takeRequest(5, TimeUnit.SECONDS));
		awaitUploadedHash(plugin.uploader.lastBuiltHash, 5000);
		plugin.uploader.minUploadIntervalMillis = 600_000;
		plugin.uploader.lastSendMillis = 0;
		server.enqueue(new MockResponse().setResponseCode(500).setHeader("X-Broad-Capture", "on"));
		plugin.syncTask();
		RecordedRequest failed = server.takeRequest(5, TimeUnit.SECONDS);
		assertNotNull(failed);
		assertTrue(failed.getBody().readUtf8().contains("game_vars"));
		awaitBackoffArmed(2000);
		for (int i=0; i<4; i++) plugin.syncTask();
		plugin.uploader.forceSendSnapshot();
		assertNull("failed uploads retain backoff, including force", server.takeRequest(150, TimeUnit.MILLISECONDS));
		assertEquals(2, server.getRequestCount());
		plugin.uploader.backoffUntilMillis = 0;
		plugin.uploader.lastSendMillis = 0;
		server.enqueue(new MockResponse().setResponseCode(200).setHeader("X-Broad-Capture", "on"));
		plugin.syncTask();
		RecordedRequest retry = server.takeRequest(5, TimeUnit.SECONDS);
		assertNotNull("pending state retries after backoff", retry);
		assertTrue("a site error keeps the grant; the unsent block replays", retry.getBody().readUtf8().contains("game_vars"));
	}

	@Test
	public void closeCannotCreatePhantomLoginOrForcedSnapshot() throws Exception
	{
		buildPlugin();
		server.enqueue(new MockResponse().setResponseCode(200));
		plugin.syncTask();
		assertNotNull(server.takeRequest(5, TimeUnit.SECONDS));
		awaitUploadedHash(plugin.uploader.lastBuiltHash,5000);
		server.enqueue(new MockResponse().setResponseCode(200));
		plugin.onClientShutdown(new net.runelite.client.events.ClientShutdown());
		plugin.events.finalFlushDone.get(5, TimeUnit.SECONDS);
		plugin.events.pendingEvents.clear();
		int requests = server.getRequestCount();
		plugin.syncTask();
		plugin.uploader.forceSendSnapshot();
		assertFalse(plugin.events.pendingEvents.stream().anyMatch(e -> "login".equals(e.get("type"))));
		Thread.sleep(50);
		assertEquals(requests, server.getRequestCount());
	}

	@Test
	public void delayedOldTokenResponseCannotGrantOrAcceptTheNewIdentity() throws Exception
	{
		buildPlugin();
		java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
		java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
		server.setDispatcher(new okhttp3.mockwebserver.Dispatcher()
		{
			public MockResponse dispatch(RecordedRequest request) throws InterruptedException
			{
				entered.countDown();
				release.await(5, TimeUnit.SECONDS);
				return new MockResponse().setResponseCode(200).setHeader("X-Broad-Capture", "on");
			}
		});
		plugin.syncTask();
		assertTrue(entered.await(5, TimeUnit.SECONDS));
		inject("config", new AccountConnectConfig()
		{
			public String linkToken() { return "ffffffffffffffffffffffffffffffff"; }
		});
		release.countDown();
		Field f = AccountConnectPlugin.class.getDeclaredField("okHttpClient");
		f.setAccessible(true);
		OkHttpClient http = (OkHttpClient) f.get(plugin);
		long until = System.currentTimeMillis() + 5000;
		while (http.dispatcher().runningCallsCount() > 0 && System.currentTimeMillis() < until) Thread.sleep(10);
		assertEquals(0, http.dispatcher().runningCallsCount());
		assertFalse(plugin.grants.serverGameVarsEnabled);
		assertNull("old accept cannot mark the new identity's state uploaded", plugin.uploader.lastUploadedHash);
	}

	private void awaitUploadedHash(String expectedHash, long timeoutMillis) throws InterruptedException
	{
		long deadline = System.currentTimeMillis() + timeoutMillis;
		while (System.currentTimeMillis() < deadline)
		{
			if (expectedHash.equals(plugin.uploader.lastUploadedHash))
			{
				return;
			}
			Thread.sleep(10);
		}
		fail("lastUploadedHash never became " + expectedHash + " (was " + plugin.uploader.lastUploadedHash + ")");
	}

	private void awaitBackoffArmed(long timeoutMillis) throws InterruptedException
	{
		long deadline = System.currentTimeMillis() + timeoutMillis;
		while (System.currentTimeMillis() < deadline)
		{
			if (plugin.uploader.backoffUntilMillis > System.currentTimeMillis())
			{
				return;
			}
			Thread.sleep(10);
		}
		fail("backoff was never armed");
	}

	private static AccountConnectPlugin withToken(String token) throws Exception
	{
		AccountConnectPlugin p = new AccountConnectPlugin();
		Field field = AccountConnectPlugin.class.getDeclaredField("config");
		field.setAccessible(true);
		field.set(p, new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return token;
			}
		});
		return p;
	}

	@Test
	public void aValidTokenAllowsUploads() throws Exception
	{
		assertTrue("a valid token must allow uploads", withToken(TOKEN).uploadAllowed());
	}

	@Test
	public void noValidTokenAllowsNoUploads() throws Exception
	{
		for (String bad : new String[]{"", "   ", "not-a-token", "0123456789abcdef", null})
		{
			assertFalse("token '" + bad + "' must not allow uploads", withToken(bad).uploadAllowed());
		}
	}

	@Test
	public void configDeclaresExactlyLinkTokenApiBaseUrlAndFlipper()
	{
		java.util.Set<String> keys = new java.util.HashSet<>();
		for (java.lang.reflect.Method m : AccountConnectConfig.class.getDeclaredMethods())
		{
			net.runelite.client.config.ConfigItem item =
				m.getAnnotation(net.runelite.client.config.ConfigItem.class);
			if (item != null)
			{
				keys.add(item.keyName());
			}
		}
		assertEquals(new java.util.HashSet<>(java.util.Arrays.asList("linkToken", "apiBaseUrl", "flipper")), keys);
	}

	@Test
	public void linkTokenDescriptionIsTheApprovedText() throws Exception
	{
		String approved =
			"Paste the token from osrsbestinslot.com (Connect account) to link this client. This "
			+ "uploads YOUR OWN account to osrsbestinslot.com, a "
			+ "3rd-party server not controlled or verified by the RuneLite developers: your display "
			+ "name, account hash, account type, current world and location, skills, total and combat "
			+ "level, quests, achievement diaries, combat achievements, slayer task, collection log, "
			+ "equipment, inventory, bank, rune pouch, seed vault, Grand Exchange offers, wealth, "
			+ "spellbook, attack style, active prayers, Kourend favour and minigame points. "
			+ "It also uploads your account activity: Grand Exchange and "
			+ "general-store buys and sells, completed trades and the "
			+ "items each side exchanged, items you loot from kills and from reward chests (raids, "
			+ "Barrows, clue caskets and similar), items you drop, pick up or alch, deaths, level-ups, "
			+ "and login and logout times. Your IP address reaches the server with every upload. Clear the "
			+ "token to stop all of it.";
		net.runelite.client.config.ConfigItem item = AccountConnectConfig.class
			.getDeclaredMethod("linkToken").getAnnotation(net.runelite.client.config.ConfigItem.class);
		assertEquals(approved, item.description());
		assertEquals("", item.warning());
	}

	@Test
	public void identicalStateAcrossTicksProducesExactlyOnePost() throws Exception
	{
		buildPlugin();
		plugin.uploader.minUploadIntervalMillis = 1;
		server.enqueue(new MockResponse().setResponseCode(200));
		setSkillXp(1000);

		plugin.syncTask();
		RecordedRequest first = server.takeRequest(5, TimeUnit.SECONDS);
		assertNotNull("first tick must upload", first);
		awaitUploadedHash(plugin.uploader.lastBuiltHash, 5000);

		plugin.syncTask();
		assertNull("second tick with identical state must not upload",
			server.takeRequest(500, TimeUnit.MILLISECONDS));
		assertEquals(1, server.getRequestCount());
	}

	@Test
	public void publicClientCannotArmMediaPolicyHeartbeat() throws Exception
	{
		buildPlugin();
		plugin.uploader.minUploadIntervalMillis = 1;
		plugin.grants.serverStoreToolsEnabled = true;
		plugin.grants.serverDropRecordingEnabled = true;
		assertFalse("the public artifact cannot arm media", plugin.grants.dropRecordingEnabled());

		server.enqueue(new MockResponse().setResponseCode(200));
		setSkillXp(1000);
		plugin.syncTask();
		assertNotNull("the first tick uploads", server.takeRequest(5, TimeUnit.SECONDS));
		awaitUploadedHash(plugin.uploader.lastBuiltHash, 5000);

		plugin.syncTask();
		assertNull("an unchanged tick inside the heartbeat window must not send",
			server.takeRequest(300, TimeUnit.MILLISECONDS));
		assertEquals(1, server.getRequestCount());

		plugin.uploader.lastSendMillis =
			System.currentTimeMillis() - SnapshotUploader.DROP_RECORDING_POLICY_HEARTBEAT_MILLIS - 1L;

		server.enqueue(new MockResponse().setResponseCode(200).setHeader("X-Drop-Recording", "off"));
		plugin.syncTask();
		assertNull("an unavailable media feature must not create polling traffic",
			server.takeRequest(300, TimeUnit.MILLISECONDS));
		assertEquals(1, server.getRequestCount());

		long deadline = System.currentTimeMillis() + 5000L;
		while (System.currentTimeMillis() < deadline && plugin.grants.dropRecordingEnabled())
		{
			Thread.sleep(10);
		}
		assertFalse("and the revocation it carried must revoke the grant",
			plugin.grants.dropRecordingEnabled());
	}

	@Test
	public void anIdleClientWithoutTheGrantNeverHeartbeats() throws Exception
	{
		buildPlugin();
		plugin.uploader.minUploadIntervalMillis = 1;
		assertFalse("no grant is held", plugin.grants.dropRecordingEnabled());

		server.enqueue(new MockResponse().setResponseCode(200));
		setSkillXp(1000);
		plugin.syncTask();
		assertNotNull(server.takeRequest(5, TimeUnit.SECONDS));
		awaitUploadedHash(plugin.uploader.lastBuiltHash, 5000);

		plugin.uploader.lastSendMillis =
			System.currentTimeMillis() - SnapshotUploader.DROP_RECORDING_POLICY_HEARTBEAT_MILLIS * 10L;
		plugin.syncTask();
		plugin.syncTask();
		plugin.syncTask();
		assertNull("an ungranted client must never pay for the heartbeat",
			server.takeRequest(500, TimeUnit.MILLISECONDS));
		assertEquals(1, server.getRequestCount());
	}

	@Test
	public void anIdleGrantedClientHeartbeatsAndTheAnswerRevokesTheGrant() throws Exception
	{
		buildPlugin();
		plugin.uploader.minUploadIntervalMillis = 1;
		plugin.grants.grantApiBase = server.url("/").toString();
		String account = Long.toString(client.getAccountHash());

		server.enqueue(new MockResponse().setResponseCode(200)
			.setHeader("X-Extended-Capture", "on").setHeader("X-Extended-Capture-Account", account));
		setSkillXp(1000);
		plugin.syncTask();
		assertNotNull("the first tick uploads", server.takeRequest(5, TimeUnit.SECONDS));
		awaitUploadedHash(plugin.uploader.lastBuiltHash, 5000);
		assertTrue("the server granted extended capture to this account", plugin.grants.extendedCaptureEnabled());

		plugin.syncTask();
		assertNull("an unchanged tick inside the heartbeat window must not send",
			server.takeRequest(300, TimeUnit.MILLISECONDS));

		plugin.uploader.lastSendMillis =
			System.currentTimeMillis() - SnapshotUploader.DROP_RECORDING_POLICY_HEARTBEAT_MILLIS - 1L;
		server.enqueue(new MockResponse().setResponseCode(200));
		plugin.syncTask();
		assertNotNull("a granted idle client must heartbeat once the window elapses",
			server.takeRequest(5, TimeUnit.SECONDS));
		long deadline = System.currentTimeMillis() + 5000L;
		while (System.currentTimeMillis() < deadline && plugin.grants.extendedCaptureEnabled())
		{
			Thread.sleep(10);
		}
		assertFalse("the heartbeat's answer without the grant must revoke it", plugin.grants.extendedCaptureEnabled());

		plugin.uploader.lastSendMillis =
			System.currentTimeMillis() - SnapshotUploader.DROP_RECORDING_POLICY_HEARTBEAT_MILLIS - 1L;
		plugin.syncTask();
		assertNull("a revoked client stops heartbeating", server.takeRequest(500, TimeUnit.MILLISECONDS));
		assertEquals(2, server.getRequestCount());
	}

	@Test
	public void theHeartbeatStillHonoursA429Backoff() throws Exception
	{
		buildPlugin();
		plugin.uploader.minUploadIntervalMillis = 1;
		plugin.grants.serverStoreToolsEnabled = true;
		plugin.grants.serverDropRecordingEnabled = true;

		server.enqueue(new MockResponse().setResponseCode(200));
		setSkillXp(1000);
		plugin.syncTask();
		assertNotNull(server.takeRequest(5, TimeUnit.SECONDS));
		awaitUploadedHash(plugin.uploader.lastBuiltHash, 5000);

		plugin.uploader.backoffUntilMillis = System.currentTimeMillis() + 60_000L;
		plugin.uploader.lastSendMillis =
			System.currentTimeMillis() - SnapshotUploader.DROP_RECORDING_POLICY_HEARTBEAT_MILLIS - 1L;
		plugin.syncTask();
		assertNull("a heartbeat must never override an active backoff",
			server.takeRequest(500, TimeUnit.MILLISECONDS));
		assertEquals(1, server.getRequestCount());
	}

	@Test
	public void stateChangeSendsButNeverBeforeMinInterval() throws Exception
	{
		buildPlugin();
		long interval = 300L;
		plugin.uploader.minUploadIntervalMillis = interval;
		server.enqueue(new MockResponse().setResponseCode(200));
		server.enqueue(new MockResponse().setResponseCode(200));

		setSkillXp(1000);
		plugin.syncTask();
		assertNotNull(server.takeRequest(5, TimeUnit.SECONDS));
		awaitUploadedHash(plugin.uploader.lastBuiltHash, 5000);

		setSkillXp(2000);
		plugin.syncTask();
		assertNull("debounce must hold the send until the interval elapses",
			server.takeRequest(200, TimeUnit.MILLISECONDS));
		assertEquals(1, server.getRequestCount());

		Thread.sleep(interval + 50);
		plugin.syncTask();
		assertNotNull("once the interval elapses, the changed state must upload",
			server.takeRequest(5, TimeUnit.SECONDS));
		assertEquals(2, server.getRequestCount());
	}

	@Test
	public void volatileFieldsExcludedFromHashProduceNoSecondPost() throws Exception
	{
		buildPlugin();
		plugin.uploader.minUploadIntervalMillis = 1;
		server.enqueue(new MockResponse().setResponseCode(200));

		ItemContainer inv = mock(ItemContainer.class);
		when(inv.getItems()).thenReturn(new Item[] {new Item(995, 1000)});
		when(client.getItemContainer(InventoryID.INVENTORY)).thenReturn(inv);
		when(itemManager.getItemPrice(995)).thenReturn(1L);
		setSkillXp(1000);

		plugin.syncTask();
		assertNotNull(server.takeRequest(5, TimeUnit.SECONDS));
		awaitUploadedHash(plugin.uploader.lastBuiltHash, 5000);

		Thread.sleep(1100);
		when(itemManager.getItemPrice(995)).thenReturn(999L);

		plugin.syncTask();
		assertNull("captured_at/wealth-only differences must not trigger a re-upload",
			server.takeRequest(500, TimeUnit.MILLISECONDS));
		assertEquals(1, server.getRequestCount());
	}

	@Test
	public void rateLimitBackoffHonorsRetryAfterThenResumes() throws Exception
	{
		buildPlugin();
		plugin.uploader.minUploadIntervalMillis = 1;
		server.enqueue(new MockResponse().setResponseCode(429).setHeader("Retry-After", "2"));
		server.enqueue(new MockResponse().setResponseCode(200));

		setSkillXp(1000);
		plugin.syncTask();
		assertNotNull(server.takeRequest(5, TimeUnit.SECONDS));
		awaitBackoffArmed(5000);

		setSkillXp(2000);
		plugin.syncTask();
		assertNull("while backed off, ticks must build+track but never send",
			server.takeRequest(500, TimeUnit.MILLISECONDS));
		assertEquals(1, server.getRequestCount());

		Thread.sleep(2100);
		plugin.syncTask();
		assertNotNull("once Retry-After elapses, a changed snapshot must upload",
			server.takeRequest(5, TimeUnit.SECONDS));
		assertEquals(2, server.getRequestCount());
	}

	@Test
	public void logoutFlushSendsCachedSnapshotBypassingDebounce() throws Exception
	{
		buildPlugin();
		plugin.uploader.minUploadIntervalMillis = 120_000L;
		server.enqueue(new MockResponse().setResponseCode(200));
		server.enqueue(new MockResponse().setResponseCode(200));

		setSkillXp(1000);
		plugin.syncTask();
		assertNotNull(server.takeRequest(5, TimeUnit.SECONDS));
		awaitUploadedHash(plugin.uploader.lastBuiltHash, 5000);

		setSkillXp(2000);
		plugin.syncTask();
		assertNull("debounce blocks the scheduled tick from sending the changed state",
			server.takeRequest(200, TimeUnit.MILLISECONDS));
		assertEquals(1, server.getRequestCount());

		GameStateChanged event = new GameStateChanged();
		event.setGameState(GameState.LOGIN_SCREEN);
		plugin.onGameStateChanged(event);

		assertNotNull("logout must flush the pending changed snapshot",
			server.takeRequest(5, TimeUnit.SECONDS));
		assertEquals(2, server.getRequestCount());
	}

	private static Response policyResponse(String... headerKV)
	{
		Response.Builder b = new Response.Builder()
			.request(new Request.Builder().url("http://localhost/account-ingest").build())
			.protocol(Protocol.HTTP_1_1)
			.code(200)
			.message("OK");
		for (int i = 0; i + 1 < headerKV.length; i += 2)
		{
			b.header(headerKV[i], headerKV[i + 1]);
		}
		return b.build();
	}

	@Test
	public void serverSyncIntervalHeaderSetsAndClampsCadence() throws Exception
	{
		buildPlugin();
		plugin.grants.applyServerPolicy(policyResponse("X-Sync-Interval", "5"));
		assertEquals("server cadence directive applies", 5_000L, plugin.uploader.minUploadIntervalMillis);

		plugin.grants.applyServerPolicy(policyResponse("X-Sync-Interval", "1"));
		assertEquals("clamps up to the 5s floor", 5_000L, plugin.uploader.minUploadIntervalMillis);

		plugin.grants.applyServerPolicy(policyResponse("X-Sync-Interval", "99999"));
		assertEquals("clamps down to the 600s ceiling", 600_000L, plugin.uploader.minUploadIntervalMillis);

		long before = plugin.uploader.minUploadIntervalMillis;
		plugin.grants.applyServerPolicy(policyResponse());
		assertEquals("absent directive leaves cadence unchanged", before, plugin.uploader.minUploadIntervalMillis);

		plugin.grants.applyServerPolicy(policyResponse("X-Sync-Interval", "notanumber"));
		assertEquals("malformed directive leaves cadence unchanged", before, plugin.uploader.minUploadIntervalMillis);
	}

	@Test
	public void serverCanForceScreenshotsOffButNeverOn() throws Exception
	{
		buildPlugin();
		inject("config", new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return TOKEN;
			}
		});
		assertFalse("public media is off before the first policy response", plugin.grants.screenshotsEnabled());

		plugin.grants.applyServerPolicy(policyResponse("X-Screenshots", "off"));
		assertFalse("server force-disable overrides the local link", plugin.grants.screenshotsEnabled());

		plugin.grants.applyServerPolicy(policyResponse("X-Screenshots", "allow"));
		assertFalse("a server directive cannot widen the public artifact", plugin.grants.screenshotsEnabled());
	}

	@Test
	public void serverPauseCapsCadenceToMaxAndBeatsInterval() throws Exception
	{
		buildPlugin();
		plugin.grants.applyServerPolicy(policyResponse("X-Uploads-Enabled", "false", "X-Sync-Interval", "5"));
		assertEquals("pause soft-throttles to the 600s max", 600_000L, plugin.uploader.minUploadIntervalMillis);
	}

	@Test
	public void snapshotReportsCurrentPluginVersionOnTheWire() throws Exception
	{
		buildPlugin();
		plugin.uploader.minUploadIntervalMillis = 1;
		server.enqueue(new MockResponse().setResponseCode(200));
		setSkillXp(1000);

		plugin.syncTask();
		RecordedRequest req = server.takeRequest(5, TimeUnit.SECONDS);
		assertNotNull("first tick must upload", req);

		Map<?, ?> body = new Gson().fromJson(req.getBody().readUtf8(), Map.class);
		Map<?, ?> snapshot = (Map<?, ?>) body.get("snapshot");
		Map<?, ?> source = (Map<?, ?>) snapshot.get("source");
		String wireVersion = (String) source.get("plugin_version");

		Field f = AccountConnectPlugin.class.getDeclaredField("PLUGIN_VERSION");
		f.setAccessible(true);
		assertEquals("snapshot must report the current PLUGIN_VERSION on the wire",
			f.get(null), wireVersion);
	}

	@Test
	public void forceSendBypassesHashGateAndDebounce() throws Exception
	{
		buildPlugin();
		plugin.uploader.minUploadIntervalMillis = 120_000L;
		server.enqueue(new MockResponse().setResponseCode(200));
		server.enqueue(new MockResponse().setResponseCode(200));
		setSkillXp(1000);

		plugin.syncTask();
		assertNotNull("first tick must upload", server.takeRequest(5, TimeUnit.SECONDS));
		awaitUploadedHash(plugin.uploader.lastBuiltHash, 5000);
		assertEquals(1, server.getRequestCount());

		plugin.syncTask();
		assertNull("sanity: hash gate + debounce block the scheduled tick",
			server.takeRequest(300, TimeUnit.MILLISECONDS));
		assertEquals(1, server.getRequestCount());

		plugin.uploader.forceSendSnapshot();
		assertNotNull("force must send despite the unchanged-hash gate and the debounce",
			server.takeRequest(5, TimeUnit.SECONDS));
		assertEquals(2, server.getRequestCount());
	}

	@Test
	public void forceSendStillHonorsActiveServerBackoff() throws Exception
	{
		buildPlugin();
		plugin.uploader.minUploadIntervalMillis = 1;
		plugin.uploader.backoffUntilMillis = System.currentTimeMillis() + 60_000L;
		setSkillXp(1000);

		plugin.uploader.forceSendSnapshot();
		assertNull("force must NOT override an active server-imposed 429 backoff",
			server.takeRequest(300, TimeUnit.MILLISECONDS));
		assertEquals(0, server.getRequestCount());
	}

	@Test
	public void bankOpenForcesImmediateSend() throws Exception
	{
		buildPlugin();
		plugin.uploader.minUploadIntervalMillis = 120_000L;
		server.enqueue(new MockResponse().setResponseCode(200));
		setSkillXp(1000);

		plugin.bankVisit.handleCaptureOnOpenWidgetLoaded(12);

		assertNotNull("opening the bank must sync immediately", server.takeRequest(5, TimeUnit.SECONDS));
		assertEquals(1, server.getRequestCount());
	}

	@Test
	public void collectionLogOpenForcesImmediateSend() throws Exception
	{
		buildPlugin();
		plugin.uploader.minUploadIntervalMillis = 120_000L;
		server.enqueue(new MockResponse().setResponseCode(200));
		setSkillXp(1000);

		plugin.bankVisit.handleCaptureOnOpenWidgetLoaded(621);

		assertNotNull("opening the collection log must sync immediately",
			server.takeRequest(5, TimeUnit.SECONDS));
		assertEquals(1, server.getRequestCount());
	}

	@Test
	public void unrelatedWidgetOpenDoesNotForceSend() throws Exception
	{
		buildPlugin();
		plugin.uploader.minUploadIntervalMillis = 120_000L;
		setSkillXp(1000);

		plugin.bankVisit.handleCaptureOnOpenWidgetLoaded(161);

		assertNull("an unrelated widget open must not trigger a send",
			server.takeRequest(300, TimeUnit.MILLISECONDS));
		assertEquals(0, server.getRequestCount());
	}
}
