package com.osrsbestinslot.export;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Map;
import org.junit.Test;

public class StoreMultiQtyGpTest
{
	private static Map<String, Object> buildStoreTxFields(String type, int item, int qty, long coinsBefore, long coinsAfter,
		boolean ambiguous)
	{
		return buildStoreTxFields(type, item, qty, coinsBefore, coinsAfter, ambiguous, false);
	}

	private static Map<String, Object> buildStoreTxFields(String type, int item, int qty, long coinsBefore, long coinsAfter,
		boolean ambiguous, boolean qtyMerged)
	{
		return StoreTools.buildStoreTxFields(type, item, qty, coinsBefore, coinsAfter, ambiguous, qtyMerged);
	}

	private static Map<String, Object> buildStoreTxFields(String type, int item, int qty, long coinsBefore, long coinsAfter,
		boolean ambiguous, boolean qtyMerged, long executedQty)
	{
		return StoreTools.buildStoreTxFields(type, item, qty, coinsBefore, coinsAfter, ambiguous, qtyMerged, executedQty);
	}

	private static StoreTools.StorePending mergeStorePending(StoreTools.StorePending prev, String type, int item, int qty,
		long coinsBefore, int tick)
	{
		return StoreTools.mergeStorePending(prev, type, item, qty, coinsBefore, StoreTools.UNKNOWN_ITEM_COUNT, tick);
	}

	private static StoreTools.StorePending mergeStorePending(StoreTools.StorePending prev, String type, int item, int qty,
		long coinsBefore, long itemBefore, int tick)
	{
		return StoreTools.mergeStorePending(prev, type, item, qty, coinsBefore, itemBefore, tick);
	}

	private static StoreTools.StorePending storePending(String type, int item, int qty, long coinsBefore, int tick,
		boolean ambiguous)
	{
		return new StoreTools.StorePending(type, item, qty, coinsBefore, StoreTools.UNKNOWN_ITEM_COUNT, tick, ambiguous, false);
	}

	private static StoreTools.StorePending storePending(String type, int item, int qty, long coinsBefore, long itemBefore,
		int tick, boolean ambiguous, boolean qtyMerged)
	{
		return new StoreTools.StorePending(type, item, qty, coinsBefore, itemBefore, tick, ambiguous, qtyMerged);
	}

	private static final int TICK = 4242;
	private static final int COAL = 453;
	private static final int ORE = 440;

	@Test
	public void sameTickRepeatBuyOnOneItemNowCarriesExactGpInsteadOfDroppingIt()
	{
		StoreTools.StorePending first =
			mergeStorePending(null, "store_buy", COAL, 10, 1_000_000L, TICK);
		StoreTools.StorePending merged =
			mergeStorePending(first, "store_buy", COAL, 10, 999_000L, TICK);

		assertFalse("a same-item same-tick repeat is NOT ambiguous — one delta covers both",
			merged.ambiguous);
		assertEquals("quantities must sum", 20, merged.qty);
		assertEquals("coinsBefore must stay the ORIGINAL pre-transaction reading",
			1_000_000L, merged.coinsBefore);

		Map<String, Object> fields = buildStoreTxFields(
			merged.type, merged.item, merged.qty, merged.coinsBefore, 998_000L, merged.ambiguous, merged.qtyMerged);

		assertEquals("the exact transacted gold must be present", 2_000L, fields.get("gp_total"));
		assertEquals(20, fields.get("qty"));
		assertNull("merged qty is click intent, so no unit price may be derived from it",
			fields.get("unit_price_gp"));
	}

	@Test
	public void beforeTheFixThisExactCaseEmittedNoGold()
	{
		Map<String, Object> fields = buildStoreTxFields(
			"store_buy", COAL, 20, 1_000_000L, 998_000L, true);

		assertNull("this is the production defect: 37.1% of multi-qty buys looked like this",
			fields.get("gp_total"));
		assertEquals("only item and qty survived", 2, fields.size());
	}

	@Test
	public void mergedQuantityNeverProducesAHalfPriceUnitCost()
	{
		StoreTools.StorePending first =
			mergeStorePending(null, "store_buy", COAL, 10, 1_000_000L, TICK);
		StoreTools.StorePending merged =
			mergeStorePending(first, "store_buy", COAL, 10, 999_000L, TICK);

		assertTrue("a merged pending must be marked as such", merged.qtyMerged);

		Map<String, Object> fields = buildStoreTxFields(
			merged.type, merged.item, merged.qty, merged.coinsBefore, 999_000L, merged.ambiguous, merged.qtyMerged);

		assertEquals("the coin delta is ground truth and stays exact", 1_000L, fields.get("gp_total"));
		assertNull("unit_price_gp MUST be omitted — 1000/20 = 50 would be half the real 100 gp price",
			fields.get("unit_price_gp"));
	}

