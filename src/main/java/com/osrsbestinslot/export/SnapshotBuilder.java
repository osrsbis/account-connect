package com.osrsbestinslot.export;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.EquipmentInventorySlot;
import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.InventoryID;
import net.runelite.api.Item;
import net.runelite.api.ItemComposition;
import net.runelite.api.ItemContainer;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;
import net.runelite.api.Prayer;
import net.runelite.api.Quest;
import net.runelite.api.Skill;
import net.runelite.api.VarPlayer;
import net.runelite.api.WorldType;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.kit.KitType;
import net.runelite.client.config.RuneScapeProfileType;

@Slf4j
@RequiredArgsConstructor
final class SnapshotBuilder
{
	private final AccountConnectPlugin plugin;

	static final int COINS_ID = 995;

	static final int VARP_SLAYER_TARGET = 395;
	static final int VARP_SLAYER_COUNT = 394;
	static final int VARP_QUEST_POINTS = 101;
	static final int VARBIT_CA_POINTS = 14815;
	static final Object[] CA_TIERS = {"easy", 12863, "medium", 12864, "hard", 12865, "elite", 12866, "master", 12867,
		"grandmaster", 12868};
	static final Object[] SLAYER = {"points", 4068, "streak", 4069, "task_target_id", -395, "task_remaining", -394,
		"unlocks_raw", -1076, "blocked_raw", -1096, "unlocks1_raw", -1344, "unlocks2_raw", -5587};
	static final Object[] KOUREND_FAVOUR = {"arceuus", 4896, "hosidius", 4895, "lovakengj", 4898, "piscarilius", 4899,
		"shayzien", 4894};
	static final Object[] MINIGAME_POINTS = {"nmz", 3949, "tithe", 4893,
		"ba_attacker_base", 4759, "ba_collector_base", 4760, "ba_healer_base", 4761, "ba_defender_base", 4762,
		"ba_attacker_extra", 4763, "ba_collector_extra", 4764, "ba_healer_extra", 4765, "ba_defender_extra", 4766,
		"colosseum_highest_wave", 11410, "hallowed_final_chests", 10423, "hallowed_normal_chests", 10446,
		"tempoross_permits", 11936, "soul_wars_zeal", -2871, "giants_foundry", -3436,
		"mixology_lye", -4414, "mixology_aga", -4415, "mixology_mox", -4416};
	static final Object[] TOOL_LEPRECHAUN = {"rake", 1435, "dibber", 1436, "spade", 1437, "secateurs", 1438,
		"magic_secateurs", 1848, "watering_can", 1439, "trowel", 1440, "plant_cure", 6268, "buckets", 1441,
		"extra_buckets", 4731, "extra2_buckets", 6265, "compost", 1442, "extra_compost", 6266, "supercompost", 1443,
		"extra_supercompost", 6267, "ultracompost", 5732, "bottomless_bucket_type", 7915,
		"bottomless_bucket_quantity", 7916, "extra_rakes", 8357, "extra_dibbers", 8358, "extra_secateurs", 8359,
		"extra_trowels", 8360, "extra_spades", 8361};
	static final int[] KILL_COUNT_VARPS = {
		1111, 1112, 1116, 1354, 1503, 1504, 1505, 1506, 1507, 1508, 1509, 1510, 1511, 1512, 1513, 1514, 1515, 1516,
		1517, 1518, 1519, 1520, 1521, 1522, 1523, 1524, 1525, 1526, 1527, 1528, 1529, 1532, 1533, 1534, 1585, 1661,
		1669, 1691, 1733, 1735, 1748, 2074, 2075, 2201, 2221, 2233, 2352, 2353, 2354, 2664, 2671, 2934, 3057, 3058,
		3269, 3397, 3645, 3646, 3647, 3752, 3761, 3762, 3763, 3967, 3968, 3969, 3970, 3971, 3972, 3973, 3974, 4079,
		4148, 4149, 4150, 4186, 4187, 4260, 4403, 4404, 4648, 4701, 4825, 4945, 5407, 5408, 5614, 5712, 5894};
	static final int[][] RUNE_POUCH = {{29, 1624}, {1622, 1625}, {1623, 1626}, {14285, 14286}, {15373, 15375}, {15374, 15376}};
	private static final Object[][] CONTAINERS = {
		{"looting_bag", net.runelite.api.gameval.InventoryID.LOOTING_BAG},
		{"seed_vault", net.runelite.api.gameval.InventoryID.SEED_VAULT},
		{"bonds_pouch", net.runelite.api.gameval.InventoryID.BONDS_POUCH},
		{"bonds_escrow", net.runelite.api.gameval.InventoryID.BONDS_ESCROW},
		{"quiver_ammo", net.runelite.api.gameval.InventoryID.DIZANAS_QUIVER_AMMO},
	};
	static final Map<String, Integer> OWN_STORAGE_CONTAINERS;
	static
	{
		Map<String, Integer> m = new LinkedHashMap<>();
		m.put("seed_box", net.runelite.api.gameval.InventoryID.SEED_BOX);
		m.put("tackle_box", net.runelite.api.gameval.InventoryID.TACKLE_BOX);
		m.put("forestry_kit", net.runelite.api.gameval.InventoryID.FORESTRY_KIT);
		m.put("huntsmans_kit", net.runelite.api.gameval.InventoryID.HUNTSMANS_KIT);
		m.put("barbarian_knapsack", net.runelite.api.gameval.InventoryID.BARBARIAN_KNAPSACK);
		m.put("death_storage", net.runelite.api.gameval.InventoryID.DEATH_PERMANENT);
		m.put("gravestone", net.runelite.api.gameval.InventoryID.GRAVESTONE);
		m.put("poh_costume_room", net.runelite.api.gameval.InventoryID.POH_COSTUMES);
		m.put("poh_menagerie", net.runelite.api.gameval.InventoryID.POH_MENAGERIE_PETS);
		m.put("potion_storage_device", net.runelite.api.gameval.InventoryID.PREPOT_DEVICE_INV);
		OWN_STORAGE_CONTAINERS = Collections.unmodifiableMap(m);
	}

