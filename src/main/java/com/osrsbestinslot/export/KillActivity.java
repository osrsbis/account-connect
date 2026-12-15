package com.osrsbestinslot.export;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.NPCComposition;
import net.runelite.api.Skill;
import net.runelite.api.WorldType;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.events.PlayerLootReceived;
import net.runelite.client.events.ServerNpcLoot;
import net.runelite.client.game.ItemStack;

@RequiredArgsConstructor
final class KillActivity
{
	private final AccountConnectPlugin plugin;

	private static final Object[][] CHESTS = {
		{InterfaceID.RAIDS_REWARDS, "Chambers of Xeric", true, InventoryID.RAIDS_REWARDS},
		{InterfaceID.TOB_CHESTS, "Theatre of Blood", true, InventoryID.TOB_CHESTS},
		{InterfaceID.TOA_CHESTS, "Tombs of Amascut", true, InventoryID.TOA_CHESTS},
		{InterfaceID.BARROWS_REWARD, "Barrows", false, InventoryID.TRAIL_REWARDINV},
		{InterfaceID.TRAIL_REWARDSCREEN, "Clue Scroll", false, InventoryID.TRAIL_REWARDINV},
		{InterfaceID.COLOSSEUM_REWARD_CHEST_2, "Fortis Colosseum", true, InventoryID.COLOSSEUM_REWARDS},
		{InterfaceID.PMOON_REWARD, "Lunar Chest", true, InventoryID.PMOON_REWARDINV},
		{InterfaceID.WILDY_LOOT_CHEST, "Loot Chest", false, InventoryID.DEADMAN_LOOT_INV0, InventoryID.DEADMAN_LOOT_INV1,
			InventoryID.DEADMAN_LOOT_INV2, InventoryID.DEADMAN_LOOT_INV3, InventoryID.DEADMAN_LOOT_INV4},
	};
	static int rewardGroup(Object source)
	{
		for (Object[] c : CHESTS) if (c[1].equals(source)) return (int) c[0];
		return -1;
	}
	private static final int TOB_REGION = 12867;
	private static final int TOB_LOBBY_REGION = 14642;
	boolean chestLooted;
	String lastChestEmitKey;

	void handleChestLootWidgetLoaded(int groupId)
	{
		if (!plugin.activityLogActive() || plugin.client == null)
		{
			return;
		}
		Object[] chest = null;
		for (Object[] c : CHESTS)
		{
			if ((int) c[0] == groupId)
			{
				chest = c;
			}
		}
		if (chest == null)
		{
			return;
		}
		if (groupId == InterfaceID.TOB_CHESTS)
		{
			Map<String, Object> loc = plugin.snapshots.currentLocation();
			int region = loc == null ? -1 : (Integer) loc.get("region_id");
			if (region != TOB_REGION && region != TOB_LOBBY_REGION)
			{
				return;
			}
		}
		String source = (String) chest[1];
		boolean instanced = (boolean) chest[2];
		if (instanced && chestLooted)
		{
			return;
		}
		List<ItemStack> stacks = new ArrayList<>();
		StringBuilder key = new StringBuilder().append(groupId);
		for (int i = 3; i < chest.length; i++)
		{
			ItemContainer c = plugin.client.getItemContainer((int) chest[i]);
			if (c == null)
			{
				continue;
			}
			Item[] rewardItems = c.getItems();
			if (rewardItems == null) continue;
			for (Item item : rewardItems)
			{
				if (item != null && item.getId() > 0 && item.getQuantity() > 0)
				{
					stacks.add(new ItemStack(item.getId(), item.getQuantity()));
					key.append(':').append(item.getId()).append('x').append(item.getQuantity());
				}
			}
		}
		if (stacks.isEmpty())
		{
			return;
		}
		String k = key.toString();
		if (k.equals(lastChestEmitKey))
		{
			return;
		}
		lastChestEmitKey = k;
		if (instanced)
		{
			chestLooted = true;
		}
		emitLoot(source, "event", stacks);
	}

	private static final Pattern KILL_COUNT_RE = Pattern.compile(
		"(?:(?:kill|completion|chest|success|harvest|lap) count|Your (?:completed|subdued) .+? count|Your completion count for .+?) is:? ?([\\d,]+)",
		Pattern.CASE_INSENSITIVE);
	static final Pattern KC_SOURCE_RE = Pattern.compile(
		"Your (completion count for |subdued |completed )?(.+?) ((?:kill|harvest|completion|success|Total Ticket) )?(?:count )?is: ?([0-9,]+)",
		Pattern.CASE_INSENSITIVE);
	static final Pattern CHAT_MARKUP_RE = Pattern.compile("<[^<>]*>|@[a-zA-Z0-9_]+@");

