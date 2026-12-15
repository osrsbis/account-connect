package com.osrsbestinslot.export;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.Player;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.util.ImageUtil;
import net.runelite.client.util.Text;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.Request;
import okhttp3.RequestBody;

@Slf4j
@RequiredArgsConstructor
final class TradeCapture
{
	private final AccountConnectPlugin plugin;

	private static final int TRADE_OFFER_CONTAINER_ID = net.runelite.api.gameval.InventoryID.TRADEOFFER;
	static final int TRADE_CONFIRM_GROUP_ID = InterfaceID.TRADECONFIRM;
	static final int TRADE_MAIN_GROUP_ID = InterfaceID.TRADEMAIN;
	private static final int TRADE_TITLE_COMPONENT = InterfaceID.Trademain.TITLE;
	private static final int TRADE_MAIN_OTHER_OFFER = InterfaceID.Trademain.OTHER_OFFER;
	private static final int TRADE_CONFIRM_RECEIVE_COMPONENT = InterfaceID.Tradeconfirm.YOU_WILL_RECEIVE;
	static final String TRADE_ACCEPTED_MESSAGE = "Accepted trade.";
	private static final String TRADE_DECLINED_MESSAGE = "Other player declined trade.";
	static final MediaType PNG = MediaType.parse("image/png");
	static final int MAX_SCREENSHOT_UPLOAD_BYTES = 5 * 1024 * 1024;

	volatile boolean tradeActive;
	volatile boolean tradeArmed;
	volatile boolean tradeMainOpen;

	final AtomicReference<BufferedImage> pendingTradeFrame = new AtomicReference<>();
	volatile List<Map<String, Object>> pendingTradeGiven;
	volatile String pendingCounterparty;
	volatile Integer pendingCounterpartyCombatLevel;
	volatile List<Map<String, Object>> pendingTradeReceived;
	volatile String pendingReceivedText;

	void handleTradeContainerChanged(int containerId)
	{
		if (tradeScreenshotsDisabled())
		{
			return;
		}
		if (containerId == TRADE_OFFER_CONTAINER_ID)
		{
			tradeActive = true;
		}
	}

	void captureOtherOfferWhileMainOpen()
	{
		if (plugin.client == null)
		{
			return;
		}
		Widget grid = plugin.client.getWidget(TRADE_MAIN_OTHER_OFFER);
		if (grid != null)
		{
			List<Map<String, Object>> other = new ArrayList<>();
			collectReceivedItems(grid, other);
			pendingTradeReceived = other;
		}
		if (!plugin.grants.captureEnabled())
		{
			pendingCounterparty = null;
			pendingCounterpartyCombatLevel = null;
			return;
		}
		String cp = counterpartyName();
		if (cp != null && !cp.isEmpty())
		{
			if (pendingCounterparty == null || !cp.equalsIgnoreCase(pendingCounterparty))
			{
				pendingCounterpartyCombatLevel = null;
			}
			pendingCounterparty = cp;
			Integer observedCombat = visibleCounterpartyCombatLevel(cp);
			if (observedCombat != null)
			{
				pendingCounterpartyCombatLevel = observedCombat;
			}
		}
	}

	void mainLoaded()
	{
		clearOtherSide();
		tradeMainOpen = true;
		captureOtherOfferWhileMainOpen();
	}

	void confirmLoaded()
	{
		tradeMainOpen = false;
		pendingTradeGiven = readOwnOffer();
		if (!plugin.grants.captureEnabled())
		{
			pendingCounterparty = null;
			pendingCounterpartyCombatLevel = null;
		}
		else if (pendingCounterparty == null || pendingCounterparty.isEmpty())
		{
			pendingCounterparty = counterpartyName();
			pendingCounterpartyCombatLevel = visibleCounterpartyCombatLevel(pendingCounterparty);
		}
		if (pendingTradeReceived == null || pendingTradeReceived.isEmpty())
		{
			pendingTradeReceived = readReceivedOffer();
		}
		if (plugin.grants.captureEnabled() && (pendingTradeReceived == null || pendingTradeReceived.isEmpty())
			&& (pendingReceivedText == null || pendingReceivedText.isEmpty()))
		{
			pendingReceivedText = readReceivedText();
		}
	}

	private void clearOtherSide()
	{
		pendingCounterparty = null;
		pendingCounterpartyCombatLevel = null;
		pendingTradeReceived = null;
		pendingReceivedText = null;
	}

	List<Map<String, Object>> readOwnOffer()
	{
		ItemContainer c = plugin.client.getItemContainer(TRADE_OFFER_CONTAINER_ID);
		List<Map<String, Object>> items = new ArrayList<>();
		if (c != null)
		{
			for (Item it : c.getItems())
			{
				if (it != null && it.getId() >= 0 && it.getQuantity() > 0)
				{
					Map<String, Object> m = Fields.of("id", it.getId(), "qty", it.getQuantity());
					items.add(m);
				}
			}
		}
		return items;
	}