	@Test
	public void unmergedMultiQuantityCarriesAUnitPriceOnlyWhenTheExecutedQuantityMatchesTheClick()
	{
		StoreTools.StorePending p =
			mergeStorePending(null, "store_buy", COAL, 20, 1_000_000L, 0L, TICK);
		assertFalse("a single click is not merged", p.qtyMerged);

		Map<String, Object> confirmed = buildStoreTxFields(
			p.type, p.item, p.qty, p.coinsBefore, 998_000L, p.ambiguous, p.qtyMerged, 20L);
		assertEquals(2_000L, confirmed.get("gp_total"));
		assertEquals("a MEASURED denominator yields a unit price", 100L, confirmed.get("unit_price_gp"));

		Map<String, Object> partial = buildStoreTxFields(
			p.type, p.item, p.qty, p.coinsBefore, 999_500L, p.ambiguous, p.qtyMerged, 5L);
		assertEquals("the coin delta is still exact", 500L, partial.get("gp_total"));
		assertEquals(Boolean.TRUE, partial.get("qty_partial"));
		assertEquals(5L, partial.get("qty_executed"));
		assertNull("25 gp/item would be 4x low against the real 100", partial.get("unit_price_gp"));
	}

	@Test
	public void theFieldObservedPartialFillsAreLabelledRatherThanPriced()
	{
		Map<String, Object> buy = buildStoreTxFields(
			"store_buy", 22660, 50, 26_207_203L, 26_203_278L, false, false, 5L);
		assertEquals(3_925L, buy.get("gp_total"));
		assertEquals(Boolean.TRUE, buy.get("qty_partial"));
		assertEquals(5L, buy.get("qty_executed"));
		assertNull("78 gp/item against a true ~785", buy.get("unit_price_gp"));

		Map<String, Object> sell = buildStoreTxFields(
			"store_sell", 22660, 50, 26_201_103L, 26_203_278L, false, false, 27L);
		assertEquals(2_175L, sell.get("gp_total"));
		assertEquals(Boolean.TRUE, sell.get("qty_partial"));
		assertEquals(27L, sell.get("qty_executed"));
		assertNull("43 gp/item against a true ~80", sell.get("unit_price_gp"));
	}

	@Test
	public void aMergedRowPublishesTheMeasuredQuantityAlongsideItsUpperBound()
	{
		StoreTools.StorePending first =
			mergeStorePending(null, "store_buy", COAL, 10, 1_000_000L, 0L, TICK);
		StoreTools.StorePending merged =
			mergeStorePending(first, "store_buy", COAL, 10, 999_000L, 0L, TICK + 1);

		Map<String, Object> fields = buildStoreTxFields(
			merged.type, merged.item, merged.qty, merged.coinsBefore, 998_500L,
			merged.ambiguous, merged.qtyMerged, 15L);

		assertEquals(Boolean.TRUE, fields.get("qty_merged"));
		assertEquals("the click-intent upper bound", 20, fields.get("qty"));
		assertEquals("what actually moved", 15L, fields.get("qty_executed"));
		assertNull("still never a derived price on a merged row", fields.get("unit_price_gp"));
	}

	@Test
	public void anImpossibleItemDeltaIsTreatedAsUnmeasuredRatherThanAsAQuantity()
	{
		StoreTools.StorePending buy = storePending(
			"store_buy", COAL, 10, 1_000_000L, 40L, TICK, false, false);
		assertEquals("a buy whose item count FELL measures nothing",
			StoreTools.UNKNOWN_ITEM_COUNT, StoreTools.executedQty(buy, 30L));

		StoreTools.StorePending sell = storePending(
			"store_sell", COAL, 10, 1_000_000L, 30L, TICK, false, false);
		assertEquals("a sell whose item count ROSE measures nothing",
			StoreTools.UNKNOWN_ITEM_COUNT, StoreTools.executedQty(sell, 40L));

		StoreTools.StorePending noBase = storePending(
			"store_buy", COAL, 10, 1_000_000L, TICK, false);
		assertEquals("no baseline, no measurement",
			StoreTools.UNKNOWN_ITEM_COUNT, StoreTools.executedQty(noBase, 10L));
	}

	@Test
	public void aMergedRowIsLabelledSoConsumersTreatQtyAsAnUpperBound()
	{
		StoreTools.StorePending first =
			mergeStorePending(null, "store_buy", COAL, 10, 1_000_000L, TICK);
		StoreTools.StorePending merged =
			mergeStorePending(first, "store_buy", COAL, 10, 999_000L, TICK);

		Map<String, Object> fields = buildStoreTxFields(
			merged.type, merged.item, merged.qty, merged.coinsBefore, 998_000L, merged.ambiguous, merged.qtyMerged);

		assertEquals("coins that really moved", 2_000L, fields.get("gp_total"));
		assertEquals("the row must carry the merged marker", Boolean.TRUE, fields.get("qty_merged"));
		assertNull("and never a derived unit price", fields.get("unit_price_gp"));
	}

