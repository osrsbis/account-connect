package com.osrsbestinslot.export;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPanel;
import net.runelite.client.ui.overlay.OverlayPosition;

abstract class StoreOverlay extends OverlayPanel
{
	private static final Color PLATE = new Color(26, 26, 26, 235);

	final AccountConnectPlugin plugin;
	private final int panelWidth;
	private final int below;

	StoreOverlay(AccountConnectPlugin plugin, int panelWidth, int below)
	{
		super(plugin);
		this.plugin = plugin;
		this.panelWidth = panelWidth;
		this.below = below;
		setPosition(OverlayPosition.DYNAMIC);
		setLayer(OverlayLayer.ABOVE_WIDGETS);
		setMovable(true);
		setSnappable(true);
		panelComponent.setPreferredSize(new Dimension(panelWidth, 0));
		panelComponent.setBackgroundColor(PLATE);
		panelComponent.setBorder(new Rectangle(6, 4, 6, 4));
		panelComponent.setGap(new Point(0, 2));
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		anchorUnderItems();
		if (!plugin.store.isShopOpen() || !plugin.grants.storeToolsEnabled())
		{
			return null;
		}

		addRows();

		builtRows = panelComponent.getChildren().size();
		return super.render(graphics);
	}

	abstract void addRows();

	private void anchorUnderItems()
	{
		if (anchored)
		{
			return;
		}
		Point p = plugin.store.shopItemsBottomLeft();
		if (p == null)
		{
			return;
		}
		if (getPreferredLocation() == null)
		{
			setPreferredLocation(new Point(p.x - panelWidth, p.y + below));
		}
		anchored = true;
	}

	private boolean anchored;

	void resetAnchorForVisit()
	{
		anchored = false;
	}

	private int builtRows;

	int builtRowCountForTest()
	{
		return builtRows;
	}
}
