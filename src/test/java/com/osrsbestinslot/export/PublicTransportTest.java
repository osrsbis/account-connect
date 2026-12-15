package com.osrsbestinslot.export;

import com.google.gson.Gson;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import okhttp3.*;
import okhttp3.mockwebserver.*;
import org.junit.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class PublicTransportTest
{
    private static final String TOKEN = "0123456789abcdef0123456789abcdef";
    private static final String ID = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private final Gson gson = new Gson();
    private MockWebServer server;
    private AccountConnectPlugin plugin;
    private Path data;

    @Before public void setup() throws Exception
    {
        server = new MockWebServer(); server.start();
        data = Files.createTempDirectory("public-transport");
        plugin = new AccountConnectPlugin();
        AccountConnectConfig config = mock(AccountConnectConfig.class);
        when(config.linkToken()).thenReturn(TOKEN);
        when(config.apiBaseUrl()).thenReturn(server.url("/api").toString());
        put("config", config); put("gson", gson); put("okHttpClient", new OkHttpClient());
        put("activeHash", "12345"); put("activeRsn", "OwnPlayer");
        SpoolHooks.dataRoot(plugin.spooler,data);
    }
    @After public void teardown() throws Exception
    {
        SpoolHooks.crash(plugin.spooler); server.shutdown(); EventSpoolCodecTest.deleteTree(data);
    }
    private void put(String key, Object value) throws Exception
    {
        Field f = AccountConnectPlugin.class.getDeclaredField(key); f.setAccessible(true); f.set(plugin, value);
    }
    private Response grant()
    {
        return new Response.Builder().request(new Request.Builder().url(server.url("/")).build())
            .protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .header("X-Screenshots", "allow").header("X-Clips", "allow")
            .header("X-Store-Tools", "on").header("X-Drop-Recording", "on")
            .header("X-Max-Capture", "on").header("X-Event-Spool", "on").build();
    }
    private Map<String,Object> legacyTrade()
    {
        Map<String,Object> e = new LinkedHashMap<>();
        e.put("type", "trade"); e.put("event_id", ID); e.put("ts", System.currentTimeMillis());
        e.put("account_hash", "12345"); e.put("rsn", "OwnPlayer");
        e.put("given", Arrays.asList(Map.of("id", 995, "qty", 50)));
        e.put("received", Arrays.asList(Map.of("id", 4151, "qty", 1, "name", "OTHER_CANARY")));
        e.put("counterparty", "OTHER_CANARY"); e.put("counterparty_combat_level", 99);
        e.put("surrounding_at_trade", Map.of("players", Arrays.asList(Map.of("rsn", "OTHER_CANARY"))));
        e.put("received_text", "OTHER_CANARY"); return e;
    }
    private void assertOwnTrade(RecordedRequest r)
    {
        assertNotNull(r); String body = r.getBody().readUtf8();
        assertFalse(body, body.contains("OTHER_CANARY"));
        assertFalse(body, body.contains("counterparty"));
        assertTrue(body, body.contains(ID)); assertTrue(body, body.contains("OwnPlayer"));
        assertTrue(body, body.contains("4151")); assertTrue(body, body.contains("995"));
    }
    @Test public void verificationNeedsItsOwnGrantAndTokenChangeEndsIt() throws Exception
    {
        assertFalse(plugin.grants.verificationGranted());
        plugin.events.emitEvent("verification", Map.of("area", "skills"));
        assertTrue(plugin.events.pendingEvents.isEmpty());
        Response on = new Response.Builder().request(new Request.Builder().url(server.url("/")).build())
            .protocol(Protocol.HTTP_1_1).code(200).message("OK").header("X-Verification", "on").build();
        plugin.grants.applyServerPolicy(on);
        assertTrue(plugin.grants.verificationGranted());
        assertEquals("new grants sample promptly without pretending a new game login occurred",
            "verification_ready", plugin.verificationProbe.due(System.currentTimeMillis()).trigger);
        assertFalse("row permission alone grants no images", plugin.grants.verificationFramesEnabled());
        plugin.grants.applyServerPolicy(on.newBuilder().header("X-Screenshots", "off")
            .header("X-Verification-Frames", "on").build());
        assertTrue("separate test permission survives the trade-media off switch", plugin.grants.verificationFramesEnabled());
        assertFalse("verification permission grants no trade capture", plugin.grants.screenshotsEnabled());
        plugin.grants.applyServerPolicy(on.newBuilder().header("X-Verification-Frames", "off").build());
        assertTrue(plugin.grants.verificationGranted());
        assertFalse(plugin.grants.verificationFramesEnabled());
        plugin.events.emitEvent("verification", Map.of("area", "skills", "snapshot_revision", 123L));
        assertEquals(1, plugin.events.pendingEvents.size());
        plugin.grants.applyServerPolicy(on.newBuilder().removeHeader("X-Verification").build());
        assertFalse(plugin.grants.verificationGranted());
        plugin.grants.applyServerPolicy(on.newBuilder().code(503).build());
        assertFalse(plugin.grants.verificationGranted());
        plugin.grants.applyServerPolicy(on);
        net.runelite.client.events.ConfigChanged change = new net.runelite.client.events.ConfigChanged();
        change.setGroup(AccountConnectPlugin.CONFIG_GROUP); change.setKey("linkToken");
        change.setOldValue(TOKEN); change.setNewValue("ffffffffffffffffffffffffffffffff");
        plugin.onConfigChanged(change);
        assertFalse("A -> B -> A cannot restore the earlier grant", plugin.grants.verificationGranted());
        assertFalse(plugin.grants.verificationFramesEnabled());
    }
    private void uploadFrame()
    {
        Map<String, Object> common = Fields.of("plugin_version", AccountConnectPlugin.PLUGIN_VERSION, "ref", "0123456789abcdef");
        plugin.verify.uploadVerificationFrame(plugin.verify.currentOwner(TOKEN), new byte[]{1, 2}, "0123456789abcdef", 1234000L, common, 1, false, null);
    }
    @Test public void verificationFrameUploadWorksWithoutTradeMediaPermission() throws Exception
    {
        uploadFrame();
        assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS));
        Response policy = new Response.Builder().request(new Request.Builder().url(server.url("/")).build())
            .protocol(Protocol.HTTP_1_1).code(200).message("OK").header("X-Screenshots", "off")
            .header("X-Verification", "on").header("X-Verification-Frames", "on").build();
        plugin.grants.applyServerPolicy(policy);
        server.enqueue(new MockResponse().setBody("{\"ok\":true,\"id\":1}"));
        uploadFrame();
        RecordedRequest request = server.takeRequest(3, TimeUnit.SECONDS);
        assertNotNull(request);
        assertEquals("/api/screenshot-ingest", request.getPath());
        String body = request.getBody().readUtf8();
        assertTrue(body.contains("verify")); assertTrue(body.contains("0123456789abcdef")); assertTrue(body.contains("1234"));
        assertFalse("no pairing part unless one is given", body.contains("name=\"pairing\""));
        server.enqueue(new MockResponse().setBody("{\"ok\":true,\"id\":2}"));
        plugin.verify.uploadVerificationFrame(plugin.verify.currentOwner(TOKEN), new byte[]{1, 2}, "0123456789abcdef", 1234000L,
            Fields.of("ref", "0123456789abcdef"), 1, false, "{\"v\":1,\"frame_tick\":5}");
        String paired = server.takeRequest(3, TimeUnit.SECONDS).getBody().readUtf8();
        assertTrue(paired.contains("name=\"pairing\"")); assertTrue(paired.contains("{\"v\":1,\"frame_tick\":5}"));
        plugin.grants.applyServerPolicy(policy.newBuilder().header("X-Verification-Frames", "off").build());
        uploadFrame();
        assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS));
    }
    private List<Runnable> framesGrantedWithManualRetries() throws Exception
    {
        plugin.grants.applyServerPolicy(new Response.Builder().request(new Request.Builder().url(server.url("/")).build())
            .protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .header("X-Verification", "on").header("X-Verification-Frames", "on").build());
        net.runelite.client.callback.ClientThread thread = mock(net.runelite.client.callback.ClientThread.class);
        doAnswer(i -> { ((Runnable) i.getArgument(0)).run(); return null; }).when(thread).invoke(any(Runnable.class));
        put("clientThread", thread);
        List<Runnable> retries = Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.ScheduledExecutorService executor = mock(java.util.concurrent.ScheduledExecutorService.class);
        doAnswer(i -> { retries.add(i.getArgument(0)); return null; }).when(executor)
            .schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
        put("executor", executor);
        return retries;
    }
    private static final String APP_REFUSAL = "{\"ok\":false,\"error\":\"Too many uploads for this link.\"}";
    private void awaitRetries(List<Runnable> retries, int n) throws Exception
    {
        for (int i = 0; i < 50 && retries.size() < n; i++) Thread.sleep(20);
        assertEquals(n, retries.size());
    }
    @Test public void frameRetryKeepsTheOriginalAccountAndStopsAfterAnAccountSwitch() throws Exception
    {
        List<Runnable> retries = framesGrantedWithManualRetries();
        server.enqueue(new MockResponse().setResponseCode(429).setBody(APP_REFUSAL));
        uploadFrame();
        assertTrue(server.takeRequest(3, TimeUnit.SECONDS).getBody().readUtf8().contains("12345"));
        awaitRetries(retries, 1);
        put("activeHash", "99999");
        int before = plugin.events.pendingEvents.size();
        retries.get(0).run();
        assertNull(server.takeRequest(200, TimeUnit.MILLISECONDS));
        assertEquals("no outcome row under the new account", before, plugin.events.pendingEvents.size());
    }
    @Test public void frameRetryIsNotRevivedByARevokeAndRegrant() throws Exception
    {
        List<Runnable> retries = framesGrantedWithManualRetries();
        server.enqueue(new MockResponse().setResponseCode(503).setBody("{\"ok\":false,\"error\":\"Collection policy unavailable — retry.\"}"));
        uploadFrame();
        assertNotNull(server.takeRequest(3, TimeUnit.SECONDS));
        awaitRetries(retries, 1);
        Response on = new Response.Builder().request(new Request.Builder().url(server.url("/")).build())
            .protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .header("X-Verification", "on").header("X-Verification-Frames", "on").build();
        plugin.grants.applyServerPolicy(on.newBuilder().removeHeader("X-Verification").build());
        plugin.grants.applyServerPolicy(on);
        assertTrue("granted again", plugin.grants.verificationFramesEnabled());
        retries.get(0).run();
        assertNull("a queued retry from the earlier grant stays dead", server.takeRequest(200, TimeUnit.MILLISECONDS));
    }
    @Test public void aFullWindowRetryNeedsTheExtendedGrantAgain() throws Exception
    {
        List<Runnable> retries = framesGrantedWithManualRetries();
        plugin.grants.grantApiBase = server.url("/api").toString();
        plugin.grants.setExtendedCapture(TOKEN, "12345");
        assertTrue(plugin.grants.fullWindowCaptureAllowed());
        server.enqueue(new MockResponse().setResponseCode(429).setBody(APP_REFUSAL));
        Map<String, Object> common = new LinkedHashMap<>(Map.of("plugin_version", AccountConnectPlugin.PLUGIN_VERSION, "ref", "0123456789abcdef"));
        plugin.verify.uploadVerificationFrame(plugin.verify.currentOwner(TOKEN), new byte[]{1, 2}, "0123456789abcdef", 1234000L, common, 1, true, null);
        assertNotNull("the first attempt goes while granted", server.takeRequest(3, TimeUnit.SECONDS));
        awaitRetries(retries, 1);
        plugin.grants.clearExtendedCaptureGrant();
        retries.get(0).run();
        assertNull(server.takeRequest(200, TimeUnit.MILLISECONDS));
        Map<String, Object> row = plugin.events.pendingEvents.get(plugin.events.pendingEvents.size() - 1);
        assertEquals("upload", row.get("check"));
        String results = gson.toJson(row.get("results"));
        assertTrue(results, results.contains("dropped") && results.contains("extended_grant_cleared"));
    }
    @Test public void aPublicLinkNeverUploadsAFullWindowFromEitherCapturePath() throws Exception
    {
        framesGrantedWithManualRetries();
        assertFalse(plugin.grants.fullWindowCaptureAllowed());
        Map<String, Object> common = new LinkedHashMap<>(Map.of("plugin_version", AccountConnectPlugin.PLUGIN_VERSION, "ref", "0123456789abcdef"));
        plugin.verify.uploadVerificationFrame(plugin.verify.currentOwner(TOKEN), new byte[]{1, 2}, "0123456789abcdef", 1234000L, common, 1, true, null);
        assertNull(server.takeRequest(200, TimeUnit.MILLISECONDS));
    }
    @Test public void aRegionFrameRetryNeedsNoExtendedGrant() throws Exception
    {
        List<Runnable> retries = framesGrantedWithManualRetries();
        server.enqueue(new MockResponse().setResponseCode(429).setBody(APP_REFUSAL));
        server.enqueue(new MockResponse().setBody("{\"ok\":true,\"id\":6}"));
        Map<String, Object> common = new LinkedHashMap<>(Map.of("plugin_version", AccountConnectPlugin.PLUGIN_VERSION, "ref", "0123456789abcdef"));
        plugin.verify.uploadVerificationFrame(plugin.verify.currentOwner(TOKEN), new byte[]{1, 2}, "0123456789abcdef", 1234000L, common, 1, false, null);
        assertNotNull(server.takeRequest(3, TimeUnit.SECONDS));
        awaitRetries(retries, 1);
        retries.get(0).run();
        assertNotNull("a public region frame retries as before", server.takeRequest(3, TimeUnit.SECONDS));
    }
    @Test public void frameUploadsDoNotLetOkHttpResendAfterAConnectionFailure() throws Exception
    {
        assertTrue(new OkHttpClient().retryOnConnectionFailure());
        assertFalse(plugin.verify.frameHttp().retryOnConnectionFailure());
    }
    @Test public void aNetworkFailureIsUnconfirmedAndNeverRetried() throws Exception
    {
        List<Runnable> retries = framesGrantedWithManualRetries();
        server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST));
        uploadFrame();
        assertNotNull(server.takeRequest(3, TimeUnit.SECONDS));
        for (int i = 0; i < 100 && plugin.events.pendingEvents.stream().noneMatch(r -> "upload".equals(r.get("check"))); i++) Thread.sleep(20);
        Map<String, Object> row = plugin.events.pendingEvents.stream().filter(r -> "upload".equals(r.get("check"))).findFirst().get();
        assertTrue(gson.toJson(row.get("results")).contains("unconfirmed"));
        for (Runnable r : new ArrayList<>(retries)) r.run();
        RecordedRequest again = server.takeRequest(300, TimeUnit.MILLISECONDS);
        assertTrue("one POST only", again == null || !again.getPath().endsWith("/screenshot-ingest"));
    }
    @Test public void frameRetryResendsTheSameOwnerWhileUnchanged() throws Exception
    {
        List<Runnable> retries = framesGrantedWithManualRetries();
        server.enqueue(new MockResponse().setResponseCode(429).setBody(APP_REFUSAL));
        server.enqueue(new MockResponse().setBody("{\"ok\":true,\"id\":5}"));
        uploadFrame();
        assertNotNull(server.takeRequest(3, TimeUnit.SECONDS));
        awaitRetries(retries, 1);
        retries.get(0).run();
        RecordedRequest second = server.takeRequest(3, TimeUnit.SECONDS);
        assertNotNull(second);
        String body = second.getBody().readUtf8();
        assertTrue(body.contains("12345")); assertTrue(body.contains("0123456789abcdef"));
    }
    @Test public void bareProxy503IsUnconfirmedAndNotRetried() throws Exception
    {
        List<Runnable> retries = framesGrantedWithManualRetries();
        server.enqueue(new MockResponse().setResponseCode(503).setBody("<html>Service Unavailable</html>"));
        uploadFrame();
        assertNotNull(server.takeRequest(3, TimeUnit.SECONDS));
        for (int i = 0; i < 50 && plugin.events.pendingEvents.isEmpty(); i++) Thread.sleep(20);
        Map<String, Object> row = plugin.events.pendingEvents.get(plugin.events.pendingEvents.size() - 1);
        assertEquals("upload", row.get("check"));
        assertTrue(gson.toJson(row.get("results")).contains("unconfirmed"));
        for (Runnable r : new ArrayList<>(retries)) r.run();
        RecordedRequest again = server.takeRequest(200, TimeUnit.MILLISECONDS);
        assertTrue("never retried", again == null || !again.getPath().endsWith("/screenshot-ingest"));
    }
    @Test public void extendedHeadersNeverOpenCaptureForAnOrdinaryPlayer() throws Exception
    {
        plugin.grants.grantApiBase = server.url("/api").toString();
        Response policy = new Response.Builder().request(new Request.Builder().url(server.url("/api/account-ingest")).build())
            .protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .header("X-Extended-Capture", "off").header("X-Store-Tools", "off")
            .header("X-Other-Capture", "on").header("X-Other-Account", "12345")
            .header("X-Other-Screenshots", "allow").header("X-Other-Clips", "allow")
            .header("X-Other-Recording", "on").build();
        plugin.grants.applyServerPolicy(policy);
        assertFalse(plugin.grants.extendedCaptureEnabled()); assertFalse(plugin.grants.captureEnabled());
        assertFalse(plugin.grants.screenshotsEnabled()); assertFalse(plugin.grants.shopRecordingEnabled());
        assertFalse(plugin.grants.dropRecordingEnabled()); assertFalse(plugin.grants.storeToolsEnabled());
        for (String type : new String[]{"shop_item_taken", "drop_recording_clip", "drop_recording_clip_final"})
            assertFalse(type, PublicTransport.allowsEvent(type, plugin.grants.captureEnabled()));
        plugin.events.emitEvent("trade", Map.of("given", List.of(), "received", List.of(), "counterparty", "OtherPlayer"));
        Map<String, Object> wire = PublicTransport.event(plugin.events.pendingEvents.get(0), plugin.grants.captureEnabled());
        assertNotNull(wire); assertEquals("trade", wire.get("type")); assertFalse(wire.containsKey("counterparty"));
    }
    @Test public void optionalCollectionGrantsStayWithTheResponseAccount() throws Exception
    {
        Response policy = new Response.Builder().request(new Request.Builder().url(server.url("/api/account-ingest")).build())
            .protocol(Protocol.HTTP_1_1).code(200).message("OK").header("X-Collection-Account", "12345")
            .header("X-Own-Gameplay", "on").header("X-Account-Progress", "on")
            .header("X-Kill-Detail", "on").header("X-Kill-Context", "on").build();
        plugin.grants.applyServerPolicy(policy);
        assertTrue(plugin.grants.gameplayGranted()); assertTrue(plugin.grants.progressGranted());
        assertTrue(plugin.grants.killDetailGranted()); assertTrue(plugin.grants.killContextGranted());
        put("activeHash", "999");
        assertFalse(plugin.grants.gameplayGranted()); assertFalse(plugin.grants.progressGranted());
        assertFalse(plugin.grants.killDetailGranted()); assertFalse(plugin.grants.killContextGranted());
        put("activeHash", "12345");
        plugin.grants.applyServerPolicy(policy.newBuilder().removeHeader("X-Collection-Account").build());
        assertFalse("a missing binding cannot restore an earlier account grant", plugin.grants.gameplayGranted());
    }
    @Test public void qualifiedGeCountersSurviveProjectionWithoutUnknownNestedFields()
    {
        Map<String,Object> observation = new LinkedHashMap<>();
        observation.put("delta_qty", 3L); observation.put("delta_gp", null);
        observation.put("source", "runelite_grand_exchange_offer");
        observation.put("identity", "inferred_across_gap");
        observation.put("other_player", "never upload");
        observation.put("fill_time", "invented player name");
        Map<String,Object> event = new LinkedHashMap<>();
        event.put("type", "ge_progress"); event.put("ge_observation", observation);
        Map<?,?> result = (Map<?,?>) PublicTransport.event(event).get("ge_observation");
        assertEquals(3L, result.get("delta_qty")); assertTrue(result.containsKey("delta_gp"));
        assertNull(result.get("delta_gp")); assertEquals("inferred_across_gap", result.get("identity"));
        assertFalse(result.containsKey("other_player")); assertFalse(result.containsKey("fill_time"));
        assertFalse("a retired label from an older journaled row is not sent", result.containsKey("source"));
    }
    @Test public void staleMemoryTradeIsProjectedAtDispatch() throws Exception
    {
        server.enqueue(new MockResponse().setBody("{\"ok\":true}"));
        plugin.events.pendingEvents.add(legacyTrade()); plugin.events.flushEvents();
        assertOwnTrade(server.takeRequest(3, TimeUnit.SECONDS));
    }
    @Test public void oldSpoolTradeIsProjectedAndOnlyExactAckSettlesIt() throws Exception
    {
        Path dir = data.resolve("osrsbis/spool").resolve(EventSpool.identityKey(TOKEN, "12345"));
        EventSpool old = new EventSpool(data, dir, System::currentTimeMillis,
            EventSpool.ATOMIC, EventSpool.Limits.DEFAULT, new EventSpool.Counters());
        assertTrue(old.append(ID, "trade", System.currentTimeMillis(), gson.toJson(legacyTrade())));
        old.crashForTest();
        plugin.grants.applyServerPolicy(grant()); SpoolHooks.awaitIdle(plugin.spooler);
        server.enqueue(new MockResponse().setBody("{\"ok\":true,\"stored\":1}"));
        SpoolHooks.resend(plugin); assertOwnTrade(server.takeRequest(3, TimeUnit.SECONDS));
        assertEquals(1, SpoolHooks.pendingIds(plugin.spooler).size());
        server.enqueue(new MockResponse().setBody("{\"results\":[{\"event_id\":\""+ID+"\",\"status\":\"stored\"}]}"));
        SpoolHooks.resend(plugin); assertOwnTrade(server.takeRequest(3, TimeUnit.SECONDS));
        assertEquals(0, SpoolHooks.pendingIds(plugin.spooler).size());
    }
    @Test public void remoteGrantsCannotEnablePublicMediaOrFirehose() throws Exception
    {
        assertFalse(plugin.grants.screenshotsEnabled()); assertFalse(plugin.grants.shopRecordingEnabled());
        plugin.grants.applyServerPolicy(grant());
        assertFalse(plugin.grants.screenshotsEnabled()); assertFalse(plugin.grants.shopRecordingEnabled());
        assertFalse(plugin.grants.dropRecordingEnabled());
        plugin.trade.uploadTradeScreenshot(TOKEN, new byte[]{1,2}, "confirm", plugin.activeHash);
        plugin.clips.postShopRecordingChunk(server.url("/api").toString(),TOKEN,Arrays.asList(new byte[]{1,2}),1L,0,false,plugin.activeHash);
        assertNull(server.takeRequest(200, TimeUnit.MILLISECONDS));
    }
    @Test public void cachedSnapshotDoesNotUploadSharedStorage() throws Exception
    {
        Map<String,Object> snap = new LinkedHashMap<>();
        snap.put("account", Map.of("rsn", "OwnPlayer"));
        snap.put("group_storage", Map.of("items", "OTHER_CANARY"));
        server.enqueue(new MockResponse().setBody("{\"ok\":true}"));
        plugin.uploader.postSnapshot(TOKEN,snap);
        RecordedRequest r=server.takeRequest(3,TimeUnit.SECONDS); assertNotNull(r);
        String body=r.getBody().readUtf8(); assertFalse(body,body.contains("OTHER_CANARY"));
        assertTrue(body,body.contains("OwnPlayer"));
    }
    @Test public void sharedGroupStorageIsNeverSentEvenUnderTheBroadGrant() throws Exception
    {
        plugin.grants.setBroadCaptureGrant(TOKEN, true);
        assertTrue(plugin.grants.broadCaptureEnabled());
        Map<String,Object> snap = new LinkedHashMap<>();
        snap.put("account", Map.of("rsn", "OwnPlayer"));
        snap.put("game_vars", Map.of("own", "OWN_GAME_VARS"));
        snap.put("group_storage", Map.of("items", "OTHER_CANARY"));
        server.enqueue(new MockResponse().setBody("{\"ok\":true}"));
        plugin.uploader.postSnapshot(TOKEN, snap);
        RecordedRequest r = server.takeRequest(3, TimeUnit.SECONDS); assertNotNull(r);
        String body = r.getBody().readUtf8();
        assertFalse("other group members' items never leave the client", body.contains("OTHER_CANARY"));
        assertTrue("the player's own broad blocks still go under the grant", body.contains("OWN_GAME_VARS"));
    }
    @Test public void otherPlayerContextsAreRemovedWhileOwnGeFactsSurvive() throws Exception
    {
        Map<String,Object> own = new LinkedHashMap<>(Map.of("type", "ge_sell", "event_id", ID,
            "item", 4151, "qty", 2, "gp", 2000000L, "offer_key", "own-offer", "profile_type", "LEAGUE"));
        for (String type : Arrays.asList("trade", "store_sell", "drop", "ground_removed", "loot"))
        {
            Map<String,Object> e = new LinkedHashMap<>(own); e.put("type", type);
            for (String key : Arrays.asList("counterparty", "counterparty_inferred", "nearby", "nearby_at_tx",
                "surrounding_at_drop", "surrounding_at_trade", "taken_by_candidates", "telegrab", "received_text"))
                e.put(key, Map.of("rsn", "OTHER_CANARY"));
            e.put("source_type", "player"); e.put("source_name", "OTHER_CANARY");
            plugin.events.pendingEvents.add(e);
        }
        plugin.events.pendingEvents.add(own);
        plugin.events.pendingEvents.add(Map.of("type", "fh_batch", "events", "OTHER_CANARY"));
        plugin.events.pendingEvents.add(Map.of("type", "shop_item_taken", "taken_by_candidates", "OTHER_CANARY"));
        server.enqueue(new MockResponse().setBody("{\"ok\":true}")); plugin.events.flushEvents();
        RecordedRequest r=server.takeRequest(3,TimeUnit.SECONDS); assertNotNull(r);
        String wire=r.getBody().readUtf8(); assertFalse(wire, wire.contains("OTHER_CANARY"));
        Map<?,?> body=gson.fromJson(wire,Map.class); List<?> events=(List<?>)body.get("events");
        assertEquals(6, events.size());
        Map<?,?> ge=(Map<?,?>)events.get(5);
        assertEquals("own-offer", ge.get("offer_key")); assertEquals("LEAGUE", ge.get("profile_type"));
        assertEquals(2000000.0, ge.get("gp")); assertEquals(2.0, ge.get("qty"));
    }
    @Test public void prohibitedLegacySpoolRowIsQuarantinedLocallyWithoutFakeAck() throws Exception
    {
        Path dir=data.resolve("osrsbis/spool").resolve(EventSpool.identityKey(TOKEN,"12345"));
        EventSpool old=new EventSpool(data,dir,System::currentTimeMillis,
            EventSpool.ATOMIC,EventSpool.Limits.DEFAULT,new EventSpool.Counters());
        Map<String,Object> e=legacyTrade(); e.put("type","shop_item_taken");
        assertTrue(old.append(ID,"shop_item_taken",System.currentTimeMillis(),gson.toJson(e))); old.crashForTest();
        plugin.grants.applyServerPolicy(grant()); SpoolHooks.awaitIdle(plugin.spooler);
        SpoolHooks.resend(plugin);
        assertNull(server.takeRequest(200,TimeUnit.MILLISECONDS));
        assertEquals(0,SpoolHooks.pendingIds(plugin.spooler).size());
        assertEquals(1L,plugin.events.captureHealthSnapshot().get("spool_quarantined_total"));
        try (java.util.stream.Stream<Path> files=Files.walk(dir))
        {
            assertFalse("no copy of a rejected row is kept",files.anyMatch(f -> f.getFileName().toString().contains("quarantine")));
        }
    }

    @Test public void bankPairsKeepTheirExactManifestOnMemoryAndLegacyReplay() throws Exception
    {
        List<long[]> pairs=Arrays.asList(new long[]{995,5000}, new long[]{4151,1});
        String expected=BankVisitManifest.json(pairs);
        String hash=BankVisitManifest.sha256(pairs);
        Map<String,Object> bank=new LinkedHashMap<>(Map.of("type","bank_visit_manifest_chunk",
            "event_id",ID,"account_hash","12345","items",pairs,"manifest_sha256",hash));
        server.enqueue(new MockResponse().setBody("{\"ok\":true}"));
        plugin.events.pendingEvents.add(bank); plugin.events.flushEvents();
        RecordedRequest memory=server.takeRequest(3,TimeUnit.SECONDS); assertNotNull(memory);
        com.google.gson.JsonObject sent=new com.google.gson.JsonParser().parse(memory.getBody().readUtf8())
            .getAsJsonObject().getAsJsonArray("events").get(0).getAsJsonObject();
        assertEquals(expected,sent.get("items").toString()); assertEquals(hash,sent.get("manifest_sha256").getAsString());
        Path dir=data.resolve("osrsbis/spool").resolve(EventSpool.identityKey(TOKEN,"12345"));
        EventSpool old=new EventSpool(data,dir,System::currentTimeMillis,
            EventSpool.ATOMIC,EventSpool.Limits.DEFAULT,new EventSpool.Counters());
        assertTrue(old.append(ID,"bank_visit_manifest_chunk",System.currentTimeMillis(),gson.toJson(bank)));old.crashForTest();
        plugin.grants.applyServerPolicy(grant());SpoolHooks.awaitIdle(plugin.spooler);
        server.enqueue(new MockResponse().setBody("{\"ok\":true}"));SpoolHooks.resend(plugin);
        RecordedRequest replay=server.takeRequest(3,TimeUnit.SECONDS); assertNotNull(replay);
        sent=new com.google.gson.JsonParser().parse(replay.getBody().readUtf8())
            .getAsJsonObject().getAsJsonArray("events").get(0).getAsJsonObject();
        assertEquals(expected,sent.get("items").toString());assertEquals(hash,sent.get("manifest_sha256").getAsString());
    }

    private Response extendedAnswer(String grantCapture, String grantAccount)
    {
        plugin.grants.grantApiBase = server.url("/api").toString();
        Response.Builder b = grant().newBuilder().request(new Request.Builder().url(server.url("/api/account-ingest")).build());
        if (grantCapture != null) b.header("X-Extended-Capture", grantCapture);
        if (grantAccount != null) b.header("X-Extended-Capture-Account", grantAccount);
        return b.build();
    }
    private void assertNoExtendedCapture(String why)
    {
        assertFalse(why, plugin.grants.extendedCaptureEnabled());
        assertFalse(why, plugin.grants.screenshotsEnabled()); assertFalse(why, plugin.grants.shopRecordingEnabled());
        assertFalse(why, plugin.grants.dropRecordingEnabled());
    }

    private net.runelite.api.Client loggedIn()
    {
        net.runelite.api.Client client = mock(net.runelite.api.Client.class);
        when(client.getAccountHash()).thenReturn(12345L);
        return client;
    }

    @Test public void onlyTheServerGrantForThisAccountOpensExtendedCapture() throws Exception
    {
        put("client", loggedIn());
        plugin.grants.applyServerPolicy(extendedAnswer("on", null), TOKEN);
        assertNoExtendedCapture("a grant that names no account");
        plugin.grants.applyServerPolicy(extendedAnswer("on", "99999"), TOKEN);
        assertNoExtendedCapture("a grant for another account");
        plugin.grants.applyServerPolicy(extendedAnswer("on", "12345"), "fedcba9876543210fedcba9876543210");
        assertNoExtendedCapture("a late answer for a token this client no longer holds");
        plugin.grants.applyServerPolicy(extendedAnswer("yes", "12345"), TOKEN);
        assertNoExtendedCapture("any value but on");

        plugin.grants.applyServerPolicy(extendedAnswer("on", "12345"), TOKEN);
        assertTrue(plugin.grants.extendedCaptureEnabled());
        assertTrue(plugin.grants.screenshotsEnabled()); assertTrue(plugin.grants.shopRecordingEnabled()); assertTrue(plugin.grants.dropRecordingEnabled());

        put("activeHash", "99999");
        assertNoExtendedCapture("another account logged in on the same client");
        put("activeHash", "12345");
        assertTrue(plugin.grants.extendedCaptureEnabled());
        plugin.grants.applyServerPolicy(new Response.Builder().request(new Request.Builder().url(server.url("/api/account-ingest")).build())
            .protocol(Protocol.HTTP_1_1).code(503).message("busy").build(), TOKEN);
        assertTrue("a server error says nothing about the grant", plugin.grants.extendedCaptureEnabled());
        plugin.grants.applyServerPolicy(grant(), TOKEN);
        assertNoExtendedCapture("the next accepted upload without the grant ends it");
        plugin.grants.applyServerPolicy(extendedAnswer("on", "12345"), TOKEN);
        plugin.grants.applyServerPolicy(new Response.Builder().request(new Request.Builder().url(server.url("/api/account-ingest")).build())
            .protocol(Protocol.HTTP_1_1).code(403).message("revoked").build(), TOKEN);
        assertNoExtendedCapture("a revoked token");
        plugin.grants.applyServerPolicy(extendedAnswer("on", "12345"), TOKEN);
        plugin.grants.applyServerPolicy(new Response.Builder().request(new Request.Builder().url(server.url("/api/account-ingest")).build())
            .protocol(Protocol.HTTP_1_1).code(413).message("too large").build(), TOKEN);
        assertNoExtendedCapture("any other refusal");
    }

    @Test public void onlyTheOfficialServerCanGrantExtendedCapture() throws Exception
    {
        assertEquals("https://www.osrsbestinslot.com/wp-json/osrsbis/v1", ServerGrants.OFFICIAL_API_BASE);
        assertEquals("the default endpoint is the official one", ServerGrants.OFFICIAL_API_BASE, plugin.grants.grantApiBase);
        put("client", loggedIn());
        server.enqueue(new MockResponse().setBody("{\"ok\":true}")
            .setHeader("X-Extended-Capture", "on").setHeader("X-Extended-Capture-Account", "12345")
            .setHeader("X-Store-Tools", "on").setHeader("X-Drop-Recording", "on"));
        Map<String,Object> snap = new LinkedHashMap<>(); snap.put("account", Map.of("rsn", "OwnPlayer"));
        plugin.uploader.postSnapshot(TOKEN, snap);
        assertNotNull(server.takeRequest(3, TimeUnit.SECONDS));
        for (int i = 0; i < 100 && !plugin.grants.serverStoreToolsEnabled; i++) Thread.sleep(10);
        assertTrue("the answer was applied", plugin.grants.serverStoreToolsEnabled);
        assertFalse("a player's own server cannot show the shop overlays", plugin.grants.storeToolsEnabled());
        assertNoExtendedCapture("a player's own server granted extended capture");

        plugin.grants.applyServerPolicy(extendedAnswer("on", "12345"), TOKEN);
        assertTrue(plugin.grants.extendedCaptureEnabled());
        AccountConnectConfig moved = mock(AccountConnectConfig.class);
        when(moved.linkToken()).thenReturn(TOKEN); when(moved.apiBaseUrl()).thenReturn("https://example.invalid/api");
        put("config", moved);
        assertNoExtendedCapture("the setting now names another server");
    }

    @Test public void aRelogToAnotherAccountEndsExtendedCaptureAtOnce() throws Exception
    {
        net.runelite.api.Client client = mock(net.runelite.api.Client.class); put("client", client);
        when(client.getAccountHash()).thenReturn(12345L);
        plugin.grants.applyServerPolicy(extendedAnswer("on", "12345"), TOKEN);
        assertTrue(plugin.grants.extendedCaptureEnabled());
        when(client.getAccountHash()).thenReturn(67890L);
        assertNoExtendedCapture("another account is logged in, activeHash not yet updated");
    }

    @Test public void onlyAGrantedRowCarriesOtherPlayers()
    {
        Map<String,Object> trade = legacyTrade();
        trade.put("__upload_token_fp", "local");
        Map<String,Object> pub = PublicTransport.event(trade, false);
        assertFalse(pub.toString(), pub.toString().contains("OTHER_CANARY"));
        Map<String,Object> granted = PublicTransport.event(trade, true);
        assertEquals("OTHER_CANARY", granted.get("counterparty"));
        assertEquals("OTHER_CANARY", granted.get("received_text"));
        assertFalse("local queue keys never leave", granted.containsKey("__upload_token_fp"));
        Map<String,Object> taken = new LinkedHashMap<>();
        taken.put("type", "shop_item_taken"); taken.put("event_id", ID); taken.put("item", 1);
        taken.put("taken_by_candidates", Arrays.asList(Map.of("rsn", "OTHER_CANARY")));
        assertNull("a player never sends shop_item_taken", PublicTransport.event(taken, false));
        assertNotNull(PublicTransport.event(taken, true));
    }

    @Test public void emittedRowsCarryOtherPlayersOnlyUnderTheExtendedGrant() throws Exception
    {
        Map<String,Object> fields = legacyTrade();
        for (String k : Arrays.asList("type", "event_id", "ts", "account_hash", "rsn")) fields.remove(k);
        Map<String,Object> taken = new LinkedHashMap<>();
        taken.put("item", 1); taken.put("taken_by_candidates", Arrays.asList(Map.of("rsn", "OTHER_CANARY")));

        plugin.events.emitEvent("trade", new LinkedHashMap<>(fields));
        plugin.events.emitEvent("shop_item_taken", new LinkedHashMap<>(taken));
        assertEquals("a player's shop_item_taken is never queued", 1, plugin.events.pendingEvents.size());
        assertFalse(plugin.events.pendingEvents.toString(), plugin.events.pendingEvents.toString().contains("OTHER_CANARY"));

        plugin.events.pendingEvents.clear();
        plugin.grants.applyServerPolicy(extendedAnswer("on", "12345"), TOKEN);
        plugin.events.emitEvent("trade", new LinkedHashMap<>(fields));
        plugin.events.emitEvent("shop_item_taken", new LinkedHashMap<>(taken));
        SpoolHooks.awaitIdle(plugin.spooler);
        assertEquals(2, plugin.events.pendingEvents.size());
        assertEquals("OTHER_CANARY", plugin.events.pendingEvents.get(0).get("counterparty"));
        assertEquals("shop_item_taken", plugin.events.pendingEvents.get(1).get("type"));
    }

    @Test public void publicCollectorsNeverReadOtherPlayerIdentitiesEvenWithGrants() throws Exception
    {
        net.runelite.api.Client client=mock(net.runelite.api.Client.class); put("client",client);
        plugin.grants.applyServerPolicy(grant());
        assertTrue(plugin.dropRecorder.observedPlayers().isEmpty());
        assertTrue(plugin.store.nearbyPlayersSnapshot(64,true).isEmpty());
        assertTrue(plugin.wilderness.surroundingPlayersNow().isEmpty());
        plugin.store.accumulateShopNearby();
        assertNull(plugin.trade.visibleCounterpartyCombatLevel("OTHER_CANARY"));
        plugin.trade.captureOtherOfferWhileMainOpen();
        verify(client,never()).getPlayers();
        verify(client,never()).getWidget((335 << 16) | 31);
        net.runelite.api.events.ProjectileMoved projectile=mock(net.runelite.api.events.ProjectileMoved.class);
        plugin.onProjectileMoved(projectile); verifyNoInteractions(projectile);
    }

}
