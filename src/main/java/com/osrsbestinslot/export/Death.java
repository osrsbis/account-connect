package com.osrsbestinslot.export;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import net.runelite.api.InventoryID;
import net.runelite.api.NPC;
import net.runelite.api.Varbits;
import net.runelite.api.WorldType;
import net.runelite.api.events.ActorDeath;

@RequiredArgsConstructor
final class Death
{
	private final AccountConnectPlugin plugin;

	static final int DEATH_SETTLE_TICKS = 4;
	volatile DeathPending deathPending;

	static final class DeathPending
	{
		final Map<String, Object> location;
		final String kind;
		final Map<Integer, Long> preCounts;
		final int tick;

		DeathPending(Map<String, Object> location, String kind, Map<Integer, Long> preCounts, int tick)
		{
			this.location = location;
			this.kind = kind;
			this.preCounts = preCounts;
			this.tick = tick;
		}
	}

	void onActorDeath(ActorDeath event)
	{
		if (plugin.gameplayReady()) plugin.ownGameplay.activities.death(plugin.client, event.getActor(), System.currentTimeMillis());
		if (plugin.gameplayReady() && event.getActor() instanceof NPC)
			plugin.ownGameplay.endNpc(plugin.client, (NPC) event.getActor(), true, System.currentTimeMillis());
		if (event.getActor() != null && event.getActor() == plugin.client.getLocalPlayer())
		{
			plugin.offBook.clearInvDeltaPendings();
			deathPending = new DeathPending(plugin.snapshots.currentLocation(), deathKind(),
				mergedInvEquipCounts(), plugin.client == null ? 0 : plugin.client.getTickCount());
		}
	}

	private String deathKind()
	{
		if (plugin.client == null)
		{
			return "safe";
		}
		if (plugin.client.getVarbitValue(Varbits.IN_WILDERNESS) > 0)
		{
			return "wilderness";
		}
		Set<WorldType> wt = plugin.client.getWorldType();
		if (wt != null && (wt.contains(WorldType.PVP) || wt.contains(WorldType.DEADMAN) || wt.contains(WorldType.HIGH_RISK)))
		{
			return "pvp";
		}
		return "safe";
	}

	private Map<Integer, Long> mergedInvEquipCounts()
	{
		Map<Integer, Long> counts = new LinkedHashMap<>();
		if (plugin.client == null)
		{
			return counts;
		}
		plugin.snapshots.addContainerCounts(counts, plugin.client.getItemContainer(InventoryID.INVENTORY));
		plugin.snapshots.addContainerCounts(counts, plugin.client.getItemContainer(InventoryID.EQUIPMENT));
		return counts;
	}

	void resolveDeathPendingViaLiveContainers()
	{
		if (deathPending != null)
		{
			resolveDeathPending(mergedInvEquipCounts(), true);
		}
	}

	void resolveDeathPending(Map<Integer, Long> postCounts, boolean computeLoss)
	{
		DeathPending p = deathPending;
		if (p == null)
		{
			return;
		}
		deathPending = null;
		Map<String, Object> fields = new LinkedHashMap<>();
		if (p.location != null)
		{
			fields.put("location", p.location);
		}
		fields.put("death_kind", p.kind);
		fields.put("death_tick", p.tick);
		if (computeLoss && ("wilderness".equals(p.kind) || "pvp".equals(p.kind)))
		{
			List<Map<String, Object>> lost = new ArrayList<>();
			for (Map.Entry<Integer, Long> e : p.preCounts.entrySet())
			{
				long before = e.getValue();
				long after = postCounts == null ? 0L : postCounts.getOrDefault(e.getKey(), 0L);
				long d = before - after;
				if (d > 0)
				{
					Map<String, Object> m = Fields.of("id", e.getKey(), "qty", d);
					lost.add(m);
				}
			}
			fields.put("items_lost", lost);
		}
		plugin.events.emitEvent("death", fields);
	}
}
