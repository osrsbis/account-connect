package com.osrsbestinslot.export;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntFunction;
import net.runelite.api.Item;

final class LoadoutRevision
{
    static final String SCHEMA = "loadout.revision.v1";
    private static final String[] SLOT_NAMES = {"head", "cape", "amulet", "weapon", "body", "shield", null, "legs",
        null, "gloves", "boots", null, "ring", "ammo"};
    static final int MAX_REVISIONS = 256;
    static final String[] HOLDINGS_GAPS = {"unknown_locations", "stale_locations", "bounded_locations", "unsupported_locations",
        "undated_locations", "carried_locations"};

    private final String generation;
    private final List<Map<String, Object>> revisions = new ArrayList<>();
    private Map<Integer, Integer> current;
    private boolean gap = true;
    private int evicted;
    private final List<int[]> gaps = new ArrayList<>();

    LoadoutRevision(String generation)
    {
        if (generation == null || generation.isEmpty()) throw new IllegalArgumentException("generation required");
        this.generation = generation;
    }

    void gap(int tick)
    {
        if (!gap) gaps.add(new int[]{revisions.size() + evicted, tick});
        gap = true;
        if (gaps.size() > MAX_REVISIONS) gaps.remove(0);
    }

    Map<String, Object> observe(Map<Integer, Integer> slotItemIds, int tick, long observedAtMs)
    {
        if (slotItemIds == null) return null;
        Map<Integer, Integer> slots = new TreeMap<>();
        for (Map.Entry<Integer, Integer> e : slotItemIds.entrySet())
        {
            Integer slot = e.getKey(), item = e.getValue();
            if (slot == null || slot < 0 || slot >= SLOT_NAMES.length || SLOT_NAMES[slot] == null) continue;
            if (item != null && item > 0) slots.put(slot, item);
        }
        boolean baseline = gap || current == null;
        if (!baseline && slots.equals(current)) return null;
        Map<String, Object> rev = new LinkedHashMap<>();
        rev.put("schema", SCHEMA);
        rev.put("generation", generation);
        rev.put("revision_seq", revisions.size() + evicted + 1);
        rev.put("tick", tick);
        rev.put("observed_at_ms", observedAtMs);
        rev.put("provenance", baseline ? "baseline" : "observed_change");
        rev.put("content_id", contentId(slots));
        rev.put("slots", named(slots));
        rev.put("previous_content_id", baseline ? null : contentId(current));
        current = slots;
        gap = false;
        Map<String, Object> frozen = Collections.unmodifiableMap(rev);
        revisions.add(frozen);
        if (revisions.size() > MAX_REVISIONS)
        {
            revisions.remove(0);
            evicted++;
        }
        return frozen;
    }

    Map<String, Object> activeAt(int tick)
    {
        Map<String, Object> best = null;
        for (Map<String, Object> rev : revisions)
        {
            if ((Integer) rev.get("tick") <= tick) best = rev;
        }
        if (best == null) return null;
        int seq = (Integer) best.get("revision_seq");
        for (int[] g : gaps)
        {
            if (g[0] == seq && g[1] <= tick) return null;
        }
        return best;
    }

    List<Map<String, Object>> revisions()
    {
        return Collections.unmodifiableList(revisions);
    }

    int evicted()
    {
        return evicted;
    }

    static Map<Integer, Integer> slotsOf(Item[] worn)
    {
        if (worn == null) return null;
        Map<Integer, Integer> out = new TreeMap<>();
        for (int i = 0; i < worn.length && i < SLOT_NAMES.length; i++)
        {
            if (worn[i] != null && worn[i].getId() > 0 && worn[i].getQuantity() > 0) out.put(i, worn[i].getId());
        }
        return out;
    }

    static String contentId(Map<Integer, Integer> slots)
    {
        StringBuilder canon = new StringBuilder("loadout.v1;");
        for (Map.Entry<Integer, Integer> e : new TreeMap<>(slots).entrySet())
        {
            canon.append(SLOT_NAMES[e.getKey()]).append('=').append(e.getValue()).append(';');
        }
        return EventSpool.sha256Hex(canon.toString());
    }

    private static Map<String, Object> named(Map<Integer, Integer> slots)
    {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<Integer, Integer> e : slots.entrySet()) out.put(SLOT_NAMES[e.getKey()], e.getValue());
        return Collections.unmodifiableMap(out);
    }

    static Map<String, Object> ownership(Map<String, Object> revision, IntFunction<? extends Map<?, ?>> owns)
    {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<?, ?> slots = (Map<?, ?>) revision.get("slots");
        for (Map.Entry<?, ?> e : slots.entrySet())
        {
            int item = ((Number) e.getValue()).intValue();
            Map<?, ?> answer = owns == null ? null : owns.apply(item);
            Object a = answer == null ? null : answer.get("answer");
            String state = "yes".equals(a) ? (seenFresh(answer.get("seen")) ? "owned_observed" : "owned_possibly_outdated")
                : "no_in_observed_locations".equals(a) ? "not_seen_in_observed" : "unknown";
            Map<String, Object> slot = new LinkedHashMap<>();
            slot.put("item_id", item);
            slot.put("worn_at_revision", true);
            slot.put("current_holdings", state);
            for (String gap : HOLDINGS_GAPS) slot.put(gap, answer == null ? null : answer.get(gap));
            out.put((String) e.getKey(), slot);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content_id", revision.get("content_id"));
        result.put("revision_seq", revision.get("revision_seq"));
        result.put("slots", out);
        result.put("holdings_source", owns == null ? "unavailable" : "c4_wealth_ledger_owns");
        return result;
    }

    private static boolean seenFresh(Object seen)
    {
        if (!(seen instanceof List)) return false;
        for (Object row : (List<?>) seen)
        {
            Object state = row instanceof Map ? ((Map<?, ?>) row).get("state") : null;
            if ("observed".equals(state) || "bounded".equals(state)) return true;
        }
        return false;
    }
}