	static final Object[][] DIARIES = {
		{"ardougne", 4458, 4459, 4460, 4461}, {"desert", 4483, 4484, 4485, 4486}, {"falador", 4462, 4463, 4464, 4465},
		{"fremennik", 4491, 4492, 4493, 4494}, {"kandarin", 4475, 4476, 4477, 4478}, {"karamja", 3578, 3599, 3611, 4566},
		{"kourend", 7925, 7926, 7927, 7928}, {"lumbridge", 4495, 4496, 4497, 4498}, {"morytania", 4487, 4488, 4489, 4490},
		{"varrock", 4479, 4480, 4481, 4482}, {"western", 4471, 4472, 4473, 4474}, {"wilderness", 4466, 4467, 4468, 4469},
	};
	final Map<Integer, Long> containerObservedAtMs = new ConcurrentHashMap<>();
	volatile Item[] lastBankItems;
	static final long GAME_VARS_MIN_INTERVAL_MS = 15L * 60L * 1000L;
	volatile long lastGameVarsSentMs;

	String canonicalHash(Map<String, Object> snapshot)
	{
		Map<String, Object> canonical = new LinkedHashMap<>(snapshot);
		canonical.remove("captured_at");
		canonical.remove("captured_at_ms");
		canonical.remove("trigger_event_id");
		canonical.remove("wealth");
		canonical.remove("game_vars");
		for (String[] nested : new String[][]{{"own_gameplay", "last_authoritative_read_ms"}, {"bank", "open_at_capture"}, {"source", "capture_health"}})
		{
			Object block = canonical.get(nested[0]);
			if (!(block instanceof Map)) continue;
			Map<String, Object> stable = new LinkedHashMap<>((Map<String, Object>) block);
			stable.remove(nested[1]);
			canonical.put(nested[0], stable);
		}
		return EventSpool.sha256Hex(plugin.gson.toJson(canonical));
	}

	void rememberBank(ItemContainer bank)
	{
		Item[] items = bank == null ? null : bank.getItems();
		if (items != null && Arrays.stream(items).anyMatch(this::realItem))
		{
			lastBankItems = items.clone();
		}
	}

	void addContainerCounts(Map<Integer, Long> counts, ItemContainer c)
	{
		if (c == null)
		{
			return;
		}
		addItemCounts(counts, c.getItems());
	}

