package com.osrsbestinslot.export;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class RewardLootCapture
{
	static final int TEMPOROSS_REGION = 12588;
	static final int WINTERTODT_REGION = 6461;
	static final int GUARDIANS_OF_THE_RIFT_REGION = 14484;
	static final String LOOT_LINE = "You found some loot: ";
	static final String HERBIBOAR_LINE = "You harvest herbs from the herbiboar, whereupon it escapes.";
	static final int ARM_TICKS = 10;

	private String armedSource;
	private int armedTick = -1;
	private Map<Integer, Long> before;

	static String source(String text, int regionId)
	{
		if (text == null) return null;
		if (text.equals(HERBIBOAR_LINE)) return "Herbiboar";
		if (!text.startsWith(LOOT_LINE)) return null;
		switch (regionId)
		{
			case TEMPOROSS_REGION:
				return "Reward pool (Tempoross)";
			case WINTERTODT_REGION:
				return "Reward cart (Wintertodt)";
			case GUARDIANS_OF_THE_RIFT_REGION:
				return "Guardians of the Rift";
			default:
				return null;
		}
	}

	void arm(String source, int tick, Map<Integer, Long> inventory)
	{
		if (source == null || inventory == null) return;
		armedSource = source;
		armedTick = tick;
		before = new HashMap<>(inventory);
	}

	boolean armed()
	{
		return armedSource != null;
	}

	void reset()
	{
		armedSource = null;
		armedTick = -1;
		before = null;
	}

	Map<String, Object> inventoryChanged(int tick, Map<Integer, Long> after)
	{
		if (armedSource == null) return null;
		if (tick - armedTick > ARM_TICKS || tick < armedTick || after == null)
		{
			reset();
			return null;
		}
		List<long[]> gained = new ArrayList<>();
		for (Map.Entry<Integer, Long> e : after.entrySet())
		{
			int id = e.getKey();
			long now = e.getValue() == null ? 0 : e.getValue();
			long was = before.getOrDefault(id, 0L);
			if (id > 0 && now > was) gained.add(new long[]{id, now - was});
		}
		if (gained.isEmpty()) return null;
		Map<String, Object> out = Fields.of("source", armedSource, "items", gained);
		reset();
		return out;
	}
}
