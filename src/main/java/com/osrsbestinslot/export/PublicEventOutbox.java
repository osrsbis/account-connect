package com.osrsbestinslot.export;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.LongSupplier;
import java.nio.charset.StandardCharsets;

final class PublicEventOutbox
{
    static final class Context
    {
        final String identity;
        final String account;
        final String mode;
        Context(String token, String account, String mode, String profile)
        {
            if (token == null || !token.matches("[a-f0-9]{32}") || account == null || account.isEmpty()
                || "-1".equals(account) || mode == null || "UNKNOWN".equals(mode)
                || !mode.matches("[A-Z_]{1,64}") || profile == null || profile.isEmpty())
                throw new IllegalArgumentException("public outbox requires a settled identity");
            this.account = account;
            this.mode = mode;
            identity = EventSpool.identityKey(token, "public-v1:" + account.length() + ":" + account
                + ":" + mode.length() + ":" + mode + ":" + profile.length() + ":" + profile);
        }
        boolean owns(Map<String, Object> event)
        {
            return account.equals(event.get("account_hash"))
                && mode.equals(event.getOrDefault("profile_type", "STANDARD"));
        }
    }

    private final Path data;
    private final Path root;
    private final Gson gson;
    private final LongSupplier clock;
    private final EventSpool.Limits limits;
    private final String receiptScope;
    final EventSpool.Counters counters;
    EventSpool journal;
    String openId;

    PublicEventOutbox(Path data, Gson gson, LongSupplier clock, EventSpool.Limits limits, String receiptScope)
    {
        this(data, receiptScope == null ? "public-events-v1" : PublicBankProtocol.SCOPE.equals(receiptScope)
            ? "public-bank-events-v1" : "public-own-events-v1", gson, clock, limits, receiptScope, new EventSpool.Counters());
    }

    PublicEventOutbox(Path data, LongSupplier clock, EventSpool.Counters counters)
    {
        this(data, "spool", null, clock, EventSpool.Limits.DEFAULT, null, counters);
    }

    private PublicEventOutbox(Path data, String root, Gson gson, LongSupplier clock, EventSpool.Limits limits,
        String receiptScope, EventSpool.Counters counters)
    {
        this.data = data;
        this.root = data.resolve("osrsbis").resolve(root);
        this.receiptScope = receiptScope;
        this.gson = gson;
        this.clock = clock;
        this.limits = limits;
        this.counters = counters;
    }

    boolean isOpen(String id) { return journal != null && id.equals(openId) && !journal.isFailed(); }

    boolean openSpool(String id) throws IOException
    {
        return open(id, true);
    }

    private boolean open(String id, boolean spoolMode) throws IOException
    {
        EventSpool.sweepAged(root, clock, limits.maxAgeMs, counters);
        Path dir = root.resolve(id);
        if (Files.exists(dir.resolve(EventSpool.MARKER)) && !(spoolMode && EventSpool.purgeIfIdle(dir))) return false;
        EventSpool opened = new EventSpool(data, dir, clock, EventSpool.ATOMIC, limits, counters);
        if (spoolMode) { journal = opened; openId = id; }
        if (Files.isDirectory(dir)) opened.recover();
        journal = opened;
        openId = id;
        return true;
    }

    boolean drop(String id, boolean withdrawn) throws IOException
    {
        if (id.equals(openId)) closeOwn();
        Path dir = root.resolve(id);
        boolean existed = Files.isDirectory(dir);
        boolean gone = withdrawn ? EventSpool.purgeIdentityDir(dir, clock) : EventSpool.purgeIfIdle(dir);
        return existed && (gone || withdrawn);
    }

    boolean activate(Context next) throws IOException
    {
        if (next == null) return false;
        if (next.identity.equals(openId) && journal != null)
        {
            if (journal.purgeRequested())
            {
                journal.closeAndDeleteOwn();
                return false;
            }
            if (!journal.isFailed()) return true;
        }
        close();
        return open(next.identity, false);
    }