	List<Map<String, Object>> readReceivedOffer()
	{
		List<Map<String, Object>> items = new ArrayList<>();
		if (plugin.client == null)
		{
			return items;
		}
		collectReceivedItems(plugin.client.getWidget(TRADE_CONFIRM_RECEIVE_COMPONENT), items);
		return items;
	}

	private void collectReceivedItems(Widget w, List<Map<String, Object>> out)
	{
		if (w == null)
		{
			return;
		}
		addReceivedItem(w, out);
		for (Widget k : kids(w))
		{
			addReceivedItem(k, out);
		}
	}

	private static Widget[] kids(Widget w)
	{
		Widget[] kids = w.getChildren();
		if (kids == null || kids.length == 0)
		{
			kids = w.getDynamicChildren();
		}
		return kids == null ? new Widget[0] : kids;
	}

	private void addReceivedItem(Widget w, List<Map<String, Object>> out)
	{
		if (w == null)
		{
			return;
		}
		int id = w.getItemId();
		int qty = w.getItemQuantity();
		if (id > 0 && qty > 0)
		{
			out.add(plugin.snapshots.itemMap(id, qty));
		}
	}

	String counterpartyName()
	{
		Widget w = plugin.client.getWidget(TRADE_TITLE_COMPONENT);
		if (w == null)
		{
			return null;
		}
		String t = Text.removeTags(w.getText() == null ? "" : w.getText()).trim();
		int idx = t.toLowerCase(Locale.ROOT).indexOf("with");
		if (idx >= 0)
		{
			String name = t.substring(idx + 4).replaceFirst("^[:\\s]+", "").trim();
			return name.isEmpty() ? null : name;
		}
		return t.isEmpty() ? null : t;
	}

	String readReceivedText()
	{
		if (plugin.client == null)
		{
			return null;
		}
		Widget w = plugin.client.getWidget(TRADE_CONFIRM_RECEIVE_COMPONENT);
		if (w == null)
		{
			return null;
		}
		StringBuilder sb = new StringBuilder();
		appendReceivedText(w, sb);
		for (Widget k : kids(w))
		{
			appendReceivedText(k, sb);
		}
		String raw = sb.toString().trim();
		return Text.removeTags(raw).trim().isEmpty() ? null : raw;
	}

	private void appendReceivedText(Widget w, StringBuilder sb)
	{
		if (w == null)
		{
			return;
		}
		String t = w.getText();
		if (t != null && !t.isEmpty())
		{
			if (sb.length() > 0)
			{
				sb.append('\n');
			}
			sb.append(t);
		}
	}

	private static String normalizeRsnForMatch(String rsn)
	{
		if (rsn == null)
		{
			return "";
		}
		return Text.removeTags(rsn)
			.replace('\u00A0', ' ')
			.replace('_', ' ')
			.trim()
			.replaceAll(" +", " ")
			.toLowerCase(Locale.ROOT);
	}

	Integer visibleCounterpartyCombatLevel(String rsn)
	{
		String wanted = normalizeRsnForMatch(rsn);
		if (!plugin.grants.captureEnabled() || plugin.client == null || wanted.isEmpty())
		{
			return null;
		}
		List<Player> players = plugin.client.getPlayers();
		if (players == null)
		{
			return null;
		}
		Integer found = null;
		int matches = 0;
		for (Player p : players)
		{
			if (p == null || p == plugin.client.getLocalPlayer() || p.getName() == null)
			{
				continue;
			}
			String name = normalizeRsnForMatch(p.getName());
			if (!wanted.equals(name))
			{
				continue;
			}
			matches++;
			int level = p.getCombatLevel();
			if (level > 0)
			{
				found = level;
			}
		}
		return matches == 1 ? found : null;
	}

	void handleTradeWidgetLoaded(int groupId)
	{
		if (tradeScreenshotsDisabled())
		{
			return;
		}
		if (groupId == TRADE_MAIN_GROUP_ID)
		{
			tradeActive = true;
		}
		if (groupId == TRADE_CONFIRM_GROUP_ID && tradeActive)
		{
			tradeArmed = true;
			plugin.drawManager.requestNextFrameListener(image ->
			{
				if (plugin.grants.screenshotsEnabled())
				{
					pendingTradeFrame.set(ImageUtil.bufferedImageFromImage(image));
				}
			});
		}
	}

	void handleTradeWidgetClosed(int groupId)
	{
		if (tradeScreenshotsDisabled())
		{
			return;
		}
		if (tradeArmed && (groupId == TRADE_CONFIRM_GROUP_ID || groupId == TRADE_MAIN_GROUP_ID))
		{
			resetTradeState();
		}
	}

