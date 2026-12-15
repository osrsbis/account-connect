package com.osrsbestinslot.export;

import com.google.common.primitives.Longs;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.HashSet;
import java.util.Set;

final class MinigameLines
{
	private MinigameLines()
	{
	}

	static final String NUM = "(\\d{1,3}(?:,\\d{3})+|\\d+)";

	static final Object[][] LINES = expand(new Object[][]{
		{"tzhaar_ket_rak", "complete", "first|second|third|fourth|fifth|sixth",
			"^Your completion count for TzHaar-Ket-Rak's %s Challenge is: " + NUM + "\\.$", 0, 1},
		{"pvp_arena", "win", null, "^You won! You have(?: now)? won (" + "\\d{1,3}(?:,\\d{3})+|\\d+|one" + ") duels?\\.$", 0, 1},
		{"pvp_arena", "loss", null, "^You were defeated! You have(?: now)? won (" + "\\d{1,3}(?:,\\d{3})+|\\d+|one" + ") duels?\\.$", 0, 1},
		{"pvp_arena", "total", "lost_total", "^You have(?: now)? lost (" + "\\d{1,3}(?:,\\d{3})+|\\d+|one" + ") duels?\\.$", 0, 1},
		{"brimhaven_agility_arena", "points", "tickets_total", "^Your Agility Arena Total Ticket count is: " + NUM + "\\.$", 0, 1},
		{"hallowed_sepulchre", "complete", "floor_1|floor_2|floor_3|floor_4|floor_5",
			"^You have completed %s of the Hallowed Sepulchre! Total completions: " + NUM + "\\.$", 0, 1},
		{"hallowed_sepulchre", "complete", "grand_coffin", "^You have opened the Grand Hallowed Coffin " + NUM + " times?!$", 0, 1},
		{"guardians_of_the_rift", "complete", null, "^Amount of Rifts you have closed: " + NUM + "\\.$", 0, 1},
		{"hunter_rumours", "complete", null, "^You have completed " + NUM + " rumours? for the Hunter Guild\\.$", 0, 1},
		{"forestry", "reward", "anima_bark", "^You've been awarded " + NUM + " Anima-infused bark\\.$", 1, 0},
		{"giants_foundry", "complete", "sword_finished", "^You have successfully finished the sword\\. You should give it to Kovac for a reward\\.$", 0, 0},
		{"giants_foundry", "loss", "sword_damaged", "^This sword is too damaged to keep working\\. You should give it to Kovac and try again\\.$", 0, 0},
		{"pete_kayer", "complete", "special_attack", "^You've completed the Special Attack challenge! You can continue to practice against your sparring partner, with or without movement and prayers, if you wish\\.$", 0, 0},
		{"volcanic_mine", "start", null, "^The mine is currently dormant, and will awaken within the next 30 seconds\\.$", 0, 0},
		{"barbarian_assault", "reward", "high_gamble", "^.{1,80}! High level gamble count: " + NUM + "$", 0, 1},
		{"brimhaven_agility_arena", "reward", "tickets_exchanged", "^Pirate Jackie the Fruit converts " + NUM + " Agility Arena Tickets? into Agility Arena Vouchers?\\.?$", 1, 0},
		{"chompy", "reward", "milestone_xp", "^You've been awarded ranged experience for your relentless pursuit of chompies!$", 0, 0},
		{"forestry", "reward", "reduced", "^As you weren't chopping near the event when it started, you aren't eligible for full rewards\\.$", 0, 0},
		{"mahogany_homes", "complete", null, "^[A-Z][a-z]{1,20} seems happy with your work\\. Talk to (?:him|her) for your reward\\.$", 0, 0},
		{"mahogany_homes", "total", "contracts", "^You have completed " + NUM + " contracts with a total of " + NUM + " points\\.$", 0, 1},
	});

	private static Object[][] expand(Object[][] rows)
	{
		List<Object[]> out = new ArrayList<>();
		for (Object[] row : rows)
		{
			String detail = (String) row[2];
			if (detail == null || !detail.contains("|"))
			{
				out.add(row);
				continue;
			}
			for (String label : detail.split("\\|"))
			{
				Object[] one = row.clone();
				one[2] = label;
				one[3] = ((String) row[3]).replace("%s", Character.toUpperCase(label.charAt(0)) + label.substring(1).replace('_', ' '));
				out.add(one);
			}
		}
		return out.toArray(new Object[0][]);
	}

	private static final Pattern[] COMPILED = new Pattern[LINES.length];

	static
	{
		for (int i = 0; i < LINES.length; i++) COMPILED[i] = Pattern.compile((String) LINES[i][3]);
	}