	private void addItemCounts(Map<Integer, Long> counts, Item[] items)
	{
		if (items == null)
		{
			return;
		}
		for (Item item : items)
		{
			if (realItem(item))
			{
				counts.merge(item.getId(), (long) item.getQuantity(), Long::sum);
			}
		}
	}

	private Map<Integer, Long> itemCounts(Item[] items)
	{
		Map<Integer, Long> counts = new LinkedHashMap<>();
		addItemCounts(counts, items);
		return counts;
	}

	static final int ACCOUNT_TYPE_VARBIT = VarbitID.IRONMAN;

	static final List<String> ACCOUNT_TYPES = Collections.unmodifiableList(Arrays.asList("NORMAL", "IRONMAN", "ULTIMATE_IRONMAN",
		"HARDCORE_IRONMAN", "GROUP_IRONMAN", "HARDCORE_GROUP_IRONMAN", "UNRANKED_GROUP_IRONMAN"));

	static String accountTypeName(int varbit)
	{
		return varbit >= 0 && varbit < ACCOUNT_TYPES.size() ? ACCOUNT_TYPES.get(varbit) : "UNKNOWN_" + varbit;
	}

	static Boolean accountMembers(boolean onMembersWorld, boolean varsSettled, int membershipDays)
	{
		if (onMembersWorld)
		{
			return Boolean.TRUE;
		}
		if (!varsSettled || membershipDays < 0)
		{
			return null;
		}
		return membershipDays > 0;
	}

	Map<String, Object> gameVarsBlock(long nowMs)
	{
		if (!plugin.grants.broadCaptureEnabled() || plugin.client == null || plugin.client.getRealSkillLevel(Skill.HITPOINTS) <= 0)
		{
			return null;
		}
		if (lastGameVarsSentMs > 0 && nowMs - lastGameVarsSentMs < GAME_VARS_MIN_INTERVAL_MS)
		{
			return null;
		}
		Map<String, Object> gv = GameVarsCapture.encode(plugin.client.getVarps());
		if (gv == null)
		{
			return null;
		}
		gv.put("observed_at", nowMs / 1000L);
		gv.put("api", "runelite-varps");
		return gv;
	}