	void emitTradeEvent()
	{
		List<Map<String, Object>> given = pendingTradeGiven;
		String counterparty = pendingCounterparty;
		Integer counterpartyCombatLevel = pendingCounterpartyCombatLevel;
		List<Map<String, Object>> received = pendingTradeReceived;
		String receivedText = pendingReceivedText;
		pendingTradeGiven = null;
		pendingCounterparty = null;
		pendingCounterpartyCombatLevel = null;
		pendingTradeReceived = null;
		pendingReceivedText = null;
		if (given == null)
		{
			return;
		}
		Map<String, Object> fields = new LinkedHashMap<>();
		fields.put("given", given);
		if (counterparty != null)
		{
			fields.put("counterparty", counterparty);
		}
		if (counterpartyCombatLevel != null)
		{
			fields.put("counterparty_combat_level", counterpartyCombatLevel);
		}
		plugin.putWorldContext(fields);
		fields.put("received", received == null ? new ArrayList<>() : received);
		if (receivedText != null && !receivedText.isEmpty())
		{
			fields.put("received_text", receivedText);
		}
		plugin.wilderness.attachSurroundingSnapshot(fields, "surrounding_at_trade");
		plugin.events.emitEvent("trade", fields);
	}

	void handleTradeChat(String message)
	{
		if (tradeScreenshotsDisabled())
		{
			return;
		}
		String text = Text.removeTags(message == null ? "" : message).trim();
		if (TRADE_ACCEPTED_MESSAGE.equalsIgnoreCase(text))
		{
			BufferedImage frame = pendingTradeFrame.getAndSet(null);
			resetTradeState();
			if (frame != null)
			{
				submitTradeScreenshotUpload(frame, "confirm");
			}
			String completedToken = plugin.currentLinkToken();
			if (completedToken.matches("^[a-f0-9]{32}$"))
			{
				plugin.drawManager.requestNextFrameListener(image ->
				{
					if (plugin.grants.screenshotsEnabled())
					{
						submitTradeScreenshotUpload(ImageUtil.bufferedImageFromImage(image), "completed");
					}
				});
			}
		}
		else if (TRADE_DECLINED_MESSAGE.equalsIgnoreCase(text))
		{
			resetTradeState();
		}
	}

	private boolean tradeScreenshotsDisabled()
	{
		if (plugin.grants.screenshotsEnabled())
		{
			return false;
		}
		if (tradeActive || tradeArmed || pendingTradeFrame.get() != null)
		{
			resetTradeState();
		}
		return true;
	}

	void resetTradeState()
	{
		tradeActive = false;
		tradeArmed = false;
		tradeMainOpen = false;
		pendingTradeFrame.set(null);
		pendingTradeGiven = null;
		clearOtherSide();
	}

	private void submitTradeScreenshotUpload(BufferedImage frame, String phase)
	{
		if (!plugin.uploadAllowed())
		{
			return;
		}
		String token = plugin.validLinkToken();
		if (token == null) return;
		final String captureAccount = plugin.activeHash;
		plugin.executor.submit(() ->
		{
			byte[] bytes = AccountConnectPlugin.encodePng(frame);
			if (bytes == null || bytes.length == 0)
			{
				return;
			}
			if (bytes.length > MAX_SCREENSHOT_UPLOAD_BYTES)
			{
				log.debug("OSRS BiS trade screenshot dropped: {} bytes exceeds {} byte cap",
					bytes.length, MAX_SCREENSHOT_UPLOAD_BYTES);
				return;
			}
			uploadTradeScreenshot(token, bytes, phase, captureAccount);
		});
	}

	void uploadTradeScreenshot(String token, byte[] pngBytes, String phase, String captureAccount)
	{
		if (!plugin.grants.captureAccountMatches(captureAccount) || !plugin.grants.screenshotsEnabled() || !plugin.uploadAllowed() || !token.equals(plugin.currentLinkToken()))
		{
			return;
		}
		long capturedAt = System.currentTimeMillis() / 1000L;
		RequestBody body = screenshotForm(token, captureAccount, "trade", "phase", phase, capturedAt)
			.addFormDataPart("file", "trade-" + phase + "-" + capturedAt + ".png", RequestBody.create(PNG, pngBytes))
			.build();
		Request request = new Request.Builder().url(plugin.apiBase() + "/screenshot-ingest").post(body).build();
		plugin.okHttpClient.newCall(request).enqueue(EventQueue.answered(
			e -> log.debug("OSRS BiS trade screenshot upload failed", e),
			response ->
			{
				if (response.isSuccessful())
				{
					plugin.events.healthLastMediaUploadMs.set(System.currentTimeMillis());
				}
				log.debug("OSRS BiS trade screenshot upload response: {}", response.code());
			}));
	}

	static MultipartBody.Builder screenshotForm(String token, String account, String kind, String name, String value,
		long capturedAt)
	{
		return new MultipartBody.Builder()
			.setType(MultipartBody.FORM)
			.addFormDataPart("token", token)
			.addFormDataPart("account_hash", account == null ? "" : account)
			.addFormDataPart("kind", kind)
			.addFormDataPart(name, value)
			.addFormDataPart("captured_at", Long.toString(capturedAt));
	}
}