	static final Object[][] DIALOGUE = {
		{"arceuus_library", "reward", "book_delivered", "^.*(?:You can have this other book|please accept a token of my thanks\\.|Thanks, I'll get on with reading it\\.).*$", 0, 0},
		{"giants_foundry", "complete", "sword_handed_in", "^Sword completed in: .{1,20} at quality: " + NUM + ".*Total swords made in the Giants Foundry: " + NUM + "\\.?$", 1, 2},
		{"rogues_den", "complete", null, "^You gained: " + NUM + " Thieving Experience\\.? " + NUM + " Agility Experience\\.?$", 0, 0},
		{"sorceress_garden", "reward", "juice_xp", "^The man who is not Osman imparts some Thieving advice to you \\(" + NUM + " Thieving experience points\\) as a reward for the sq'irk juice\\.$", 1, 0},
		{"warriors_guild", "reward", "keg_balancing", "^The rather drunk Jimmy scribbles the tokens you've earned from Keg Balancing in the Ledger so that you can claim them from an official member of training staff\\.$", 0, 0},
		{"chompy", "total", "milestone", "^\\*\\*\\* Congratulations! " + NUM + " Chompies! \\*\\*\\*$", 0, 1},
		{"mage_arena", "complete", "guthix_cape", "^You kneel and chant to Guthix.*Suddenly a cape appears in your pack\\.$", 0, 0},
		{"mage_arena", "complete", "saradomin_cape", "^You kneel and chant to Saradomin.*Suddenly a cape appears in your pack\\.$", 0, 0},
		{"mage_arena", "complete", "zamorak_cape", "^You kneel and chant to Zamorak.*Suddenly a cape appears in your pack\\.$", 0, 0},
		{"mage_arena", "complete", "mage_arena_2", "^Kolodion takes your cape and imbues it with the power of the gods before handing it back\\.$", 0, 0},
		{"knight_waves", "complete", null, "^You receive access to the prayers Chivalry and Piety and .*$", 0, 0},
		{"pete_kayer", "complete", "challenge", "^Congratulations! You have completed the challenge!$", 0, 0},
		{"pest_control", "win", null, "^Congratulations! You managed to destroy all the portals! We've awarded you " + NUM + " Void Knight Commendation points?\\. Please also accept these coins as a reward\\.$", 1, 0},
		{"pest_control", "loss", null, "^The Void Knight was killed, another of our Order has fallen and that Island is lost\\.$", 0, 0},
	};

	static final int[] DIALOGUE_TEXTS = {15138822, 15007747, 12648450, 720898};

	static final Object[][] SCREENS = {
		{"barbarian_assault", 32571425, "points_total"}, {"barbarian_assault", 32571439, "individual_points_total"},
		{"barbarian_assault", 32571441, "game_total"}, {"barbarian_assault", 32571443, "game_total_role"},
		{"barbarian_assault", 32571453, "main_points"}, {"barbarian_assault", 32571454, "main_total_points"},
		{"last_man_standing", 25886722, "wins"}, {"last_man_standing", 25886723, "kills"},
		{"last_man_standing", 25886724, "games"},
		{"castle_wars", 3604484, "saradomin_total_score"}, {"castle_wars", 3604486, "zamorak_total_score"},
		{"trouble_brewing", 27131924, "score"}, {"trouble_brewing", 27131925, "pieces_of_eight"},
		{"trouble_brewing", 27131926, "blue_team_final_score"}, {"trouble_brewing", 27131927, "red_team_final_score"},
		{"trouble_brewing", 27131929, "xp_reward"},
		{"soul_wars", 28508177, "players_killed"}, {"soul_wars", 28508181, "areas_captured"},
		{"soul_wars", 28508185, "avatar_damage"}, {"soul_wars", 28508189, "obelisk_sacrifices"},
		{"soul_wars", 28508193, "bones_buried"}, {"soul_wars", 28508197, "zeal_earned"},
		{"soul_wars", 28508201, "lifetime_zeal"}, {"soul_wars", 28508205, "zeal_tokens"},
		{"soul_wars", 28508224, "blue_score"}, {"soul_wars", 28508228, "red_score"},
		{"werewolf_skullball", 24838148, "time"}, {"werewolf_skullball", 24838149, "xp"},
		{"rat_pits", 18415623, "score_p1"}, {"rat_pits", 18415624, "score_p2"},
	};

	static final Set<Integer> SCREEN_GROUPS = new HashSet<>();
	static final Set<String> SCREEN_LABELS = new HashSet<>();

	static
	{
		for (Object[] c : SCREENS)
		{
			SCREEN_GROUPS.add(((int) c[1]) >>> 16);
			SCREEN_LABELS.add((String) c[2]);
		}
	}

	static Map<String, Object> screen(String minigame, Map<String, String> texts)
	{
		Map<String, Object> values = new LinkedHashMap<>();
		for (Map.Entry<String, String> e : texts.entrySet())
		{
			Integer v = KillContext.widgetNumber(e.getValue());
			if (v != null) values.put(e.getKey(), v);
		}
		if (values.isEmpty()) return null;
		return Fields.of("minigame", minigame, "result", "screen", "screen", values);
	}

	private static final Pattern[] DIALOGUE_COMPILED = new Pattern[DIALOGUE.length];

	static
	{
		for (int i = 0; i < DIALOGUE.length; i++) DIALOGUE_COMPILED[i] = Pattern.compile((String) DIALOGUE[i][3]);
	}

	static Map<String, Object> parse(String message)
	{
		return match(LINES, COMPILED, message);
	}

	static Map<String, Object> parseDialogue(String text)
	{
		return match(DIALOGUE, DIALOGUE_COMPILED, text);
	}

	private static Map<String, Object> match(Object[][] table, Pattern[] compiled, String message)
	{
		String text = KillTiming.clean(message);
		if (text.isEmpty()) return null;
		for (int i = 0; i < table.length; i++)
		{
			Matcher m = compiled[i].matcher(text);
			if (!m.matches()) continue;
			Map<String, Object> out = Fields.of("minigame", table[i][0], "result", table[i][1]);
			if (table[i][2] != null) out.put("detail", table[i][2]);
			Long count = number(m, (int) table[i][4]);
			Long total = number(m, (int) table[i][5]);
			if ((int) table[i][4] > 0 && count == null) return null;
			if ((int) table[i][5] > 0 && total == null) return null;
			if (count != null) out.put("count", count);
			if (total != null) out.put("total", total);
			return out;
		}
		return null;
	}

	private static Long number(Matcher m, int group)
	{
		if (group <= 0) return null;
		String g = m.group(group);
		if (g == null) return null;
		if (g.equalsIgnoreCase("one")) return 1L;
		Long v = Longs.tryParse(g.replace(",", ""));
		return v == null || v < 0 || v > Integer.MAX_VALUE ? null : v;
	}
}
