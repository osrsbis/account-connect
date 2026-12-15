package com.osrsbestinslot.export;

import java.awt.Color;
import net.runelite.client.ui.overlay.components.LineComponent;

class StoreResetOverlay extends StoreOverlay
{
	static final int URGENT_SECONDS = 12;

	static final int SAFE_SECONDS = 25;

	static final Color GREEN = new Color(106, 214, 106);
	static final Color AMBER = new Color(245, 184, 56);
	static final Color RED = new Color(232, 88, 88);
	static final Color DIM = new Color(140, 140, 140);
	private static final Color LABEL = new Color(215, 215, 215);

	private static final int PANEL_WIDTH = 112;

	StoreResetOverlay(AccountConnectPlugin plugin)
	{
		super(plugin, PANEL_WIDTH, 0);
	}

	@Override
	void addRows()
	{
		long remainMs = plugin.store.msUntilNextResetForDisplay();
		lastText = resetText(remainMs);
		lastColor = remainMs <= 0 ? DIM : countdownColor((int) ((remainMs + 999) / 1000));

		panelComponent.getChildren().add(LineComponent.builder()
			.left("Reset")
			.leftColor(LABEL)
			.right(lastText)
			.rightColor(lastColor)
			.build());
	}

	static Color countdownColor(int secs)
	{
		if (secs <= URGENT_SECONDS)
		{
			return RED;
		}
		return secs >= SAFE_SECONDS ? GREEN : AMBER;
	}

	static String resetText(long remainMs)
	{
		if (remainMs <= 0)
		{
			return "sell junk";
		}
		return ((int) ((remainMs + 999) / 1000)) + "s";
	}

	String lastText = "";
	Color lastColor;
}