	@Test
	public void anUnmergedRowCarriesNoMergedMarker()
	{
		StoreTools.StorePending p =
			mergeStorePending(null, "store_buy", COAL, 20, 1_000_000L, 0L, TICK);
		Map<String, Object> fields = buildStoreTxFields(
			p.type, p.item, p.qty, p.coinsBefore, 998_000L, p.ambiguous, p.qtyMerged, 20L);

		assertNull("a single click needs no caveat", fields.get("qty_merged"));
		assertNull("nor a partial-fill caveat", fields.get("qty_partial"));
		assertEquals("and keeps its unit price", 100L, fields.get("unit_price_gp"));
	}

	@Test
	public void sameTickRepeatSellOnOneItemAlsoResolves()
	{
		StoreTools.StorePending first =
			mergeStorePending(null, "store_sell", COAL, 5, 500_000L, TICK);
		StoreTools.StorePending merged =
			mergeStorePending(first, "store_sell", COAL, 5, 500_100L, TICK);

		assertFalse(merged.ambiguous);
		assertEquals(10, merged.qty);

		Map<String, Object> fields = buildStoreTxFields(
			merged.type, merged.item, merged.qty, merged.coinsBefore, 500_800L, merged.ambiguous, merged.qtyMerged);
		assertEquals("sell proceeds must be captured", 800L, fields.get("gp_total"));
		assertNull("merged sell qty is intent too — no unit price", fields.get("unit_price_gp"));
	}

	@Test
	public void sameTickClicksOnDifferentItemsStayAmbiguousBecauseOneDeltaCannotBeSplit()
	{
		StoreTools.StorePending first =
			mergeStorePending(null, "store_buy", COAL, 10, 1_000_000L, TICK);
		StoreTools.StorePending merged =
			mergeStorePending(first, "store_buy", ORE, 10, 999_000L, TICK);

		assertTrue("two different items in one delta cannot be attributed", merged.ambiguous);

		Map<String, Object> fields = buildStoreTxFields(
			merged.type, merged.item, merged.qty, merged.coinsBefore, 990_000L, merged.ambiguous);
		assertNull("we must still refuse to emit a guessed number", fields.get("gp_total"));
	}

	@Test
	public void sameTickBuyThenSellStaysAmbiguous()
	{
		StoreTools.StorePending first =
			mergeStorePending(null, "store_buy", COAL, 10, 1_000_000L, TICK);
		StoreTools.StorePending merged =
			mergeStorePending(first, "store_sell", COAL, 10, 999_000L, TICK);

		assertTrue("opposite directions net against each other in one delta", merged.ambiguous);
	}

	@Test
	public void anAlreadyAmbiguousPendingStaysAmbiguousWhenAThirdClickLands()
	{
		StoreTools.StorePending a =
			mergeStorePending(null, "store_buy", COAL, 10, 1_000_000L, TICK);
		StoreTools.StorePending b =
			mergeStorePending(a, "store_buy", ORE, 10, 999_000L, TICK);
		StoreTools.StorePending c =
			mergeStorePending(b, "store_buy", COAL, 10, 998_000L, TICK);

		assertTrue("ambiguity must not be laundered away by a later same-item click", c.ambiguous);
	}

	@Test
	public void clicksMergeInsideTheResolutionWindowAndAreIndependentOutsideIt()
	{
		StoreTools.StorePending first =
			mergeStorePending(null, "store_buy", COAL, 10, 1_000_000L, TICK);

		StoreTools.StorePending inside = mergeStorePending(
			first, "store_buy", COAL, 10, 999_000L, TICK + StoreTools.STORE_PENDING_MAX_TICKS);
		assertTrue("still unresolved, so still one delta", inside.qtyMerged);
		assertEquals(20, inside.qty);
		assertEquals("the original pre-transaction reading", 1_000_000L, inside.coinsBefore);

		StoreTools.StorePending outside = mergeStorePending(
			first, "store_buy", COAL, 10, 999_000L,
			TICK + StoreTools.STORE_PENDING_MAX_TICKS + 1);
		assertFalse("past the window the resolver would drop it anyway", outside.qtyMerged);
		assertFalse(outside.ambiguous);
		assertEquals("its own transaction — quantities must NOT sum", 10, outside.qty);
		assertEquals("and it uses its OWN coinsBefore", 999_000L, outside.coinsBefore);
	}