	Map<String, Object> buildSnapshot()
	{
		plugin.uploader.snapshotBuildSeq++;
		Map<String, Object> snap = new LinkedHashMap<>();
		snap.put("schema_v", AccountConnectPlugin.SCHEMA_V);
		long capturedAtMs = System.currentTimeMillis();
		plugin.lastSnapshotCapturedAtMs = capturedAtMs;
		snap.put("captured_at", capturedAtMs / 1000L);
		snap.put("captured_at_ms", capturedAtMs);

		Map<String, Object> source = Fields.of(
			"plugin", "osrsbis-export", "plugin_version", AccountConnectPlugin.PLUGIN_VERSION, "client", "runelite",
			"capture_health", plugin.events.captureHealthSnapshot());
		snap.put("source", source);
		Map<String, Object> plugins = plugin.grants.pluginInventoryBlock(capturedAtMs);
		if (plugins != null) snap.put("plugin_inventory", plugins);

		ItemContainer eqp = plugin.client.getItemContainer(InventoryID.EQUIPMENT);
		ItemContainer inv = plugin.client.getItemContainer(InventoryID.INVENTORY);
		ItemContainer liveBank = plugin.client.getItemContainer(InventoryID.BANK);
		Item[] bank = liveBank != null ? liveBank.getItems() : lastBankItems;
		boolean bankSynced = bank != null;

		Map<String, Object> account = Fields.of(
			"rsn", plugin.client.getLocalPlayer().getName(), "account_hash", Long.toString(plugin.client.getAccountHash()));
		account.put("account_type", accountTypeName(plugin.client.getVarbitValue(ACCOUNT_TYPE_VARBIT)));
		account.put("profile_type", RuneScapeProfileType.getCurrent(plugin.client).name());
		boolean onMembersWorld = plugin.client.getWorldType().contains(WorldType.MEMBERS);
		account.put("current_world_members", onMembersWorld);
		boolean varsSettled = plugin.client.getRealSkillLevel(Skill.HITPOINTS) > 0
			&& plugin.client.getTickCount() - plugin.worldLoginTick >= AccountConnectPlugin.MEMBERS_SETTLE_TICKS;
		int days = plugin.client.getVarpValue(VarPlayer.MEMBERSHIP_DAYS);
		account.put("members", accountMembers(onMembersWorld, varsSettled, days));
		account.put("membership_days", varsSettled && days >= 0 ? days : null);
		account.put("jagex_launcher", plugin.client.getLauncherDisplayName() != null ? Boolean.TRUE : null);
		snap.put("account", account);

		Map<String, Object> flags = Fields.of(
			"equipment_synced", eqp != null || varsSettled && nothingWorn(plugin.client.getLocalPlayer()),
			"inventory_synced", inv != null || varsSettled, "bank_synced", bankSynced,
			"collog_synced", plugin.clogSeen, "boss_kc_source", varsSettled ? "varps" : "none");
		snap.put("capture_flags", flags);

		Map<String, Object> gv = gameVarsBlock(System.currentTimeMillis());
		if (gv != null)
		{
			snap.put("game_vars", gv);
		}

		Map<String,Object> gameplay = plugin.gameplayBlock();
		if (gameplay != null) snap.put("own_gameplay", gameplay);
		Map<String, Object> progress = plugin.progressBlock();
		if (progress != null)
		{
			snap.put("account_progress", progress);
		}

		Map<String, Object> skills = new LinkedHashMap<>();
		for (Skill s : Skill.values())
		{
			if ("Overall".equalsIgnoreCase(s.getName()))
			{
				continue;
			}
			Map<String, Object> sk = Fields.of(
				"xp", plugin.client.getSkillExperience(s), "level", plugin.client.getRealSkillLevel(s),
				"boosted", plugin.client.getBoostedSkillLevel(s));
			skills.put(s.getName().toLowerCase(), sk);
		}
		snap.put("skills", skills);
		snap.put("total_level", plugin.client.getTotalLevel());
		snap.put("combat_level", plugin.client.getLocalPlayer().getCombatLevel());

		Map<String, Object> states = new LinkedHashMap<>();
		for (Quest q : Quest.values())
		{
			try
			{
				states.put(q.name(), q.getState(plugin.client).name());
			}
			catch (Exception e)
			{
				log.debug("Unable to read quest state {}: {}", q.name(), e.toString());
			}
		}
		snap.put("quests", Fields.of("states", states, "read_count", states.size(), "known_count", Quest.values().length,
			"quest_points", plugin.client.getVarpValue(VARP_QUEST_POINTS)));

		if (varsSettled)
		{
			Map<String, Object> diaries = new LinkedHashMap<>();
			for (Object[] d : DIARIES)
			{
				Map<String, Object> tiers = Fields.of(
					"easy", plugin.client.getVarbitValue((int) d[1]), "medium", plugin.client.getVarbitValue((int) d[2]),
					"hard", plugin.client.getVarbitValue((int) d[3]), "elite", plugin.client.getVarbitValue((int) d[4]));
				diaries.put((String) d[0], tiers);
			}
			snap.put("diaries_raw", diaries);
		}

		Map<String, Object> ca = vars(CA_TIERS);
		List<Integer> caWords = new ArrayList<>();
		for (int varp : AccountProgressCapture.CA_TASK_VARPS)
		{
			caWords.add(plugin.client.getVarpValue(varp));
		}
		ca.put("task_words", caWords);
		ca.put("points", plugin.client.getVarbitValue(VARBIT_CA_POINTS));
		snap.put("combat_achievements_raw", ca);
		snap.put("slayer", vars(SLAYER));

		List<Map<String, Object>> runePouch = new ArrayList<>();
		for (int[] slot : RUNE_POUCH)
		{
			int type = plugin.client.getVarbitValue(slot[0]);
			int amt = plugin.client.getVarbitValue(slot[1]);
			if (type > 0 && amt > 0)
			{
				runePouch.add(Fields.of("type_raw", type, "amount", amt));
			}
		}
		snap.put("rune_pouch_raw", runePouch);

		List<Map<String, Object>> geOffers = new ArrayList<>();
		long geEscrowGp = 0L;
		GrandExchangeOffer[] offers = plugin.client.getGrandExchangeOffers();
		if (offers != null)
		{
			for (int i = 0; i < offers.length; i++)
			{
				GrandExchangeOffer o = offers[i];
				if (o == null || o.getState() == GrandExchangeOfferState.EMPTY)
				{
					continue;
				}
				Map<String, Object> m = Fields.of(
					"slot", i, "item_id", o.getItemId(), "state", o.getState().name(),
					"total_qty", o.getTotalQuantity(), "transferred_qty", o.getQuantitySold(),
					"price_per_item", o.getPrice(), "spent", o.getSpent());
				geOffers.add(m);
				GrandExchangeOfferState st = o.getState();
				boolean buySide = st == GrandExchangeOfferState.BUYING || st == GrandExchangeOfferState.BOUGHT
					|| st == GrandExchangeOfferState.CANCELLED_BUY;
				if (buySide)
				{
					geEscrowGp += (long) o.getTotalQuantity() * o.getPrice();
				}
				else
				{
					long remaining = (long) o.getTotalQuantity() - o.getQuantitySold();
					if (remaining > 0 && plugin.itemManager != null)
					{
						geEscrowGp += remaining * plugin.itemManager.getItemPrice(o.getItemId());
					}
					geEscrowGp += o.getSpent();
				}
			}
		}
		snap.put("ge_offers", geOffers);

		Map<String, Object> equipment = new LinkedHashMap<>();
		if (eqp != null)
		{
			for (EquipmentInventorySlot slot : EquipmentInventorySlot.values())
			{
				Item item = eqp.getItem(slot.getSlotIdx());
				if (item != null && item.getId() > 0)
				{
					equipment.put(slot.name().toLowerCase(), itemMap(item.getId(), item.getQuantity()));
				}
			}
		}
		snap.put("equipment", equipment);

		snap.put("inventory", itemList(inv));
		Map<String, Object> bankBlock = Fields.of(
			"items", bankSynced ? itemList(bank) : new ArrayList<>(),
			"value_gp", bankSynced ? containerValue(bank) : 0L);
		List<long[]> manifest = bankSynced ? BankVisitManifest.canonical(itemCounts(bank)) : null;
		if (manifest != null && manifest.size() == ((List<?>) bankBlock.get("items")).size())
		{
			bankBlock.put("manifest_sha256", BankVisitManifest.sha256(manifest));
			bankBlock.put("item_stacks", manifest.size());
		}
		if (bankSynced)
		{
			List<List<Integer>> placeholders = new ArrayList<>();
			int end = bank.length;
			while (end > 0 && (bank[end - 1] == null || bank[end - 1].getId() <= 0 || bank[end - 1].getQuantity() <= 0)) end--;
			for (int slot = 0; slot < end; slot++)
			{
				Item item = bank[slot];
				if (!realItem(item))
				{
					boolean held = item != null && item.getId() > 0 && item.getQuantity() > 0;
					placeholders.add(Arrays.asList(slot, held ? item.getId() : -1));
				}
			}
			if (varsSettled)
			{
				List<Integer> tabs = new ArrayList<>();
				for (int tab = 0; tab < 9; tab++)
				{
					tabs.add(plugin.client.getVarbitValue(VarbitID.BANK_TAB_1 + tab));
				}
				bankBlock.put("tab_sizes", tabs);
			}
			bankBlock.put("placeholders", placeholders);
		}
		bankBlock.put("observed_at", bankSynced && !plugin.bankVisit.bankReadUnconfirmed(liveBank) ? observedAtSeconds(AccountConnectPlugin.BANK_CONTAINER_ID) : null);
		if (plugin.bankVisit.bankOpenAtCapture(liveBank))
		{
			bankBlock.put("open_at_capture", true);
		}
		snap.put("bank", bankBlock);

		for (Object[] c : CONTAINERS)
		{
			addContainerSnapshot(snap, (String) c[0], plugin.client.getItemContainer((int) c[1]));
		}
		if (plugin.grants.broadCaptureEnabled())
		{
			for (Map.Entry<String, Integer> c : OWN_STORAGE_CONTAINERS.entrySet())
			{
				addContainerSnapshot(snap, c.getKey(), plugin.client.getItemContainer(c.getValue()));
			}
			Map<String, Object> house = plugin.house.layout;
			if (house != null) snap.put("poh_layout", house);
		}

		Map<String, Object> collog = new LinkedHashMap<>();
		List<Integer> obtained = new ArrayList<>(plugin.clogObtained);
		Collections.sort(obtained);
		AccountProgressCapture collection = plugin.activeCollection();
		Map<String, Object> verified = collection == null ? null : collection.verifiedCollection(plugin.client);
		if (verified != null)
		{
			obtained = new ArrayList<>();
			for (Object id : (List<?>) verified.get("obtained_item_ids"))
			{
				obtained.add((Integer) id);
			}
		}
		collog.put("synced", plugin.clogSeen || verified != null);
		if (collection != null)
		{
			collog.put("scan_status", collection.collectionScanStatus());
		}
		collog.put("obtained_count", obtained.size());
		collog.put("obtained_item_ids", obtained);
		if (verified != null)
		{
			collog.put("complete", true);
			collog.put("game_obtained_count", verified.get("game_obtained_count"));
			collog.put("game_total_count", verified.get("game_total_count"));
			collog.put("verified_at_ms", verified.get("verified_at_ms"));
		}
		snap.put("collection_log", collog);
		if (collection != null) snap.put("collection_log_pages", collection.pages());

		long invValue = containerValue(inv);
		long eqpValue = containerValue(eqp);
		long bankValue = bankSynced ? containerValue(bank) : 0L;
		long coins = countItem(inv, COINS_ID) + countItem(eqp, COINS_ID);
		Map<String, Object> wealth = Fields.of(
			"coins_carried", coins, "inventory_gp", invValue, "equipment_gp", eqpValue,
			"bank_gp", bankSynced ? bankValue : null, "ge_escrow_gp", geEscrowGp,
			"net_worth_gp", bankSynced ? (invValue + eqpValue + bankValue + geEscrowGp) : null);
		snap.put("wealth", wealth);

		snap.put("spellbook", plugin.client.getVarbitValue(4070));
		snap.put("attack_style", plugin.client.getVarpValue(VarPlayer.ATTACK_STYLE));
		snap.put("world", plugin.client.getWorld());
		snap.put("location", currentLocation());

		List<String> activePrayers = new ArrayList<>();
		for (Prayer prayer : Prayer.values())
		{
			if (plugin.client.isPrayerActive(prayer))
			{
				activePrayers.add(prayer.name());
			}
		}
		snap.put("prayer_active", activePrayers);

		snap.put("kourend_favour", vars(KOUREND_FAVOUR));
		snap.put("minigame_points", vars(MINIGAME_POINTS));
		if (varsSettled)
		{
			snap.put("tool_leprechaun_raw", vars(TOOL_LEPRECHAUN));
			Map<String, Object> kills = new LinkedHashMap<>();
			for (int id : KILL_COUNT_VARPS) kills.put(Integer.toString(id), plugin.client.getVarpValue(id));
			snap.put("kill_counts_raw", kills);
		}

		return snap;
	}

