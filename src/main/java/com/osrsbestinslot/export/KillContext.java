package com.osrsbestinslot.export;

import com.google.common.primitives.Longs;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class KillContext
{
	private KillContext() {}

	static final String[] SKILLS = {"attack", "strength", "defence", "ranged", "magic", "hitpoints", "prayer"};
	static final String PARTY_FAILED = "Your party failed to complete the challenge";

	static Map<String, Object> build(List<long[]> worn, List<long[]> inventory, int[] boosted, int[] real,
		Integer specialEnergy, Boolean membersWorld, Integer toaRaidLevel)
	{
		if (worn == null || inventory == null || boosted == null || real == null
			|| boosted.length != SKILLS.length || real.length != SKILLS.length) return null;
		Map<String, Object> out = Fields.of("worn", pairs(worn), "inventory", pairs(inventory));
		Map<String, Object> levels = new LinkedHashMap<>();
		for (int i = 0; i < SKILLS.length; i++)
		{
			List<Integer> pair = new ArrayList<>();
			pair.add(boosted[i]);
			pair.add(real[i]);
			levels.put(SKILLS[i], pair);
		}
		out.put("levels_boosted_real", levels);
		out.put("special_energy", specialEnergy == null ? null : specialEnergy / 10);
		out.put("world_members", membersWorld);
		if (toaRaidLevel != null) out.put("toa_raid_level", toaRaidLevel);
		return out;
	}

	private static List<List<Long>> pairs(List<long[]> items)
	{
		List<List<Long>> out = new ArrayList<>();
		for (long[] it : items)
		{
			if (it == null || it.length != 2 || it[0] <= 0 || it[1] <= 0) continue;
			List<Long> p = new ArrayList<>();
			p.add(it[0]);
			p.add(it[1]);
			out.add(p);
		}
		return out;
	}

	static boolean partyFailed(String cleanText)
	{
		return cleanText != null && cleanText.startsWith(PARTY_FAILED);
	}

	static final Object[][] ACTIVITY_COUNTERS = {
		{"doom_level_1_completions", "varp", 4808}, {"doom_level_2_completions", "varp", 4809},
		{"doom_level_3_completions", "varp", 4810}, {"doom_level_4_completions", "varp", 4811},
		{"doom_level_5_completions", "varp", 4812}, {"doom_level_6_completions", "varp", 4813},
		{"doom_level_7_completions", "varp", 4814}, {"doom_level_8_completions", "varp", 4815},
		{"doom_level_8_plus_completions", "varp", 4816}, {"doom_deepest_level", "varp", 4806},
		{"colosseum_waves_completed", "varp", 4131}, {"colosseum_highest_wave", "varbit", 11410},
		{"tempoross_permits", "varbit", 11936}, {"tithe_points", "varbit", 4893},
		{"ba_attacker_base", "varbit", 4759}, {"ba_collector_base", "varbit", 4760},
		{"ba_healer_base", "varbit", 4761}, {"ba_defender_base", "varbit", 4762},
		{"jad_kills", "varp", VarPlayerID.TOTAL_JAD_KILLS}, {"zuk_kills", "varp", VarPlayerID.TOTAL_ZUK_KILLS},
		{"sol_heredit_kills", "varp", VarPlayerID.TOTAL_SOL_KILLS}, {"doom_levels_total", "varp", VarPlayerID.TOTAL_DOM_LEVELS},
		{"gauntlet_completions", "varp", VarPlayerID.TOTAL_COMPLETED_GAUNTLET},
		{"corrupted_gauntlet_completions", "varp", VarPlayerID.TOTAL_COMPLETED_GAUNTLET_HM},
		{"fractured_archive_completions", "varp", VarPlayerID.TOTAL_COMPLETED_THEFRACTUREDARCHIVE},
		{"wintertodt_subdued", "varp", VarPlayerID.TOTAL_WINTERTODT_KILLS}, {"tempoross_kills", "varp", VarPlayerID.TOTAL_TEMPOROSS_KILLS},
		{"gotr_total", "varp", VarPlayerID.TOTAL_GOTR_KILLS},
		{"cox_completions", "varp", VarPlayerID.TOTAL_COMPLETED_XERICCHAMBERS},
		{"cox_cm_completions", "varp", VarPlayerID.TOTAL_COMPLETED_XERICCHAMBERS_CHALLENGE},
		{"tob_completions", "varp", VarPlayerID.TOTAL_COMPLETED_THEATREOFBLOOD},
		{"tob_hard_completions", "varp", VarPlayerID.TOTAL_COMPLETED_THEATREOFBLOOD_HARD},
		{"tob_entry_completions", "varp", VarPlayerID.TOTAL_COMPLETED_THEATREOFBLOOD_STORY},
		{"toa_entry_completions", "varp", VarPlayerID.TOTAL_COMPLETED_TOMBSOFAMASCUT_ENTRY},
		{"toa_completions", "varp", VarPlayerID.TOTAL_COMPLETED_TOMBSOFAMASCUT},
		{"toa_expert_completions", "varp", VarPlayerID.TOTAL_COMPLETED_TOMBSOFAMASCUT_EXPERT},
		{"nightmare_kills", "varp", VarPlayerID.TOTAL_NIGHTMARE_KILLS},
		{"phosani_kills", "varp", VarPlayerID.TOTAL_NIGHTMARE_CHALLENGE_KILLS},
		{"nex_kills", "varp", VarPlayerID.TOTAL_NEX_KILLS}, {"zalcano_kills", "varp", VarPlayerID.TOTAL_ZALCANO_KILLS},
		{"moons_chests", "varp", VarPlayerID.TOTAL_PMOON_CHESTS}, {"yama_kills", "varp", VarPlayerID.TOTAL_YAMA_KILLS},
		{"maggot_king_kills", "varp", VarPlayerID.TOTAL_MAGGOT_KING_KILLS},
		{"soul_wars_zeal", "varp", VarPlayerID.SOUL_WARS_ZEAL}, {"soul_wars_games", "varp", VarPlayerID.SOUL_WARS_TOTAL_GAMES},
		{"giants_foundry_points", "varp", VarPlayerID.GIANTS_FOUNDRY_REWARD_SHOP_POINTS},
		{"mixology_orders", "varp", VarPlayerID.TOTAL_MIXOLOGY_ORDERS},
		{"mixology_mox_points", "varp", VarPlayerID.MIXOLOGY_MOX_POINTS},
		{"mixology_aga_points", "varp", VarPlayerID.MIXOLOGY_AGA_POINTS},
		{"mixology_lye_points", "varp", VarPlayerID.MIXOLOGY_LYE_POINTS},
		{"castle_wars_wins", "varp", VarPlayerID.CASTLEWARS_WINS},
		{"castle_wars_games", "varp", VarPlayerID.CASTLEWARS_GAMES_PLAYED},
		{"soul_wars_wins", "varp", VarPlayerID.SOUL_WARS_TOTAL_WINS},
		{"soul_wars_kills", "varp", VarPlayerID.SOUL_WARS_TOTAL_KILLS},
		{"soul_wars_zeal_tokens", "varp", VarPlayerID.SOUL_WARS_ZEAL_TOKENS},
		{"ba_high_gambles", "varbit", VarbitID.BARBASSAULT_GAMBLECOUNT},
		{"ba_queen_kills", "varbit", VarbitID.BARBASSAULT_QUEENKILLS_EXTRA},
		{"nmz_reward_points", "varp", VarPlayerID.NZONE_REWARDPOINTS},
		{"lms_rank", "varp", VarPlayerID.BR_RANK},
		{"bounty_hunter_points", "varp", VarPlayerID.BH_2023_POINTS},
		{"bounty_hunter_target_kills", "varp", VarPlayerID.BH_2023_TARGET_KILL},
		{"bounty_hunter_rogue_kills", "varp", VarPlayerID.BH_2023_ROGUE_KILL},
		{"pvp_arena_rank_points", "varbit", VarbitID.PVPA_RANK_POINTS},
		{"pvp_arena_reward_points", "varbit", VarbitID.PVPA_POINTS_CURRENCY},
		{"vale_totems_research_points", "varp", VarPlayerID.ENT_TOTEMS_RESEARCH_POINTS},
		{"golem_crafting_count", "varbit", VarbitID.GOLEM_CRAFTING_COUNT},
		{"warriors_guild_games", "varp", VarPlayerID.WARGUILD_GAMES},
		{"tzhaar_ket_rak_1_completions", "varp", VarPlayerID.JAD_CHALLENGE_1_COMPLETIONS},
		{"tzhaar_ket_rak_2_completions", "varp", VarPlayerID.JAD_CHALLENGE_2_COMPLETIONS},
		{"tzhaar_ket_rak_3_completions", "varp", VarPlayerID.JAD_CHALLENGE_3_COMPLETIONS},
		{"tzhaar_ket_rak_4_completions", "varp", VarPlayerID.JAD_CHALLENGE_4_COMPLETIONS},
		{"tzhaar_ket_rak_5_completions", "varp", VarPlayerID.JAD_CHALLENGE_5_COMPLETIONS},
		{"tzhaar_ket_rak_6_completions", "varp", VarPlayerID.JAD_CHALLENGE_6_COMPLETIONS},
		{"castle_wars_losses", "varp", VarPlayerID.CASTLEWARS_LOSS},
		{"castle_wars_game_kills", "varbit", VarbitID.CASTLEWARS_KILLS},
		{"castle_wars_game_caps", "varbit", VarbitID.CASTLEWARS_CAPS},
		{"lms_game_kills", "varbit", VarbitID.BR_KILLCOUNT},
		{"pest_control_activity", "varbit", VarbitID.PEST_ACTIVITY_COUNTER},
		{"gotr_elemental_this_game", "varbit", VarbitID.GOTR_ELEMENTAL_EARNED_THIS_GAME},
		{"gotr_catalytic_this_game", "varbit", VarbitID.GOTR_CATALYTIC_EARNED_THIS_GAME},
		{"gotr_finished_game", "varbit", VarbitID.GOTR_PLAYER_HAS_FINISHED_GAME},
		{"trawler_contribution", "varbit", VarbitID.TRAWLER_CONTRIBUTION},
		{"tzhaar_fight_pit_remaining", "varp", VarPlayerID.TZHAAR_FIGHTPIT_REMAINING},
		{"archery_target_count", "varp", VarPlayerID.TARGETCOUNT},
		{"archery_target_score", "varp", VarPlayerID.TARGETSCORE},
		{"barracuda_tempor_tantrum_completed", "varp", VarPlayerID.SAILING_BT_TRIAL_TEMPOR_TANTRUM_COMPLETED},
		{"barracuda_jubbly_jive_completed", "varp", VarPlayerID.SAILING_BT_TRIAL_JUBBLY_JIVE_COMPLETED},
		{"barracuda_gwenith_glide_completed", "varp", VarPlayerID.SAILING_BT_TRIAL_GWENITH_GLIDE_COMPLETED},
		{"gnome_restaurant_credits", "varbit", VarbitID.ALUFT_CREDITS},
		{"pyramid_plunder_room", "varbit", VarbitID.NTK_ROOM_NUMBER},
		{"trouble_brewing_pieces", "varp", VarPlayerID.BREW_PIECES},
		{"tai_bwo_cleanup_progress", "varbit", VarbitID.CLEANUP_PROGRESS},
		{"tai_bwo_cleanup", "varp", VarPlayerID.TAI_BWO_CLEANUP},
		{"tears_of_guthix_tears", "varbit", VarbitID.TOG_TEARS_COLLECTED},
		{"stealing_artefacts_completed", "varbit", VarbitID.PISCARILIUS_BURGLARY_COMPLETED},
		{"stealing_valuables_lifetime", "varp", VarPlayerID.VARLAMORE_THIEVING_HOUSE_VALUABLES_LIFETIME},
		{"wise_old_man_task_count", "varbit", VarbitID.WOM_NUMBER},
		{"games_room_draughts_rank", "varp", VarPlayerID.BOARDGAMES_DRAUGHTS_RANK},
		{"games_room_runelink_rank", "varp", VarPlayerID.BOARDGAMES_RUNELINK_RANK},
		{"games_room_runesquares_rank", "varp", VarPlayerID.BOARDGAMES_RUNESQUARES_RANK},
		{"games_room_runeversi_rank", "varp", VarPlayerID.BOARDGAMES_RUNEVERSI_RANK},
		{"shades_temple_sanctity", "varp", VarPlayerID.TEMPLE_SANCTITY_P},
		{"miscellania_coffers", "varbit", VarbitID.MISC_COFFERS},
		{"miscellania_approval", "varbit", VarbitID.MISC_APPROVAL},
		{"blast_furnace_bronze_bars", "varbit", VarbitID.BLAST_FURNACE_BRONZE_BARS},
		{"blast_furnace_iron_bars", "varbit", VarbitID.BLAST_FURNACE_IRON_BARS},
		{"blast_furnace_steel_bars", "varbit", VarbitID.BLAST_FURNACE_STEEL_BARS},
		{"blast_furnace_mithril_bars", "varbit", VarbitID.BLAST_FURNACE_MITHRIL_BARS},
		{"blast_furnace_adamantite_bars", "varbit", VarbitID.BLAST_FURNACE_ADAMANTITE_BARS},
		{"blast_furnace_runite_bars", "varbit", VarbitID.BLAST_FURNACE_RUNITE_BARS},
		{"blast_furnace_gold_bars", "varbit", VarbitID.BLAST_FURNACE_GOLD_BARS},
		{"blast_furnace_silver_bars", "varbit", VarbitID.BLAST_FURNACE_SILVER_BARS},
		{"blast_mine_coal", "varbit", VarbitID.LOVAKENGJ_ORE_COAL_BIGGER},
		{"blast_mine_gold", "varbit", VarbitID.LOVAKENGJ_ORE_GOLD_BIGGER},
		{"blast_mine_mithril", "varbit", VarbitID.LOVAKENGJ_ORE_MITHRIL_BIGGER},
		{"blast_mine_adamantite", "varbit", VarbitID.LOVAKENGJ_ORE_ADAMANTITE_BIGGER},
		{"blast_mine_runite", "varbit", VarbitID.LOVAKENGJ_ORE_RUNITE_BIGGER},
		{"mage_arena_state", "varp", VarPlayerID.MAGEARENA},
		{"mage_arena_2_progress", "varbit", VarbitID.MA2_PROGRESS},
		{"knight_waves_state", "varbit", VarbitID.KR_KNIGHTWAVES_STATE},
		{"pete_kayer_prayer", "varbit", VarbitID.PVPTUT_PRAYER_COMPLETE},
		{"pete_kayer_freeze", "varbit", VarbitID.PVPTUT_FREEZE_COMPLETE},
		{"pete_kayer_special_attack", "varbit", VarbitID.PVPTUT_SPECIAL_ATTACK_COMPLETE},
		{"pete_kayer_gear_switch", "varbit", VarbitID.PVPTUT_GEAR_SWITCH_COMPLETE},
		{"pete_kayer_combo_eating", "varbit", VarbitID.PVPTUT_COMBO_EATING_COMPLETE},
		{"pete_kayer_boss_medium", "varbit", VarbitID.PVPTUT_BOSS_MEDIUM_COMPLETE},
		{"pete_kayer_boss_expert", "varbit", VarbitID.PVPTUT_BOSS_EXPERT_COMPLETE},
		{"gnome_ball_score", "varbit", VarbitID.GNOMEBALL_SCORE},
	};

	static final Set<String> TOTALS = new HashSet<>(Arrays.asList(
		"doom_level_1_completions", "doom_level_2_completions", "doom_level_3_completions", "doom_level_4_completions",
		"doom_level_5_completions", "doom_level_6_completions", "doom_level_7_completions", "doom_level_8_completions",
		"doom_level_8_plus_completions", "colosseum_waves_completed", "jad_kills", "zuk_kills", "sol_heredit_kills",
		"doom_levels_total", "gauntlet_completions", "corrupted_gauntlet_completions", "fractured_archive_completions",
		"wintertodt_subdued", "tempoross_kills", "gotr_total", "cox_completions", "cox_cm_completions",
		"tob_completions", "tob_hard_completions", "tob_entry_completions", "toa_entry_completions",
		"toa_completions", "toa_expert_completions", "nightmare_kills", "phosani_kills", "nex_kills", "zalcano_kills",
		"moons_chests", "yama_kills", "maggot_king_kills", "mixology_orders"));

	static final Set<String> BALANCES = new HashSet<>(Arrays.asList(
		"tempoross_permits", "tithe_points", "ba_attacker_base", "ba_collector_base", "ba_healer_base",
		"ba_defender_base", "soul_wars_zeal", "soul_wars_zeal_tokens", "giants_foundry_points", "mixology_mox_points",
		"mixology_aga_points", "mixology_lye_points", "nmz_reward_points", "bounty_hunter_points",
		"pvp_arena_reward_points", "vale_totems_research_points", "lms_rank", "pvp_arena_rank_points",
		"mta_telekinetic_points", "mta_alchemist_points", "mta_enchantment_points", "mta_graveyard_points",
		"pest_control_points", "lms_points", "volcanic_mine_points", "mahogany_homes_points", "pvp_arena_shop_points"));

	static String kindOf(String key)
	{
		return TOTALS.contains(key) ? "total" : BALANCES.contains(key) ? "balance" : "unverified";
	}

	static final Object[][] WIDGET_COUNTERS = {
		{"mta_telekinetic_points", 36241418}, {"mta_alchemist_points", 36241419},
		{"mta_enchantment_points", 36241420}, {"mta_graveyard_points", 36241421},
		{"pest_control_points", 26673157},
		{"pest_control_points", 15925256},
		{"lms_points", 42270728},
		{"volcanic_mine_points", 40108037},
		{"mahogany_homes_points", 44105736},
		{"pvp_arena_shop_points", 50397190},
		{"volcanic_mine_game_points", 40042505},
	};

	static final Set<String> WIDGET_KEYS = new HashSet<>();
	static
	{
		for (Object[] c : WIDGET_COUNTERS) WIDGET_KEYS.add((String) c[0]);
	}

	private static final Pattern WIDGET_NUMBER =
		Pattern.compile("^(?:[A-Za-z][A-Za-z ']{0,40}:\\s*)?(\\d{1,3}(?:,\\d{3})*|\\d+)$");

	static Integer widgetNumber(String text)
	{
		if (text == null) return null;
		Matcher m = WIDGET_NUMBER.matcher(text.replaceAll("<[^>]*>", "").trim());
		if (!m.matches()) return null;
		Long v = Longs.tryParse(m.group(1).replace(",", ""));
		return v == null || v > Integer.MAX_VALUE ? null : v.intValue();
	}

	static final class ActivityCounters
	{
		static final int SETTLE_TICKS = 2;
		private final Map<String, Integer> last = new LinkedHashMap<>();
		private int ticks;

		void reset()
		{
			last.clear();
			ticks = 0;
		}

		List<Map<String, Object>> tick(Map<String, Integer> now)
		{
			List<Map<String, Object>> out = new ArrayList<>();
			if (now == null) return out;
			boolean settling = ticks++ < SETTLE_TICKS;
			for (Map.Entry<String, Integer> e : now.entrySet())
			{
				Integer v = e.getValue();
				if (v == null) continue;
				Integer prev = last.put(e.getKey(), v);
				if (prev == null && WIDGET_KEYS.contains(e.getKey()))
				{
					Map<String, Object> row = Fields.of(
						"key", e.getKey(), "to", v, "kind", kindOf(e.getKey()), "seen", "first");
					out.add(row);
					continue;
				}
				if (settling || prev == null || prev.intValue() == v.intValue()) continue;
				Map<String, Object> row = Fields.of(
					"key", e.getKey(), "from", prev, "to", v, "kind", kindOf(e.getKey()));
				out.add(row);
			}
			return out;
		}
	}

	static final class SlayerTasks
	{
		private Integer lastStreak;
		private Integer lastTarget;

		void reset()
		{
			lastStreak = null;
			lastTarget = null;
		}

		Map<String, Object> tick(Integer streak, Integer target)
		{
			Map<String, Object> out = null;
			if (streak != null && lastStreak != null && streak == lastStreak + 1)
			{
				out = Fields.of("tasks_completed", streak, "task_target_id", lastTarget != null && lastTarget > 0 ? lastTarget : null);
			}
			if (streak != null) lastStreak = streak;
			if (target != null && target > 0) lastTarget = target;
			return out;
		}
	}
}
