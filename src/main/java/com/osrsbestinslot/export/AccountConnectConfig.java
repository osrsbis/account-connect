package com.osrsbestinslot.export;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup("osrsbisexport")
public interface AccountConnectConfig extends Config
{
	@ConfigItem(
		keyName = "linkToken",
		name = "Link token",
		description =
			"Paste the token from osrsbestinslot.com (Connect account) to link this client. This "
			+ "uploads YOUR OWN account to osrsbestinslot.com, a "
			+ "3rd-party server not controlled or verified by the RuneLite developers: your display "
			+ "name, account hash, account type, current world and location, skills, total and combat "
			+ "level, quests, achievement diaries, combat achievements, slayer task, collection log, "
			+ "equipment, inventory, bank, rune pouch, seed vault, Grand Exchange offers, wealth, "
			+ "spellbook, attack style, active prayers, Kourend favour and minigame points. "
			+ "It also uploads your account activity: Grand Exchange and "
			+ "general-store buys and sells, completed trades and the "
			+ "items each side exchanged, items you loot from kills and from reward chests (raids, "
			+ "Barrows, clue caskets and similar), items you drop, pick up or alch, deaths, level-ups, "
			+ "and login and logout times. Your IP address reaches the server with every upload. Clear the "
			+ "token to stop all of it.",
		position = 2
	)
	default String linkToken()
	{
		return "";
	}

	@ConfigItem(
		keyName = "apiBaseUrl",
		name = "API base URL",
		description = "Where to send the snapshot. Leave as default unless testing.",
		position = 3
	)
	default String apiBaseUrl()
	{
		return "https://www.osrsbestinslot.com/wp-json/osrsbis/v1";
	}

	@ConfigItem(
		keyName = "flipper",
		name = "Enable Flipper",
		description = "Enable Flipper",
		position = 4
	)
	default boolean flipper()
	{
		return false;
	}
}