	static Map<String, Object> parseKillCount(String text)
	{
		if (text == null)
		{
			return null;
		}
		String clean = CHAT_MARKUP_RE.matcher(text).replaceAll("");
		Matcher m = KC_SOURCE_RE.matcher(clean);
		if (!m.find())
		{
			return null;
		}
		long count;
		try
		{
			count = Long.parseLong(m.group(4).replace(",", ""));
		}
		catch (NumberFormatException e)
		{
			return null;
		}
		String source = m.group(2).trim();
		if (source.toLowerCase(Locale.ROOT).startsWith("the "))
		{
			source = source.substring(4);
		}
		String kind = m.group(3) != null ? m.group(3).trim().toLowerCase(Locale.ROOT)
			: m.group(1) != null ? m.group(1).trim().toLowerCase(Locale.ROOT) : "count";
		return Fields.of("source", source, "kind", kind, "count", count);
	}

	void emitParsedMilestones(String text)
	{
		if (text == null || text.isEmpty() || !plugin.activityLogActive())
		{
			return;
		}
		Matcher m = KILL_COUNT_RE.matcher(text);
		if (m.find())
		{
			Map<String, Object> f = new LinkedHashMap<>();
			f.put("text", text);
			try
			{
				f.put("count", Long.parseLong(m.group(1).replace(",", "")));
			}
			catch (NumberFormatException ignored)
			{
			}
			Map<String, Object> parsed = parseKillCount(text);
			if (parsed != null)
			{
				f.put("source", parsed.get("source"));
				f.put("kind", parsed.get("kind"));
			}
			plugin.events.emitEvent("kill_count", f);
			emitKillContext(f.get("source"), f.get("count"));
		}
		String low = text.toLowerCase(Locale.ROOT);
		if (low.contains("funny feeling like you") && low.contains("followed"))
		{
			Map<String, Object> f = new LinkedHashMap<>();
			f.put("text", text);
			plugin.events.emitEvent("pet", f);
		}
	}

	void emitKillDetail(String message)
	{
		if (message == null || !plugin.activityLogActive() || !plugin.grants.killDetailGranted())
		{
			return;
		}
		Map<String, Object> timing = KillTiming.parse(message);
		if (timing != null)
		{
			int seq = 0;
			for (Object t : (List<?>) timing.get("timings"))
			{
				@SuppressWarnings("unchecked") Map<String, Object> f = new LinkedHashMap<>((Map<String, Object>) t);
				f.put("seq", seq++);
				if (timing.get("team_size") != null) f.put("team_size", timing.get("team_size"));
				if (timing.get("room") != null) f.put("room", timing.get("room"));
				plugin.events.emitEvent("kill_timing", f);
			}
		}
		Map<String, Object> count = KillTiming.parseActivityCount(message);
		if (count != null)
		{
			plugin.events.emitEvent("kill_count", count);
		}
		String text = KillTiming.clean(message);
		String source = RewardLootCapture.source(text, regionNow());
		if (source != null && plugin.client != null)
		{
			plugin.rewardLoot.arm(source, plugin.client.getTickCount(), inventoryCounts(plugin.client.getItemContainer(AccountConnectPlugin.INVENTORY_CONTAINER_ID)));
		}
	}