	static boolean nothingWorn(Player player)
	{
		PlayerComposition look = player == null ? null : player.getPlayerComposition();
		if (look == null) return false;
		for (KitType slot : KitType.values()) if (look.getEquipmentId(slot) >= 0) return false;
		return true;
	}

	private Map<String, Object> vars(Object[] pairs)
	{
		Map<String, Object> values = new LinkedHashMap<>();
		for (int i = 0; i < pairs.length; i += 2)
		{
			int id = (int) pairs[i + 1];
			values.put((String) pairs[i], id < 0 ? plugin.client.getVarpValue(-id) : plugin.client.getVarbitValue(id));
		}
		return values;
	}

	Map<String, Object> currentLocation()
	{
		Player p = plugin.client.getLocalPlayer();
		if (p == null)
		{
			return null;
		}
		WorldPoint wp = p.getWorldLocation();
		if (wp == null)
		{
			return null;
		}
		return Fields.of("region_id", wp.getRegionID(), "plane", wp.getPlane());
	}

	Map<String, Object> itemMap(int id, int qty)
	{
		return Fields.of("id", id, "qty", qty);
	}

	Map<String, Object> itemMapLong(int id, long qty)
	{
		return Fields.of("id", id, "qty", qty);
	}

	boolean realItem(Item item)
	{
		if (item == null || item.getId() <= 0 || item.getQuantity() <= 0)
		{
			return false;
		}
		ItemComposition c = plugin.itemManager == null ? null : plugin.itemManager.getItemComposition(item.getId());
		return c == null || c.getPlaceholderTemplateId() == -1;
	}

