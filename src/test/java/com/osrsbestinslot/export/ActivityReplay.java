package com.osrsbestinslot.export;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public final class ActivityReplay
{
    private ActivityReplay() {}

    static List<Map<String,Object>> read(List<String> lines, boolean bindSnapshotRows)
    {
        Gson gson = new Gson(); List<Map<String,Object>> out = new ArrayList<>();
        for (String line : lines)
        {
            if (line.isBlank()) continue;
            @SuppressWarnings("unchecked") Map<String,Object> e = gson.fromJson(line, Map.class);
            if (e.containsKey("kind") && e.get("collector_session") instanceof String)
            {
                Map<String,Object> row = new LinkedHashMap<>(e);
                Map<String,Object> signal = OwnEvent.from((String)row.remove("collector_session"), row);
                if (signal == null) continue;
                signal.put("event_id", String.valueOf(row.get("event_id")));
                if (bindSnapshotRows) signal.put("identity_binding", "adapter");
                out.add(gson.fromJson(gson.toJson(signal), Map.class));
            }
            else { e.remove("identity_binding"); out.add(e); }
        }
        return out;
    }

    public static void main(String[] args) throws Exception
    {
        Gson gson = new Gson();
        @SuppressWarnings("unchecked") Map<String,Object> scope = gson.fromJson(Files.readString(Paths.get(args[3])), Map.class);
        boolean bind = Boolean.TRUE.equals(scope.remove("bind_snapshot_rows_to_scope"));
        List<Map<String,Object>> events = read(Files.readAllLines(Paths.get(args[0]), StandardCharsets.UTF_8), bind);
        byte[] raw = Files.readAllBytes(Paths.get(args[1]));
        String sha = String.format("%064x", new java.math.BigInteger(1, java.security.MessageDigest.getInstance("SHA-256").digest(raw)));
        ActivityPrices prices = ActivityPrices.wikiLatest(gson.fromJson(new String(raw, StandardCharsets.UTF_8), Map.class), sha, Long.parseLong(args[2]));
        System.out.println(new GsonBuilder().setPrettyPrinting().serializeNulls().create().toJson(ActivityRecord.derive(scope, events, prices)));
    }
}