    boolean append(Context owner, String scope, Map<String, Object> input) throws IOException
    {
        Map<String, Object> event = PublicTransport.event(input);
        if (owner == null || event == null || !owner.owns(event) || !knownType(event) || !allows(scope, event))
            return false;
        event.remove("rsn");
        Object timestamp = event.get("ts");
        if (!(timestamp instanceof Number) || ((Number) timestamp).longValue() <= 0) return false;
        String json = gson.toJson(event);
        if (json.getBytes(StandardCharsets.UTF_8).length >= EventQueue.EVENT_BATCH_MAX_BYTES)
        {
            counters.dropped.incrementAndGet();
            return false;
        }
        if (!activate(owner)) return false;
        String id = (String) event.get("event_id");
        long created = Math.min(((Number) timestamp).longValue(), clock.getAsLong());
        boolean appended = journal.append(id, String.valueOf(event.get("type")), created, json);
        journal.maybeCompact();
        return appended && journal.get(id) != null;
    }

    List<Map<String, Object>> pending(Context owner, String scope, int maximum) throws IOException
    {
        List<Map<String, Object>> result = new ArrayList<>();
        if (maximum <= 0 || !activate(owner)) return result;
        journal.enforceBoundsNow();
        List<String> rejected = new ArrayList<>();
        for (EventSpool.Record row : journal.pending())
        {
            if (result.size() >= maximum) break;
            Map<String, Object> event;
            try { event = PublicTransport.event(gson.fromJson(row.eventJson, Map.class)); }
            catch (RuntimeException invalid) { event = null; }
            if (event == null || !owner.owns(event) || !row.eventId.equals(event.get("event_id"))
                || !knownType(event))
            {
                rejected.add(row.eventId);
                continue;
            }
            if (allows(scope, event)) result.add(event);
        }
        journal.quarantine(rejected);
        return result;
    }

    static boolean allows(String scope, Map<String,Object> event)
    {
        return PublicBankProtocol.handles(scope) ? PublicBankProtocol.allows(scope, event) : EventQueueProtocol.allows(scope,event);
    }

    private boolean knownType(Map<String,Object> event)
    {
        return allows(receiptScope == null ? "own-history-v1" : receiptScope, event);
    }

    void settle(Context sentOwner, List<Map<String, Object>> sent, List<EventQueueProtocol.Outcome> outcomes)
        throws IOException
    {
        if (openId == null || sentOwner == null || !openId.equals(sentOwner.identity)
            || journal == null || outcomes.size() != sent.size()) return;
        List<String> accepted = new ArrayList<>(), rejected = new ArrayList<>();
        for (int i = 0; i < sent.size(); i++)
        {
            String id = String.valueOf(sent.get(i).get("event_id"));
            if (!sentOwner.owns(sent.get(i)) || journal.get(id) == null) continue;
            switch (outcomes.get(i))
            {
                case ERASED:
                    purge();
                    return;
                case DURABLE: accepted.add(id); break;
                case REJECTED: rejected.add(id); break;
                default: break;
            }
        }
        counters.acked.addAndGet(journal.ack(accepted));
        journal.quarantine(rejected);
        journal.maybeCompact();
    }

    void purge() throws IOException
    {
        if (openId != null) drop(openId, true);
        for (String old : EventSpool.identities(root)) EventSpool.purgeIfIdle(root.resolve(old));
        counters.purged.incrementAndGet();
    }

    void erase(Context erased) throws IOException
    {
        if (erased == null) return;
        drop(erased.identity, true);
        counters.purged.incrementAndGet();
    }

    void closeOwn()
    {
        if (journal != null) journal.closeAndDeleteOwn();
        journal = null;
        openId = null;
    }

    void close()
    {
        if (journal != null) journal.close();
        journal = null;
        openId = null;
    }

    int size() { return journal == null ? 0 : journal.pendingCount(); }
    long bytes() { return journal == null ? 0 : journal.pendingPayloadBytes(); }
    long oldest() { return journal == null ? -1 : journal.oldestCreatedMs(); }
    void crashForTest() { if (journal != null) journal.crashForTest(); journal = null; openId = null; }
}
