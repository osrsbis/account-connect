package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.gameState;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.Player;
import net.runelite.api.ScriptEvent;
import net.runelite.api.Skill;
import net.runelite.api.VarbitComposition;
import net.runelite.api.WorldType;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ScriptPostFired;
import net.runelite.api.events.ScriptPreFired;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.ObjectID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.game.ItemManager;
import net.runelite.client.ui.overlay.components.LayoutableRenderableEntity;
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

public class AccountCaptureTest
{
	private static final String TOKEN = "0123456789abcdef0123456789abcdef";
	private static final String OTHER_TOKEN = "fedcba9876543210fedcba9876543210";
	private static final String C = AccountCaptureOverlay.SENT, M = AccountCaptureOverlay.MISSING;

	private MockWebServer server;
	private Path data;
	private Client client;
	private AccountConnectPlugin plugin;
	private AccountCaptureOverlay overlay;
	private final Map<Integer, ItemContainer> containers = new HashMap<>();
	private final int[] vars = new int[5000];
	private int tick = 100;
	private int houseLocation = 3;
	private int xp = 1000;
	private String token = TOKEN;
	private String apiBase;

	@Before
	public void setUp() throws Exception
	{
		server = new MockWebServer();
		server.start();
		data = Files.createTempDirectory("account-capture");
		apiBase = server.url("/api").toString();
		client = mock(Client.class);
		when(client.getVarps()).thenReturn(vars);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		Player player = mock(Player.class);
		when(player.getName()).thenReturn("Fixture Main");
		when(client.getLocalPlayer()).thenReturn(player);
		when(client.getAccountHash()).thenReturn(42L);
		when(client.getWorldType()).thenReturn(java.util.EnumSet.noneOf(WorldType.class));
		when(client.getRealSkillLevel(Skill.HITPOINTS)).thenReturn(10);
		when(client.getSkillExperience(Skill.ATTACK)).thenAnswer(i -> xp);
		when(client.getTickCount()).thenAnswer(i -> tick);
		when(client.getItemContainer(anyInt())).thenAnswer(i -> containers.get((Integer) i.getArgument(0)));
		when(client.getVarbitValue(VarbitID.POH_HOUSE_LOCATION)).thenAnswer(i -> houseLocation);
		VarbitComposition host = mock(VarbitComposition.class);
		when(host.getIndex()).thenReturn(2049);
		when(host.getLeastSignificantBit()).thenReturn(11);
		when(host.getMostSignificantBit()).thenReturn(11);
		when(client.getVarbit(12061)).thenReturn(host);
		when(client.getWidget(net.runelite.api.gameval.InterfaceID.Collection.SEARCH_TOGGLE)).thenReturn(mock(Widget.class));

		plugin = new AccountConnectPlugin();
		put("client", client);
		put("config", new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return token;
			}

			@Override
			public String apiBaseUrl()
			{
				return apiBase;
			}
		});
		put("gson", new Gson());
		put("okHttpClient", new OkHttpClient());
		put("itemManager", mock(ItemManager.class));
		put("activeHash", "42");
		plugin.grants.grantApiBase = apiBase;
		SpoolHooks.dataRoot(plugin.spooler, data);
		overlay = new AccountCaptureOverlay(plugin);
	}

	@After
	public void tearDown() throws Exception
	{
		SpoolHooks.crash(plugin.spooler);
		server.shutdown();
		EventSpoolCodecTest.deleteTree(data);
	}

	private void put(String name, Object value) throws Exception
	{
		Field f = AccountConnectPlugin.class.getDeclaredField(name);
		f.setAccessible(true);
		f.set(plugin, value);
	}

	private Response answer(String base, int code, String... headers)
	{
		Response.Builder b = new Response.Builder().request(new Request.Builder().url(base + "/account-ingest").build())
			.protocol(Protocol.HTTP_1_1).code(code).message("x");
		for (int i = 0; i < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
		return b.build();
	}

	private Response answer(int code, String... headers)
	{
		return answer(apiBase, code, headers);
	}

	private static String[] granted(String account)
	{
		return new String[]{"X-Broad-Capture", "on", "X-Account-Capture", "on", "X-Account-Capture-Account", account};
	}

	private boolean grantAndCheck()
	{
		plugin.grants.applyServerPolicy(answer(200, granted("42")), TOKEN);
		return plugin.grants.accountCaptureEnabled();
	}

	@Test
	public void theGrantOpensOnlyForThisTokenAndAccountOnTheOfficialEndpoint() throws Exception
	{
		assertFalse("off before any answer", plugin.grants.accountCaptureEnabled());
		assertTrue("the official grant for the logged-in account", grantAndCheck());

		plugin.grants.applyServerPolicy(answer(200, "X-Broad-Capture", "on"), TOKEN);
		assertFalse("the next answer without the header ends it", plugin.grants.accountCaptureEnabled());
		assertNull(plugin.grants.accountCaptureGrant);

		plugin.grants.applyServerPolicy(answer(200, granted("99")), TOKEN);
		assertFalse("a grant naming another account", plugin.grants.accountCaptureEnabled());
		plugin.grants.applyServerPolicy(answer(200, "X-Broad-Capture", "on", "X-Account-Capture", "on"), TOKEN);
		assertFalse("a grant naming no account", plugin.grants.accountCaptureEnabled());
		plugin.grants.applyServerPolicy(answer(200, "X-Broad-Capture", "on", "X-Account-Capture", "yes",
			"X-Account-Capture-Account", "42"), TOKEN);
		assertFalse("any value but on", plugin.grants.accountCaptureEnabled());
		plugin.grants.applyServerPolicy(answer(200, "X-Account-Capture", "on", "X-Account-Capture-Account", "42"), TOKEN);
		assertFalse("without broad capture (which carries the costume room)", plugin.grants.accountCaptureEnabled());

		assertTrue(grantAndCheck());
		put("activeHash", "99");
		assertFalse("off while another account is the session's", plugin.grants.accountCaptureEnabled());
		put("activeHash", "42");
		when(client.getAccountHash()).thenReturn(99L);
		assertFalse("off while the client has another account logged in", plugin.grants.accountCaptureEnabled());
		when(client.getAccountHash()).thenReturn(42L);
		assertTrue(plugin.grants.accountCaptureEnabled());

		plugin.grants.applyServerPolicy(answer(503, "X-Broad-Capture", "on"), TOKEN);
		assertTrue("a 5xx says nothing about the grant", plugin.grants.accountCaptureEnabled());
		plugin.grants.applyServerPolicy(answer(200, "X-Broad-Capture", "on"), OTHER_TOKEN);
		assertTrue("a late answer for a token this client no longer holds changes nothing", plugin.grants.accountCaptureEnabled());
		plugin.grants.applyServerPolicy(answer(403, granted("42")), TOKEN);
		assertFalse("a refused token ends it", plugin.grants.accountCaptureEnabled());
		assertNull(plugin.grants.accountCaptureGrant);
		plugin.grants.applyServerPolicy(answer(401), TOKEN);
		assertFalse(plugin.grants.accountCaptureEnabled());
	}

	@Test
	public void aTokenChangeEndsTheGrant() throws Exception
	{
		assertTrue(grantAndCheck());
		token = OTHER_TOKEN;
		assertFalse("another token is off at once", plugin.grants.accountCaptureEnabled());
		ConfigChanged change = new ConfigChanged();
		change.setGroup(AccountConnectPlugin.CONFIG_GROUP);
		change.setKey("linkToken");
		change.setOldValue(TOKEN);
		change.setNewValue(OTHER_TOKEN);
		plugin.onConfigChanged(change);
		assertNull("the change clears it", plugin.grants.accountCaptureGrant);
		token = TOKEN;
		assertFalse("A -> B -> A cannot restore it", plugin.grants.accountCaptureEnabled());
	}

	@Test
	public void onlyTheOfficialEndpointCanGrantIt() throws Exception
	{
		plugin.grants.applyServerPolicy(answer("https://example.invalid/api", 200, granted("42")), TOKEN);
		assertFalse("an answer from another server", plugin.grants.accountCaptureEnabled());
		plugin.grants.grantApiBase = ServerGrants.OFFICIAL_API_BASE;
		plugin.grants.applyServerPolicy(answer(200, granted("42")), TOKEN);
		assertFalse("a custom API base never grants it", plugin.grants.accountCaptureEnabled());
		assertNull(plugin.grants.accountCaptureGrant);

		plugin.grants.grantApiBase = apiBase;
		assertTrue(grantAndCheck());
		apiBase = "https://example.invalid/api";
		assertFalse("a grant holds only while the setting names the official endpoint", plugin.grants.accountCaptureEnabled());
	}

	private ItemContainer container(int id, int... itemIds)
	{
		ItemContainer c = mock(ItemContainer.class);
		Item[] items = new Item[itemIds.length];
		for (int i = 0; i < itemIds.length; i++) items[i] = new Item(itemIds[i], 1);
		when(c.getId()).thenReturn(id);
		when(c.getItems()).thenReturn(items);
		return c;
	}

	private void read(int id, int... itemIds)
	{
		containers.put(id, container(id, itemIds));
		plugin.snapshots.containerObservedAtMs.put(id, System.currentTimeMillis());
	}

	private void scanWholeLog()
	{
		vars[2943] = 2;
		vars[2944] = 1600;
		plugin.collectionScanReady();
		tick += 2;
		plugin.onScriptPostFired(new ScriptPostFired(7797));
		plugin.onGameTick(new GameTick());
		for (int item : new int[]{4151, 11832})
		{
			ScriptEvent e = mock(ScriptEvent.class);
			when(e.getArguments()).thenReturn(new Object[]{4100, item, 1});
			ScriptPreFired fired = new ScriptPreFired(4100);
			fired.setScriptEvent(e);
			plugin.onScriptPreFired(fired);
		}
		tick += 3;
		plugin.onGameTick(new GameTick());
	}

	@Test
	public void eachRowStateComesFromWhatThisLoginRead() throws Exception
	{
		assertArrayEquals("nothing read: the looting bag is unknown until the bank is; the login parts ride every snapshot",
			new String[]{M, M, M, M, M, C, C, C, C}, overlay.states());

		read(InventoryID.BANK, ItemID.ABYSSAL_WHIP);
		assertArrayEquals("a bank without a bag and none carried: no looting bag owned",
			new String[]{C, AccountCaptureOverlay.NOT_NEEDED, M, M, M, C, C, C, C}, overlay.states());
		containers.put(InventoryID.INV, container(InventoryID.INV, ItemID.LOOTING_BAG_OPEN));
		assertEquals("a bag in the inventory needs checking", M, overlay.states()[1]);
		containers.remove(InventoryID.INV);
		read(InventoryID.BANK, ItemID.LOOTING_BAG);
		assertEquals("a bag in the bank needs checking", M, overlay.states()[1]);

		containers.put(InventoryID.LOOTING_BAG, container(InventoryID.LOOTING_BAG, ItemID.COINS));
		assertEquals("a bag the game kept from before this login is not a read", M, overlay.states()[1]);
		read(InventoryID.LOOTING_BAG, ItemID.COINS);
		assertEquals(C, overlay.states()[1]);

		scanWholeLog();
		assertEquals("the whole collection log, verified against the game's counts", C, overlay.states()[2]);
		vars[2943] = 3;
		assertEquals("a new item since the scan: the log is no longer whole", M, overlay.states()[2]);
		vars[2943] = 2;

		houseLocation = 0;
		assertEquals(AccountCaptureOverlay.NO_HOUSE, overlay.states()[3]);
		houseLocation = 3;
		assertEquals(M, overlay.states()[3]);
		containers.put(InventoryID.POH_COSTUMES, container(InventoryID.POH_COSTUMES, ItemID.ABYSSAL_WHIP));
		assertEquals("a costume room the game kept from before this login is not a read", M, overlay.states()[3]);
		read(InventoryID.POH_COSTUMES, ItemID.ABYSSAL_WHIP);
		assertEquals("Open the seed vault.", AccountCaptureOverlay.prompt(overlay.states()));
		containers.put(InventoryID.SEED_VAULT, container(InventoryID.SEED_VAULT, ItemID.COINS));
		assertEquals("a seed vault the game kept from before this login is not a read", M, overlay.states()[4]);
		read(InventoryID.SEED_VAULT, ItemID.COINS);
		assertArrayEquals(new String[]{C, C, C, C, C, C, C, C, C}, overlay.states());
		assertNull(AccountCaptureOverlay.prompt(overlay.states()));

		containers.remove(InventoryID.BANK);
		plugin.session.onGameStateChanged(gameState(GameState.LOGIN_SCREEN));
		tick += 1;
		assertArrayEquals("a logout clears every read", new String[]{M, M, M, M, M, C, C, C, C}, overlay.states());
	}

	@Test
	public void anOwnHouseReadWithoutCostumeRoomStorageNeedsNoHouseStorageRead() throws Exception
	{
		Map<Integer, Integer> objects = new TreeMap<>();
		objects.put(ObjectID.POH_COS_ROOM_CAPE_RACK_OAK - 1, 1);
		objects.put(ObjectID.POH_COS_ROOM_CAPE_RACK_HOTSPOT, 1);
		read(InventoryID.BANK, ItemID.ABYSSAL_WHIP);
		scanWholeLog();
		assertEquals("no house read yet", M, overlay.states()[3]);
		plugin.house.layout = Fields.of("observed_at", 1L, "location", houseLocation, "rooms", new ArrayList<>(), "objects", objects);
		read(InventoryID.SEED_VAULT, ItemID.COINS);
		String[] states = overlay.states();
		assertArrayEquals("own house read, no costume-room storage in it: nothing there to read",
			new String[]{C, AccountCaptureOverlay.NOT_NEEDED, C, AccountCaptureOverlay.NOT_NEEDED, C, C, C, C, C}, states);
		assertNull("nothing missing, no prompt", AccountCaptureOverlay.prompt(states));

		for (int storage : new int[]{ObjectID.POH_COS_ROOM_CAPE_RACK_OAK, ObjectID.POH_COS_ROOM_TRESURE_CHEST_OPEN_MAHOGANY})
		{
			objects.put(storage, 1);
			assertEquals("a costume-room storage piece in the house: its items are still to read", M, overlay.states()[3]);
			assertEquals("Enter your house.", AccountCaptureOverlay.prompt(overlay.states()));
			objects.remove(storage);
		}
		objects.put(ObjectID.POH_COS_ROOM_TOY_BOX_OAK, 1);
		read(InventoryID.POH_COSTUMES, ItemID.ABYSSAL_WHIP);
		assertEquals(C, overlay.states()[3]);

		plugin.session.onGameStateChanged(gameState(GameState.LOGIN_SCREEN));
		tick += 1;
		assertEquals("a logout clears the house read too", M, overlay.states()[3]);
	}

	@Test
	public void thePromptIsTheFirstMissingRow()
	{
		String nn = AccountCaptureOverlay.NOT_NEEDED, nh = AccountCaptureOverlay.NO_HOUSE;
		assertEquals("Open your bank.", AccountCaptureOverlay.prompt(new String[]{M, M, M, M}));
		assertEquals("Check your looting bag.", AccountCaptureOverlay.prompt(new String[]{C, M, M, M}));
		assertEquals("Open your collection log.", AccountCaptureOverlay.prompt(new String[]{C, nn, M, M}));
		assertEquals("Enter your house.", AccountCaptureOverlay.prompt(new String[]{C, C, C, M}));
		assertEquals("Check your looting bag.", AccountCaptureOverlay.prompt(new String[]{C, M, C, M}));
		assertNull("nothing missing, no prompt", AccountCaptureOverlay.prompt(new String[]{C, nn, C, nh}));
		assertEquals("Open the seed vault.", AccountCaptureOverlay.prompt(new String[]{C, nn, C, nh, M, C, C, C, C}));
		assertNull("a login part not yet settled asks for nothing",
			AccountCaptureOverlay.prompt(new String[]{C, nn, C, nh, C, M, M, M, M}));
	}

	@Test
	public void theFooterFollowsTheUploader()
	{
		SnapshotUploader u = plugin.uploader;
		u.lastBuiltHash = "a";
		assertEquals("Uploading...", overlay.footer());
		u.lastUploadedHash = "a";
		assertEquals("Upload complete.", overlay.footer());
		u.lastBuiltHash = "b";
		assertEquals("a newer state not yet sent", "Uploading...", overlay.footer());
		u.snapshotRetryPending = true;
		assertEquals("Upload failed. It will retry.", overlay.footer());
		u.snapshotsInFlight.incrementAndGet();
		assertEquals("the retry is on its way", "Uploading...", overlay.footer());
	}

	private List<String> drawn() throws Exception
	{
		overlay.setClearChildren(false);
		overlay.getPanelComponent().getChildren().clear();
		assertNotNull(overlay.render(new BufferedImage(400, 300, BufferedImage.TYPE_INT_ARGB).createGraphics()));
		List<String> out = new ArrayList<>();
		for (LayoutableRenderableEntity child : overlay.getPanelComponent().getChildren())
		{
			for (String name : new String[]{"text", "left", "right"})
			{
				try
				{
					Field f = child.getClass().getDeclaredField(name);
					f.setAccessible(true);
					if (f.get(child) != null) out.add((String) f.get(child));
				}
				catch (NoSuchFieldException ignored)
				{
				}
			}
		}
		return out;
	}

	@Test
	public void thePanelDrawsOnlyTheApprovedTextAndOnlyWhenGranted() throws Exception
	{
		assertNull("off: nothing drawn", overlay.render(new BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB).createGraphics()));
		assertTrue(grantAndCheck());
		when(client.getGameState()).thenReturn(GameState.LOGIN_SCREEN);
		assertNull("not drawn at the login screen", overlay.render(new BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB).createGraphics()));
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		read(InventoryID.BANK, ItemID.ABYSSAL_WHIP);
		assertEquals(java.util.Arrays.asList("Account capture", "Bank", "Sent", "Looting bag", "Not needed", "Collection log", M,
			"House storage", M, "Seed vault", M, "Equipment", "Sent", "Inventory", "Sent", "Quests", "Sent", "Diaries", "Sent",
			"Open your collection log.", "Uploading..."), drawn());

		plugin.grants.applyServerPolicy(answer(200, "X-Broad-Capture", "on", "X-Account-Capture", "on",
			"X-Account-Capture-Account", "42", "X-Account-Capture-Saved", "bank, Collection_Log,quests,unknown_part"), TOKEN);
		assertEquals("what the server lists is Saved; an unread part it holds asks for nothing",
			java.util.Arrays.asList("Account capture", "Bank", "Saved", "Looting bag", "Not needed", "Collection log", "Saved",
			"House storage", M, "Seed vault", M, "Equipment", "Sent", "Inventory", "Sent", "Quests", "Saved", "Diaries", "Sent",
			"Enter your house.", "Uploading..."), drawn());
	}

	@Test
	public void theSavedListBelongsToItsGrant() throws Exception
	{
		plugin.grants.applyServerPolicy(answer(200, "X-Broad-Capture", "on", "X-Account-Capture", "on",
			"X-Account-Capture-Account", "42", "X-Account-Capture-Saved", "bank"), TOKEN);
		assertTrue(plugin.grants.saved("bank"));
		assertFalse("a part it did not list", plugin.grants.saved("seed_vault"));
		assertFalse("the grant itself is not a part", plugin.grants.saved(TOKEN + ":42"));
		assertTrue(grantAndCheck());
		assertTrue("a granted answer without the list keeps it", plugin.grants.saved("bank"));
		plugin.grants.applyServerPolicy(answer(200, "X-Broad-Capture", "on", "X-Account-Capture", "on",
			"X-Account-Capture-Account", "42", "X-Account-Capture-Saved", ""), TOKEN);
		assertFalse("an empty list empties it", plugin.grants.saved("bank"));
		plugin.grants.applyServerPolicy(answer(200, "X-Broad-Capture", "on", "X-Account-Capture", "on",
			"X-Account-Capture-Account", "42", "X-Account-Capture-Saved", "bank"), TOKEN);
		plugin.grants.applyServerPolicy(answer(200, granted("99")), TOKEN);
		assertFalse("a grant for another account never shows the first one's list", plugin.grants.saved("bank"));
		plugin.grants.applyServerPolicy(answer(200, granted("42")), TOKEN);
		assertFalse("nor does the first grant coming back", plugin.grants.saved("bank"));
		plugin.grants.applyServerPolicy(answer(200, "X-Broad-Capture", "on", "X-Account-Capture", "on",
			"X-Account-Capture-Account", "42", "X-Account-Capture-Saved", "bank"), TOKEN);
		plugin.grants.applyServerPolicy(answer(403), TOKEN);
		assertFalse("a refusal ends it", plugin.grants.saved("bank"));
	}

	private String nextSnapshotKeys(MockResponse answer) throws Exception
	{
		server.enqueue(answer);
		xp += 100;
		plugin.syncTask();
		RecordedRequest r = server.takeRequest(5, TimeUnit.SECONDS);
		assertNotNull(r);
		assertEquals("/api/account-ingest", r.getPath());
		for (int i = 0; i < 500 && plugin.uploader.snapshotsInFlight.get() > 0; i++) Thread.sleep(10);
		JsonObject body = new JsonParser().parse(r.getBody().readUtf8()).getAsJsonObject();
		assertEquals(new TreeSet<>(java.util.Arrays.asList("token", "snapshot")), body.keySet());
		TreeSet<String> keys = new TreeSet<>(body.getAsJsonObject("snapshot").keySet());
		keys.remove("game_vars");
		return keys.toString();
	}

	@Test
	public void theGrantSendsNothingNew() throws Exception
	{
		plugin.uploader.minUploadIntervalMillis = 1;
		read(InventoryID.POH_COSTUMES, ItemID.ABYSSAL_WHIP);
		MockResponse broadOnly = new MockResponse().setBody("{\"ok\":true}").setHeader("X-Broad-Capture", "on");
		MockResponse withGrant = broadOnly.clone().setHeader("X-Account-Capture", "on").setHeader("X-Account-Capture-Account", "42");
		String ungranted = nextSnapshotKeys(broadOnly);
		assertFalse("no broad capture yet: no costume room", ungranted.contains("poh_costume_room"));
		String broad = nextSnapshotKeys(withGrant);
		assertTrue(broad.contains("poh_costume_room"));
		assertTrue(plugin.grants.accountCaptureEnabled());
		String withAccountCapture = nextSnapshotKeys(broadOnly);
		assertFalse(plugin.grants.accountCaptureEnabled());
		assertEquals("the account capture grant adds nothing to the snapshot", broad, withAccountCapture);
		assertEquals(broad, nextSnapshotKeys(broadOnly));
	}

	private static final String[] BROAD = {"X-Broad-Capture", "on"};
	private static final String[] ACCOUNT = granted("42");
	private static final String[] FAST = {"X-Broad-Capture", "on", "X-Account-Capture", "on", "X-Account-Capture-Account", "42",
		"X-Fast-Capture", "on"};

	private void serve(String... headers)
	{
		server.setDispatcher(new okhttp3.mockwebserver.Dispatcher()
		{
			@Override
			public MockResponse dispatch(RecordedRequest request)
			{
				MockResponse r = new MockResponse().setBody("{\"ok\":true}");
				for (int i = 0; i < headers.length; i += 2) r.setHeader(headers[i], headers[i + 1]);
				return r;
			}
		});
	}

	private int sent(Runnable action) throws Exception
	{
		int before = server.getRequestCount();
		action.run();
		for (int i = 0; i < 500 && plugin.uploader.snapshotsInFlight.get() > 0; i++) Thread.sleep(10);
		return server.getRequestCount() - before;
	}

	private void loggedInWith(String... headers) throws Exception
	{
		serve(headers);
		assertEquals("the login upload", 1, sent(plugin::syncTask));
	}

	private void nextTick()
	{
		tick++;
		plugin.onGameTick(new GameTick());
	}

	private void lastSentAgo(long ms)
	{
		plugin.uploader.lastSendMillis = System.currentTimeMillis() - ms;
	}

	@Test
	public void fastCaptureNeedsTheAccountCaptureGrantAndItsOwnHeader() throws Exception
	{
		plugin.grants.applyServerPolicy(answer(200, FAST), TOKEN);
		assertTrue(plugin.grants.fastCaptureEnabled());
		plugin.grants.applyServerPolicy(answer(200, ACCOUNT), TOKEN);
		assertFalse("the next answer without X-Fast-Capture ends it", plugin.grants.fastCaptureEnabled());
		assertTrue("account capture itself stays", plugin.grants.accountCaptureEnabled());
		plugin.grants.applyServerPolicy(answer(200, "X-Broad-Capture", "on", "X-Fast-Capture", "on"), TOKEN);
		assertFalse("never without the account capture grant", plugin.grants.fastCaptureEnabled());
		plugin.grants.applyServerPolicy(answer(200, "X-Broad-Capture", "on", "X-Account-Capture", "on",
			"X-Account-Capture-Account", "42", "X-Fast-Capture", "yes"), TOKEN);
		assertFalse("any value but on", plugin.grants.fastCaptureEnabled());
		plugin.grants.applyServerPolicy(answer(200, "X-Broad-Capture", "on", "X-Account-Capture", "on",
			"X-Account-Capture-Account", "99", "X-Fast-Capture", "on"), TOKEN);
		assertFalse("a grant naming another account", plugin.grants.fastCaptureEnabled());
		plugin.grants.applyServerPolicy(answer("https://example.invalid/api", 200, FAST), TOKEN);
		assertFalse("an answer from another server", plugin.grants.fastCaptureEnabled());

		plugin.grants.applyServerPolicy(answer(200, FAST), TOKEN);
		plugin.grants.applyServerPolicy(answer(429), TOKEN);
		plugin.grants.applyServerPolicy(answer(503), TOKEN);
		assertTrue("a 429 or 5xx changes nothing", plugin.grants.fastCaptureEnabled());
		when(client.getAccountHash()).thenReturn(99L);
		assertFalse("off while another account is logged in", plugin.grants.fastCaptureEnabled());
		when(client.getAccountHash()).thenReturn(42L);
		plugin.grants.applyServerPolicy(answer(200, "X-Account-Capture", "on", "X-Account-Capture-Account", "42",
			"X-Fast-Capture", "on"), TOKEN);
		assertFalse("off without broad capture, as account capture is", plugin.grants.fastCaptureEnabled());
		plugin.grants.applyServerPolicy(answer(200, FAST), TOKEN);
		plugin.grants.applyServerPolicy(answer(403), TOKEN);
		assertFalse("a refusal ends it", plugin.grants.fastCaptureEnabled());

		plugin.grants.applyServerPolicy(answer(200, FAST), TOKEN);
		token = OTHER_TOKEN;
		assertFalse("another token is off at once", plugin.grants.fastCaptureEnabled());
		ConfigChanged change = new ConfigChanged();
		change.setGroup(AccountConnectPlugin.CONFIG_GROUP);
		change.setKey("linkToken");
		change.setOldValue(TOKEN);
		change.setNewValue(OTHER_TOKEN);
		plugin.onConfigChanged(change);
		token = TOKEN;
		assertFalse("A -> B -> A cannot restore it", plugin.grants.fastCaptureEnabled());
	}

	private void assertOrdinaryCadence() throws Exception
	{
		assertFalse(plugin.grants.fastCaptureEnabled());
		assertEquals(120_000L, plugin.uploader.minUploadIntervalMillis);
		assertEquals(120_000L, plugin.uploader.uploadIntervalMillis());
		assertEquals(900_000L, SnapshotUploader.DROP_RECORDING_POLICY_HEARTBEAT_MILLIS);
		xp += 100;
		lastSentAgo(5_001);
		assertEquals("a change 5 s after the last upload waits", 0, sent(plugin::syncTask));
		lastSentAgo(119_000);
		assertEquals("and still at 119 s", 0, sent(plugin::syncTask));
		lastSentAgo(120_001);
		assertEquals("it goes after 120 s", 1, sent(plugin::syncTask));
		lastSentAgo(900_001);
		assertEquals("unchanged: no heartbeat without the drop recording or extended capture grant", 0, sent(plugin::syncTask));
		read(InventoryID.BANK, ItemID.ABYSSAL_WHIP);
		assertEquals("a newly read part sends nothing on the next game tick", 0, sent(this::nextTick));
	}

	@Test
	public void anOrdinaryTokenKeepsTheExistingCadence() throws Exception
	{
		loggedInWith();
		assertOrdinaryCadence();
	}

	@Test
	public void theAccountCaptureGrantWithoutFastCaptureKeepsTheExistingCadence() throws Exception
	{
		loggedInWith(ACCOUNT);
		assertTrue(plugin.grants.accountCaptureEnabled());
		assertOrdinaryCadence();
		loggedInWithBroadOnlyStillOrdinary();
	}

	private void loggedInWithBroadOnlyStillOrdinary() throws Exception
	{
		serve(BROAD);
		lastSentAgo(120_001);
		xp += 100;
		assertEquals(1, sent(plugin::syncTask));
		assertFalse(plugin.grants.accountCaptureEnabled());
		assertEquals(120_000L, plugin.uploader.uploadIntervalMillis());
	}

	@Test
	public void fastCaptureSendsChangesWithinFiveSecondsOneAtATime() throws Exception
	{
		loggedInWith(FAST);
		assertTrue(plugin.grants.fastCaptureEnabled());
		assertEquals("the server's cadence is unchanged underneath", 120_000L, plugin.uploader.minUploadIntervalMillis);
		assertEquals(5_000L, plugin.uploader.uploadIntervalMillis());
		xp += 100;
		lastSentAgo(1_000);
		assertEquals("inside the 5 s floor: coalesced into the next", 0, sent(plugin::syncTask));
		lastSentAgo(5_001);
		plugin.uploader.snapshotsInFlight.incrementAndGet();
		assertEquals("one upload at a time", 0, sent(plugin::syncTask));
		plugin.uploader.snapshotsInFlight.decrementAndGet();
		assertEquals(1, sent(plugin::syncTask));
		lastSentAgo(5_001);
		assertEquals("unchanged: nothing", 0, sent(plugin::syncTask));

		xp += 100;
		plugin.uploader.backoffUntilMillis = System.currentTimeMillis() + 60_000L;
		assertEquals("a 429 backoff still wins", 0, sent(plugin::syncTask));
		plugin.uploader.backoffUntilMillis = 0;

		serve(FAST[0], FAST[1], FAST[2], FAST[3], FAST[4], FAST[5], FAST[6], FAST[7], "X-Uploads-Enabled", "false");
		assertEquals(1, sent(plugin::syncTask));
		assertTrue(plugin.grants.fastCaptureEnabled());
		assertEquals("a paused token keeps the paused cadence", 600_000L, plugin.uploader.uploadIntervalMillis());
		serve(FAST[0], FAST[1], FAST[2], FAST[3], FAST[4], FAST[5], FAST[6], FAST[7], "X-Uploads-Enabled", "true");
		xp += 100;
		lastSentAgo(600_001);
		assertEquals(1, sent(plugin::syncTask));
		assertEquals(5_000L, plugin.uploader.uploadIntervalMillis());

		serve(ACCOUNT);
		xp += 100;
		lastSentAgo(5_001);
		assertEquals(1, sent(plugin::syncTask));
		assertFalse("the grant without the header ends fast capture", plugin.grants.fastCaptureEnabled());
		assertEquals("back to the server's own cadence (the pause left 600 s, as before)", 600_000L,
			plugin.uploader.uploadIntervalMillis());
	}

	@Test
	public void theGrantArrivingAndEachNewlyReadPartSendOnTheNextTick() throws Exception
	{
		loggedInWith(ACCOUNT);
		serve(FAST);
		assertEquals("no game tick sends before fast capture", 0, sent(this::nextTick));
		plugin.grants.applyServerPolicy(answer(200, FAST), TOKEN);
		assertEquals("the grant arriving after login sends at once", 1, sent(this::nextTick));
		assertEquals("then nothing new, nothing sent", 0, sent(this::nextTick));
		read(InventoryID.BANK, ItemID.ABYSSAL_WHIP);
		assertEquals("a part read for the first time", 1, sent(this::nextTick));
		assertEquals(0, sent(this::nextTick));
		read(InventoryID.SEED_VAULT, ItemID.COINS);
		plugin.uploader.snapshotsInFlight.incrementAndGet();
		assertEquals("an upload in flight: the next sync carries it", 0, sent(this::nextTick));
		plugin.uploader.snapshotsInFlight.decrementAndGet();
		assertEquals(0, sent(this::nextTick));
		lastSentAgo(5_001);
		assertEquals(1, sent(plugin::syncTask));
	}
}
