package com.osrsbestinslot.export;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

final class BankVisitManifest
{
	static final int MAX_STACKS = 150;
	static final int FIELDS_BUDGET = 7680;

	private BankVisitManifest()
	{
	}

	static List<long[]> canonical(Map<Integer, Long> counts)
	{
		TreeMap<Integer, Long> sorted = new TreeMap<>();
		if (counts != null)
		{
			for (Map.Entry<Integer, Long> e : counts.entrySet())
			{
				if (e.getKey() != null && e.getKey() > 0 && e.getValue() != null && e.getValue() > 0)
				{
					sorted.merge(e.getKey(), e.getValue(), Long::sum);
				}
			}
		}
		List<long[]> out = new ArrayList<>(sorted.size());
		for (Map.Entry<Integer, Long> e : sorted.entrySet())
		{
			out.add(new long[]{e.getKey(), e.getValue()});
		}
		return out;
	}

	static String json(List<long[]> list)
	{
		StringBuilder b = new StringBuilder("[");
		for (int i = 0; i < list.size(); i++)
		{
			if (i > 0)
			{
				b.append(',');
			}
			b.append('[').append(list.get(i)[0]).append(',').append(list.get(i)[1]).append(']');
		}
		return b.append(']').toString();
	}

	static String sha256(List<long[]> list)
	{
		return EventSpool.sha256Hex(json(list));
	}

	static int stackLength(long[] s)
	{
		return 3 + Long.toString(s[0]).length() + Long.toString(s[1]).length();
	}

	static List<List<long[]>> chunk(List<long[]> list, int emptyChunkLength)
	{
		List<List<long[]>> out = new ArrayList<>();
		List<long[]> cur = new ArrayList<>();
		int len = emptyChunkLength;
		for (long[] s : list)
		{
			int add = stackLength(s) + (cur.isEmpty() ? 0 : 1);
			if (!cur.isEmpty() && (cur.size() >= MAX_STACKS || len + add > FIELDS_BUDGET))
			{
				out.add(cur);
				cur = new ArrayList<>();
				len = emptyChunkLength;
				add = stackLength(s);
			}
			cur.add(s);
			len += add;
		}
		if (!cur.isEmpty())
		{
			out.add(cur);
		}
		return out;
	}
}
