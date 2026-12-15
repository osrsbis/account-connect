package com.osrsbestinslot.export;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.util.Arrays;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.ui.overlay.OverlayPanel;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.components.LineComponent;
import net.runelite.client.ui.overlay.components.TitleComponent;

final class AccountCaptureOverlay extends OverlayPanel
{
	static final String[] ROWS = {"Bank", "Looting bag", "Collection log", "House storage", "Seed vault",
		"Equipment", "Inventory", "Quests", "Diaries"};
	static final String[] PARTS = {"bank", "looting_bag", "collection_log", "house_storage", "seed_vault",
		"equipment", "inventory", "quests", "diaries"};
	static final String[] PROMPTS = {"Open your bank.", "Check your looting bag.", "Open your collection log.",
		"Enter your house.", "Open the seed vault."};
	static final String SAVED = "Saved", SENT = "Sent", MISSING = "Missing", NOT_NEEDED = "Not needed", NO_HOUSE = "No house";

	private final AccountConnectPlugin plugin;
	private int statesTick = Integer.MIN_VALUE;
	private String[] states;

	AccountCaptureOverlay(AccountConnectPlugin plugin)
	{
		super(plugin);
		this.plugin = plugin;
		setPosition(OverlayPosition.TOP_LEFT);
		panelComponent.setPreferredSize(new Dimension(170, 0));
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		Client client = plugin.client;
		if (client == null || client.getGameState() != GameState.LOGGED_IN || !plugin.grants.accountCaptureEnabled())
		{
			return null;
		}
		String[] shown = shown(rows());
		panelComponent.getChildren().add(TitleComponent.builder().text("Account capture").build());
		for (int i = 0; i < ROWS.length; i++)
		{
			panelComponent.getChildren().add(LineComponent.builder().left(ROWS[i]).right(shown[i])
				.rightColor(SAVED.equals(shown[i]) ? Color.GREEN : SENT.equals(shown[i]) ? Color.WHITE
					: MISSING.equals(shown[i]) ? Color.ORANGE : Color.LIGHT_GRAY)
				.build());
		}
		String prompt = prompt(shown);
		if (prompt != null) panelComponent.getChildren().add(LineComponent.builder().left(prompt).leftColor(Color.YELLOW).build());
		panelComponent.getChildren().add(LineComponent.builder().left(footer()).build());
		return super.render(graphics);
	}

	String[] rows()
	{
		int tick = plugin.client.getTickCount();
		String[] s = states;
		if (s == null || statesTick != tick)
		{
			states = s = states();
			statesTick = tick;
		}
		return s;
	}

	String[] shown(String[] states)
	{
		String[] out = states.clone();
		for (int i = 0; i < out.length; i++) if (plugin.grants.saved(PARTS[i])) out[i] = SAVED;
		return out;
	}

	static String prompt(String[] states)
	{
		int i = Arrays.asList(states).indexOf(MISSING);
		return i < 0 || i >= PROMPTS.length ? null : PROMPTS[i];
	}

	String[] states()
	{
		Client client = plugin.client;
		SnapshotBuilder snapshots = plugin.snapshots;
		ItemContainer liveBank = client.getItemContainer(InventoryID.BANK);
		Item[] bank = liveBank != null ? liveBank.getItems() : snapshots.lastBankItems;
		ItemContainer inv = client.getItemContainer(InventoryID.INV);
		boolean bagHeld = bank == null || holdsLootingBag(bank) || inv != null && holdsLootingBag(inv.getItems());
		AccountProgressCapture collection = plugin.activeCollection();
		String login = plugin.loginSettled() ? SENT : MISSING;
		return new String[]{
			bank != null ? SENT : MISSING,
			readThisLogin(InventoryID.LOOTING_BAG) ? SENT : bagHeld ? MISSING : NOT_NEEDED,
			collection != null && collection.verifiedCollection(client) != null ? SENT : MISSING,
			readThisLogin(InventoryID.POH_COSTUMES) ? SENT
				: plugin.loginSettled() && client.getVarbitValue(VarbitID.POH_HOUSE_LOCATION) == 0 ? NO_HOUSE
				: plugin.house.noCostumeStorage() ? NOT_NEEDED : MISSING,
			readThisLogin(InventoryID.SEED_VAULT) ? SENT : MISSING,
			login, login, login, login};
	}

	private boolean readThisLogin(int containerId)
	{
		return plugin.client.getItemContainer(containerId) != null && plugin.snapshots.observedAtSeconds(containerId) != null;
	}

	private static boolean holdsLootingBag(Item[] items)
	{
		return items != null && Arrays.stream(items).anyMatch(i -> i != null
			&& (i.getId() == ItemID.LOOTING_BAG || i.getId() == ItemID.LOOTING_BAG_OPEN));
	}

	String footer()
	{
		SnapshotUploader u = plugin.uploader;
		if (u.snapshotsInFlight.get() > 0) return "Uploading...";
		if (u.snapshotRetryPending) return "Upload failed. It will retry.";
		return u.lastUploadedHash != null && u.lastUploadedHash.equals(u.lastBuiltHash) ? "Upload complete." : "Uploading...";
	}
}
