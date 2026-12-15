package com.osrsbestinslot.export;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.Varbits;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.util.Text;

@RequiredArgsConstructor
final class WildernessPlayers
{
	private final AccountConnectPlugin plugin;

	static final String SURROUNDING_OBSERVATION = "client_loaded";
	static final int SURROUNDING_ROW_CAP = 64;
	static final int SURROUNDING_EVENT_BUDGET = 7680;

	static List<Player> otherPlayers(Client client)
	{
		List<Player> out = new ArrayList<>();
		Player self = client.getLocalPlayer();
		List<Player> players = client.getPlayers();
		for (Player p : players == null ? Collections.<Player>emptyList() : players)
		{
			if (p != null && p != self && p.getName() != null && !p.getName().isEmpty() && p.getWorldLocation() != null)
			{
				out.add(p);
			}
		}
		return out;
	}

	boolean inWilderness()
	{
		return plugin.client != null && plugin.client.getVarbitValue(Varbits.IN_WILDERNESS) > 0;
	}

	List<Map<String, Object>> surroundingPlayersNow()
	{
		if (!plugin.grants.captureEnabled()) return Collections.emptyList();

		List<Map<String, Object>> out = new ArrayList<>();
		WorldPoint me = plugin.selfLocation();
		if (me == null)
		{
			return out;
		}
		for (Player p : otherPlayers(plugin.client))
		{
			WorldPoint loc = p.getWorldLocation();
			int dx = loc.getX() - me.getX();
			int dy = loc.getY() - me.getY();
			Map<String, Object> m = Fields.of(
				"rsn", Text.removeTags(p.getName()), "dx", dx, "dy", dy, "dist", Math.max(Math.abs(dx), Math.abs(dy)),
				"cb", p.getCombatLevel());
			out.add(m);
		}
		out.sort((a, b) ->
		{
			int c = Integer.compare((Integer) a.get("dist"), (Integer) b.get("dist"));
			return c != 0 ? c : ((String) a.get("rsn")).compareTo((String) b.get("rsn"));
		});
		return out;
	}

	void attachSurroundingSnapshot(Map<String, Object> fields, String key)
	{
		if (!plugin.grants.dropRecordingEnabled() || !inWilderness())
		{
			return;
		}
		WorldPoint me = plugin.selfLocation();
		if (me == null)
		{
			return;
		}
		List<Map<String, Object>> all = surroundingPlayersNow();
		Map<String, Object> block = Fields.of(
			"observation", SURROUNDING_OBSERVATION, "plane_known", false, "wilderness", true,
			"anchor", Arrays.asList(me.getX(), me.getY(), me.getPlane()), "observed_count", all.size());
		fields.put(key, fitSurrounding(fields, key, block, all));
	}

	Map<String, Object> fitSurrounding(Map<String, Object> fields, String key, Map<String, Object> block,
		List<Map<String, Object>> rows)
	{
		int n = Math.min(rows.size(), SURROUNDING_ROW_CAP);
		String reason = n < rows.size() ? "row_cap" : null;
		while (true)
		{
			List<Map<String, Object>> kept = new ArrayList<>(rows.subList(0, n));
			block.put("emitted_count", n);
			block.put("truncated", n < rows.size());
			if (n < rows.size())
			{
				block.put("truncation_reason", reason);
			}
			else
			{
				block.remove("truncation_reason");
			}
			block.put("players", kept);
			if (n == 0 || encodedEventLength(fields, key, block) <= SURROUNDING_EVENT_BUDGET)
			{
				return block;
			}
			n--;
			reason = "size_budget";
		}
	}

	private int encodedEventLength(Map<String, Object> fields, String key, Map<String, Object> block)
	{
		Map<String, Object> wire = new LinkedHashMap<>(fields);
		wire.put(key, block);
		wire.put("event_id", AccountConnectPlugin.EVENT_ID_PLACEHOLDER);
		return plugin.gson.toJson(wire).length();
	}
}
