package com.osrsbestinslot.export;

import java.util.LinkedHashMap;
import java.util.Map;

final class GameVarsCapture
{
	private GameVarsCapture()
	{
	}

	static Map<String, Object> encode(int[] varps)
	{
		if (varps == null)
		{
			return null;
		}
		Map<String, Object> nz = new LinkedHashMap<>();
		StringBuilder canon = new StringBuilder();
		for (int i = 0; i < varps.length; i++)
		{
			if (varps[i] != 0)
			{
				nz.put(Integer.toString(i), varps[i]);
				canon.append(i).append('=').append(varps[i]).append(';');
			}
		}
		return Fields.of("n", varps.length, "nz", nz, "sha", EventSpool.sha256Hex(canon.toString()));
	}

	static int varbit(int varpValue, int lsb, int msb)
	{
		int width = msb - lsb + 1;
		int mask = width >= 32 ? -1 : (1 << width) - 1;
		return (varpValue >>> lsb) & mask;
	}
}