	@Test
	public void colourTagHexDigitsAreNeverMistakenForAQuantity()
	{
		assertEquals(10, OffBookPendings.parseTrailingQty("Sell 10<col=ff9040>"));
		assertEquals("a tag containing digits, with no quantity at all", 1,
			OffBookPendings.parseTrailingQty("Sell<col=ff9040>"));
		assertEquals("leading tag too", 10,
			OffBookPendings.parseTrailingQty("<col=00ff00>Sell 10<col=ff9040>"));
	}

	@Test
	public void singleQuantityBuyIsUnchanged()
	{
		StoreTools.StorePending p =
			mergeStorePending(null, "store_buy", COAL, 1, 1_000_000L, TICK);
		assertFalse(p.ambiguous);

		Map<String, Object> fields = buildStoreTxFields(
			p.type, p.item, p.qty, p.coinsBefore, 999_900L, p.ambiguous);
		assertEquals(100L, fields.get("gp_total"));
		assertNull("no average unit price for a single item", fields.get("unit_price_gp"));
	}

	@Test
	public void wrongSignDeltaStillDegradesRatherThanEmittingNonsense()
	{
		Map<String, Object> fields = buildStoreTxFields(
			"store_buy", COAL, 20, 1_000_000L, 1_005_000L, false);
		assertNull(fields.get("gp_total"));
	}

	@Test
	public void sellQuantityIsParsedFromTheColourTaggedOptionTheClientActuallySends()
	{
		assertEquals("verbatim from the live client trace", 10,
			OffBookPendings.parseTrailingQty("Sell 10<col=ff9040>"));
		assertEquals(50, OffBookPendings.parseTrailingQty("Sell 50<col=ff9040>"));
		assertEquals(5, OffBookPendings.parseTrailingQty("Sell 5<col=ff9040>"));
		assertEquals(1, OffBookPendings.parseTrailingQty("Sell 1<col=ff9040>"));
		assertEquals(10, OffBookPendings.parseTrailingQty("Buy 10"));
		assertEquals(50, OffBookPendings.parseTrailingQty("Buy 50"));
		assertEquals("no trailing number still means one", 1,
			OffBookPendings.parseTrailingQty("Buy"));
		assertEquals("a tag with no number is still one", 1,
			OffBookPendings.parseTrailingQty("Sell<col=ff9040>"));
	}

	@Test
	public void adjacentTickRepeatBuyMergesInsteadOfPairingOneQtyWithTwoClicksOfGold()
	{
		StoreTools.StorePending first =
			mergeStorePending(null, "store_buy", COAL, 10, 1_000_000L, TICK);
		StoreTools.StorePending merged =
			mergeStorePending(first, "store_buy", COAL, 10, 999_000L, TICK + 1);

		assertTrue("an unresolved pending one tick back must still merge", merged.qtyMerged);
		assertEquals("quantities sum", 20, merged.qty);
		assertEquals("the ORIGINAL pre-transaction coin reading survives",
			1_000_000L, merged.coinsBefore);

		Map<String, Object> fields = buildStoreTxFields(
			merged.type, merged.item, merged.qty, merged.coinsBefore, 998_000L,
			merged.ambiguous, merged.qtyMerged);
		assertEquals("both clicks' gold", 2_000L, fields.get("gp_total"));
		assertNull("a merged qty may never produce a unit price", fields.get("unit_price_gp"));
	}

	@Test
	public void theFieldObservedAdjacentTickBuyNoLongerFabricatesAUnitPrice()
	{
		StoreTools.StorePending first =
			mergeStorePending(null, "store_buy", 22660, 10, 26_233_393L, TICK);
		StoreTools.StorePending merged =
			mergeStorePending(first, "store_buy", 22660, 10, 26_227_000L, TICK + 1);

		Map<String, Object> fields = buildStoreTxFields(
			merged.type, merged.item, merged.qty, merged.coinsBefore, 26_222_068L,
			merged.ambiguous, merged.qtyMerged);

		assertEquals("the measured coin delta, unchanged", 11_325L, fields.get("gp_total"));
		assertEquals(Boolean.TRUE, fields.get("qty_merged"));
		assertNull("1132 gp/item was the fabrication this test exists to prevent",
			fields.get("unit_price_gp"));
	}

	@Test
	public void aPendingOlderThanTheMergeWindowDoesNotMerge()
	{
		StoreTools.StorePending first =
			mergeStorePending(null, "store_buy", COAL, 10, 1_000_000L, TICK);
		StoreTools.StorePending second = mergeStorePending(
			first, "store_buy", COAL, 10, 999_000L, TICK + StoreTools.STORE_PENDING_MAX_TICKS + 1);

		assertFalse("too far apart to share one delta", second.qtyMerged);
		assertEquals("qty is this click's alone", 10, second.qty);
		assertEquals("and it uses its OWN coinsBefore", 999_000L, second.coinsBefore);
	}
}