	private List<Map<String, Object>> itemList(ItemContainer c)
	{
		return itemList(c == null ? null : c.getItems());
	}

	private List<Map<String, Object>> itemList(Item[] items)
	{
		List<Map<String, Object>> out = new ArrayList<>();
		if (items == null)
		{
			return out;
		}
		for (Item item : items)
		{
			if (realItem(item))
			{
				out.add(itemMap(item.getId(), item.getQuantity()));
			}
		}
		return out;
	}

	long countItem(ItemContainer c, int id)
	{
		if (c == null)
		{
			return 0L;
		}
		long n = 0L;
		for (Item item : c.getItems())
		{
			if (item != null && item.getId() == id)
			{
				n += item.getQuantity();
			}
		}
		return n;
	}

	private long containerValue(ItemContainer c)
	{
		return containerValue(c == null ? null : c.getItems());
	}

	private long containerValue(Item[] items)
	{
		if (items == null)
		{
			return 0L;
		}
		long v = 0L;
		for (Item item : items)
		{
			if (realItem(item))
			{
				v += (long) plugin.itemManager.getItemPrice(item.getId()) * item.getQuantity();
			}
		}
		return v;
	}

	Long observedAtSeconds(int containerId)
	{
		Long ms = containerObservedAtMs.get(containerId);
		return ms == null ? null : ms / 1000L;
	}

