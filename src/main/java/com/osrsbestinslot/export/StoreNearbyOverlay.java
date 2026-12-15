package com.osrsbestinslot.export;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.runelite.client.ui.overlay.components.LineComponent;
import net.runelite.client.ui.overlay.components.TitleComponent;

class StoreNearbyOverlay extends StoreOverlay
{
	static final int DISPLAY_CAP = 6;

	static final int RSN_MAX_CHARS = 12;

	static final int PANEL_WIDTH = 196;

	static final int DISPLAY_RANGE_TILES = 15;

	private static final Color GOLD = new Color(255, 193, 71);
	private static final Color NAME = new Color(225, 225, 225);
	private static final Color NEAR = new Color(190, 190, 190);
	private static final Color DIM = new Color(140, 140, 140);

	StoreNearbyOverlay(AccountConnectPlugin plugin)
	{
		super(plugin, PANEL_WIDTH, 32);
	}

	@Override
	void addRows()
	{
		List<String[]> rows = visibleRows(plugin.store.nearbyPlayersForOverlay(DISPLAY_CAP));

		panelComponent.getChildren().add(TitleComponent.builder()
			.text(rows.isEmpty() ? "Nobody nearby" : "Nearby (" + rows.size() + ")")
			.color(rows.isEmpty() ? DIM : NAME)
			.build());

		for (String[] row : rows)
		{
			int dist = Integer.parseInt(row[2]);
			panelComponent.getChildren().add(LineComponent.builder()
				.left(row[0])
				.right(row[1])
				.leftColor(dist <= 1 ? GOLD : NAME)
				.rightColor(distanceColor(dist))
				.build());
		}
	}

	static Color distanceColor(int dist)
	{
		if (dist <= 1)
		{
			return GOLD;
		}
		return dist <= 5 ? NEAR : DIM;
	}

	static String shortenRsn(String rsn)
	{
		if (rsn == null)
		{
			return "";
		}
		if (rsn.length() <= RSN_MAX_CHARS)
		{
			return rsn;
		}
		return rsn.substring(0, RSN_MAX_CHARS - 1) + "\u2026";
	}

	static List<String[]> visibleRows(List<Map<String, Object>> nearby)
	{
		List<String[]> out = new ArrayList<>();
		if (nearby == null)
		{
			return out;
		}
		for (Map<String, Object> p : nearby)
		{
			Object rsnValue = p.get("rsn");
			Object distValue = p.get("dist");
			if (!(rsnValue instanceof String) || !(distValue instanceof Integer))
			{
				continue;
			}
			int dist = (Integer) distValue;
			if (dist > DISPLAY_RANGE_TILES)
			{
				continue;
			}
			String right = dist <= 1 ? "beside you" : dist + " tiles";
			Object cb = p.get("cb");
			if (cb instanceof Integer)
			{
				right = right + "  lvl " + cb;
			}
			out.add(new String[]{shortenRsn((String) rsnValue), right, String.valueOf(dist)});
			if (out.size() >= DISPLAY_CAP)
			{
				break;
			}
		}
		return out;
	}
}
