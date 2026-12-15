package com.osrsbestinslot.export;

import java.util.List;
import java.util.Map;

final class EventPriority
{
	static final int P0 = 0;
	static final int P1 = 1;
	static final int P2 = 2;
	static final String FRAME_BOUND = "__frame_bound";

	private EventPriority()
	{
	}

	static int classOf(String type)
	{
		if (type == null)
		{
			return P2;
		}
		if (type.startsWith("ge_") || type.startsWith("store_") || type.equals("shop_item_taken") || type.equals("trade") || type.equals("death")
			|| type.equals("login") || type.equals("logout"))
		{
			return P0;
		}
		if (type.equals("loot") || type.equals("drop") || type.equals("pickup") || type.equals("alch")
			|| type.equals("ground_removed") || type.equals("level_up") || type.equals("kill_count")
			|| type.equals("pet") || type.equals("bank_session") || type.startsWith("bank_visit_")
			|| type.startsWith("drop_recording_clip"))
		{
			return P1;
		}
		return P2;
	}

	static int rowClass(Map<String, Object> row)
	{
		Object t = row.get("type");
		return classOf(t == null ? null : String.valueOf(t));
	}

	static int evictIndex(List<Map<String, Object>> pending)
	{
		int best = -1;
		int bestClass = -1;
		int oldestFrameRow = -1;
		for (int i = 0; i < pending.size(); i++)
		{
			Map<String, Object> row = pending.get(i);
			int c = rowClass(row);
			if (c == P2 && Boolean.TRUE.equals(row.get(FRAME_BOUND)))
			{
				if (oldestFrameRow < 0) oldestFrameRow = i;
				continue;
			}
			if (c > bestClass)
			{
				bestClass = c;
				best = i;
				if (c == P2)
				{
					return i;
				}
			}
		}
		return oldestFrameRow >= 0 ? oldestFrameRow : best;
	}
}