	void addContainerSnapshot(Map<String, Object> snap, String key, ItemContainer c)
	{
		if (c == null)
		{
			return;
		}
		if (observedAtSeconds(c.getId()) == null)
		{
			return;
		}
		if ("seed_box".equals(key))
		{
			Map<String,Object> seed = seedBoxSnapshot(c);
			if (seed != null) snap.put(key, seed);
			return;
		}
		Map<String, Object> block = Fields.of(
			"items", itemList(c), "value_gp", containerValue(c), "observed_at", observedAtSeconds(c.getId()));
		snap.put(key, block);
	}

	private Map<String,Object> seedBoxSnapshot(ItemContainer c)
	{
		if (c.getId() != net.runelite.api.gameval.InventoryID.SEED_BOX) return null;
		Item[] raw = c.getItems();
		if (raw == null || raw.length > 4096) return null;
		Map<Integer,Long> totals = new TreeMap<>();
		for (Item item : raw)
		{
			if (item == null || item.getId() < -1 || item.getQuantity() < 0
				|| item.getId() <= 0 && item.getQuantity() > 0) return null;
			if (item.getId() > 0 && item.getQuantity() > 0)
				totals.merge(item.getId(), (long)item.getQuantity(), Long::sum);
		}
		List<Map<String,Object>> items = new ArrayList<>();
		Long estimate = 0L;
		for (Map.Entry<Integer,Long> entry : totals.entrySet())
		{
			items.add(itemMapLong(entry.getKey(), entry.getValue()));
			if (estimate != null)
			{
				long price = plugin.itemManager == null ? -1 : plugin.itemManager.getItemPrice(entry.getKey());
				if (price <= 0) estimate = null;
				else try { estimate = Math.addExact(estimate, Math.multiplyExact(price, entry.getValue())); }
				catch (ArithmeticException overflow) { estimate = null; }
				if (estimate != null && estimate > 9007199254740991L) estimate = null;
			}
		}
		return Fields.of("items", items, "value_gp", estimate,
			"observed_at", observedAtSeconds(net.runelite.api.gameval.InventoryID.SEED_BOX),
			"basis", "client_cached_seed_box", "complete", false,
			"status", items.isEmpty() ? "observed_empty_cache" : "cached_items", "valuation_basis", "client_item_price_estimate");
	}
}