	void emitKillContext(Object source, Object count)
	{
		if (!plugin.grants.killContextGranted() || plugin.client == null || plugin.client.getGameState() != GameState.LOGGED_IN) return;
		int[] boosted = new int[KillContext.SKILLS.length], real = new int[KillContext.SKILLS.length];
		for (int i = 0; i < KillContext.SKILLS.length; i++)
		{
			Skill skill = Skill.valueOf(KillContext.SKILLS[i].toUpperCase(Locale.ROOT));
			boosted[i] = plugin.client.getBoostedSkillLevel(skill);
			real[i] = plugin.client.getRealSkillLevel(skill);
		}
		Set<WorldType> types = plugin.client.getWorldType();
		Integer toaLevel = String.valueOf(source).startsWith("Tombs of Amascut")
			? plugin.client.getVarbitValue(VarbitID.TOA_CLIENT_RAID_LEVEL) : null;
		Map<String, Object> f = KillContext.build(itemPairs(plugin.client.getItemContainer(AccountConnectPlugin.EQUIP_CONTAINER_ID)),
			itemPairs(plugin.client.getItemContainer(AccountConnectPlugin.INVENTORY_CONTAINER_ID)), boosted, real,
			plugin.client.getVarpValue(VarPlayerID.SA_ENERGY), types == null ? null : types.contains(WorldType.MEMBERS),
			toaLevel);
		if (f == null) return;
		Map<String, Object> row = Fields.of("source", source, "count", count);
		row.putAll(f);
		plugin.events.emitEvent("kill_context", row);
	}

	void trackActivityCounters()
	{
		if (!plugin.grants.killContextGranted() || plugin.client == null || plugin.client.getGameState() != GameState.LOGGED_IN)
		{
			plugin.activityCounters.reset();
			return;
		}
		Map<String, Integer> now = new LinkedHashMap<>();
		for (Object[] c : KillContext.ACTIVITY_COUNTERS)
		{
			int id = (int) c[2];
			now.put((String) c[0], "varp".equals(c[1]) ? plugin.client.getServerVarpValue(id) : plugin.client.getServerVarbitValue(id));
		}
		for (Object[] c : KillContext.WIDGET_COUNTERS)
		{
			Widget w = plugin.client.getWidget((int) c[1]);
			Integer v = w == null || w.isHidden() ? null : KillContext.widgetNumber(w.getText());
			if (v != null) now.put((String) c[0], v);
			else now.putIfAbsent((String) c[0], null);
		}
		for (Map<String, Object> row : plugin.activityCounters.tick(now)) plugin.events.emitEvent("activity_counter", row);
	}

	final String[] lastMinigameDialogue = new String[MinigameLines.DIALOGUE_TEXTS.length];

	void readMinigameDialogue()
	{
		if (plugin.client == null || !plugin.grants.killContextGranted() || plugin.client.getGameState() != GameState.LOGGED_IN) return;
		for (int i = 0; i < MinigameLines.DIALOGUE_TEXTS.length; i++)
		{
			Widget w = plugin.client.getWidget(MinigameLines.DIALOGUE_TEXTS[i]);
			String text = w == null || w.isHidden() ? null : w.getText();
			if (text == null || text.equals(lastMinigameDialogue[i]))
			{
				lastMinigameDialogue[i] = text;
				continue;
			}
			lastMinigameDialogue[i] = text;
			Map<String, Object> row = MinigameLines.parseDialogue(text);
			if (row != null)
			{
				plugin.verificationMessage = EventVerification.clean(text);
				try { plugin.events.emitEvent("minigame", row); }
				finally { plugin.verificationMessage = null; }
			}
		}
	}

	final Map<Integer, Integer> pendingMinigameScreens = new HashMap<>();

	void readMinigameScreens()
	{
		if (pendingMinigameScreens.isEmpty() || plugin.client == null) return;
		int tick = plugin.client.getTickCount();
		Iterator<Map.Entry<Integer, Integer>> it = pendingMinigameScreens.entrySet().iterator();
		while (it.hasNext())
		{
			Map.Entry<Integer, Integer> p = it.next();
			if (tick <= p.getValue()) continue;
			it.remove();
			if (!plugin.grants.killContextGranted() || plugin.client.getGameState() != GameState.LOGGED_IN) continue;
			Map<String, Map<String, String>> byGame = new LinkedHashMap<>();
			for (Object[] c : MinigameLines.SCREENS)
			{
				if (((int) c[1]) >>> 16 != p.getKey()) continue;
				Widget w = plugin.client.getWidget((int) c[1]);
				if (w == null || w.isHidden()) continue;
				byGame.computeIfAbsent((String) c[0], k -> new LinkedHashMap<>()).put((String) c[2], w.getText());
			}
			for (Map.Entry<String, Map<String, String>> g : byGame.entrySet())
			{
				Map<String, Object> row = MinigameLines.screen(g.getKey(), g.getValue());
				if (row != null) plugin.events.emitEvent("minigame", row);
			}
		}
	}

