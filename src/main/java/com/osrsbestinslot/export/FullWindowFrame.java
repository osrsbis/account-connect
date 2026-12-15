package com.osrsbestinslot.export;

import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

final class FullWindowFrame
{
	static final int MAX_PER_HOUR = 6;
	static final Set<String> TRIGGERS = new HashSet<>(Arrays.asList(
		"kill_count", "loot", "minigame", "attempt_end", "verification_discovery"));

	private FullWindowFrame()
	{
	}

	static boolean blank(BufferedImage image)
	{
		int w = image.getWidth(), h = image.getHeight();
		if (w <= 0 || h <= 0) return true;
		int first = image.getRGB(0, 0) & 0xFFFFFF;
		int stepX = Math.max(1, w / 64), stepY = Math.max(1, h / 64);
		for (int y = 0; y < h; y += stepY)
			for (int x = 0; x < w; x += stepX)
				if ((image.getRGB(x, y) & 0xFFFFFF) != first) return false;
		return true;
	}
}