	void trackSlayerTask()
	{
		if (!plugin.grants.killContextGranted() || plugin.client == null || plugin.client.getGameState() != GameState.LOGGED_IN)
		{
			plugin.slayerTasks.reset();
			return;
		}
		Map<String, Object> done = plugin.slayerTasks.tick(plugin.client.getVarbitValue(VarbitID.SLAYER_TASKS_COMPLETED),
			plugin.client.getVarpValue(VarPlayerID.SLAYER_TARGET));
		if (done != null) plugin.events.emitEvent("slayer_task", done);
	}

	void emitProgressAndFailure(String message)
	{
		if (message == null || !plugin.grants.killContextGranted()) return;
		Map<String, Object> progress = AccountProgressCapture.parseMessage(message);
		if (progress != null) plugin.events.emitEvent("progress", progress);
		Map<String, Object> minigame = MinigameLines.parse(message);
		if (minigame != null) plugin.events.emitEvent("minigame", minigame);
		if (KillContext.partyFailed(KillTiming.clean(message)))
		{
			Map<String, Object> f = Fields.of("outcome", "failed", "basis", "party_failure_line");
			plugin.events.emitEvent("attempt_end", f);
		}
	}

	static List<long[]> itemPairs(ItemContainer c)
	{
		Item[] items = c == null ? null : c.getItems();
		if (items == null) return null;
		List<long[]> out = new ArrayList<>();
		for (Item it : items) if (it != null && it.getId() > 0 && it.getQuantity() > 0) out.add(new long[]{it.getId(), it.getQuantity()});
		return out;
	}

	void emitRewardLoot(int tick, Map<Integer, Long> inventory)
	{
		Map<String, Object> reward = plugin.rewardLoot.inventoryChanged(tick, inventory);
		if (reward == null || !plugin.activityLogActive() || !plugin.grants.killDetailGranted())
		{
			return;
		}
		List<ItemStack> stacks = new ArrayList<>();
		for (Object o : (List<?>) reward.get("items"))
		{
			long[] it = (long[]) o;
			stacks.add(new ItemStack((int) it[0], (int) Math.min(Integer.MAX_VALUE, it[1])));
		}
		emitLoot((String) reward.get("source"), "event", stacks);
	}

	private int regionNow()
	{
		WorldPoint wp = plugin.selfLocation();
		return wp == null ? -1 : wp.getRegionID();
	}

	static Map<Integer, Long> inventoryCounts(ItemContainer c)
	{
		Item[] items = c == null ? null : c.getItems();
		if (items == null) return null;
		Map<Integer, Long> out = new HashMap<>();
		for (Item it : items)
		{
			if (it != null && it.getId() > 0 && it.getQuantity() > 0) out.merge(it.getId(), (long) it.getQuantity(), Long::sum);
		}
		return out;
	}

	void onServerNpcLoot(ServerNpcLoot event)
	{
		NPCComposition comp = event.getComposition();
		emitLoot(comp == null ? null : comp.getName(), "npc", event.getItems(), comp == null ? -1 : comp.getId());
	}

	void onPlayerLootReceived(PlayerLootReceived event)
	{
		emitLoot(null, "player", event.getItems());
	}

	void emitLoot(String sourceName, String sourceType, Collection<ItemStack> stacks)
	{
		emitLoot(sourceName, sourceType, stacks, -1);
	}

	void emitLoot(String sourceName, String sourceType, Collection<ItemStack> stacks, int npcId)
	{
		if (stacks == null || stacks.isEmpty())
		{
			return;
		}
		List<Map<String, Object>> items = new ArrayList<>();
		long value = 0L;
		for (ItemStack st : stacks)
		{
			if (st == null || st.getId() <= 0 || st.getQuantity() <= 0)
			{
				continue;
			}
			items.add(plugin.snapshots.itemMap(st.getId(), st.getQuantity()));
			if (plugin.itemManager != null)
			{
				value += (long) plugin.itemManager.getItemPrice(st.getId()) * st.getQuantity();
			}
		}
		if (items.isEmpty())
		{
			return;
		}
		Map<String, Object> fields = new LinkedHashMap<>();
		if (sourceName != null && !sourceName.isEmpty())
		{
			fields.put("source_name", sourceName);
		}
		fields.put("source_type", sourceType);
		if (npcId >= 0)
		{
			fields.put("npc_id", npcId);
		}
		fields.put("items", items);
		fields.put("value", value);
		plugin.events.emitEvent("loot", fields);
	}
}
