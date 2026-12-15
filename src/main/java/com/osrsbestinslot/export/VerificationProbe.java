package com.osrsbestinslot.export;

import java.util.*;
import java.util.regex.Pattern;
import net.runelite.api.Experience;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntUnaryOperator;
import lombok.AllArgsConstructor;

final class VerificationProbe
{
	static final long MIN_GAP_MS = 20_000L;
	static final int MAX_SAMPLES_PER_HOUR = 12;
	static final int MAX_EVENTS_PER_HOUR = 48;
	static final int MAX_FRAMES_PER_HOUR = 6;
	static final int MAX_EVENT_FRAMES_PER_HOUR = 24;
	static final int RANDOM_ONE_IN = 500;
	static final int RESULTS_PER_ROW = 32;
	static final long HOUR_MS = 3_600_000L;

	static final int ZERO_YIELD_ONE_IN = 10;
	private int zeroYieldLogin = Integer.MIN_VALUE;
	private int zeroYieldSamples;

	static final Set<String> OCCASIONS = new HashSet<>(Arrays.asList(
		"kill_count", "activity_counter", "minigame", "level_up", "slayer_task", "progress", "loot", "death",
		"login", "pet", "attempt_end", "kill_context", "verification_ready"));

	private final IntUnaryOperator random;
	private final ArrayDeque<Long> samples = new ArrayDeque<>();
	private final ArrayDeque<Long> frames = new ArrayDeque<>();
	private final ArrayDeque<Long> events = new ArrayDeque<>();
	private final ArrayDeque<Long> eventFrames = new ArrayDeque<>();
	private final ArrayDeque<Long> fullWindows = new ArrayDeque<>();
	private boolean eventBudgetReported;
	private long lastSampleMs = Long.MIN_VALUE / 2;
	private String pendingTrigger;
	private String pendingKey;
	private Integer pendingValue;

	VerificationProbe(IntUnaryOperator random)
	{
		this.random = random;
	}

	VerificationProbe()
	{
		this(n -> ThreadLocalRandom.current().nextInt(n));
	}

	synchronized void reset()
	{
		eventBudgetReported = false;
		pendingTrigger = null;
		pendingKey = null;
		pendingValue = null;
	}

	synchronized void occasion(String type, Map<String, Object> fields)
	{
		if (type == null || !OCCASIONS.contains(type) || pendingTrigger != null) return;
		pendingTrigger = type;
		Object key = fields == null ? null : fields.get("activity_counter".equals(type) ? "key" : "source");
		pendingKey = key instanceof String ? safeKey((String) key) : null;
		Object value = fields == null ? null : fields.get("activity_counter".equals(type) ? "to" : "count");
		pendingValue = value instanceof Number ? ((Number) value).intValue() : null;
	}

	synchronized Sample due(long nowMs)
	{
		prune(samples, nowMs);
		boolean occasion = pendingTrigger != null;
		if (!occasion && random.applyAsInt(RANDOM_ONE_IN) != 0) return null;
		if (nowMs - lastSampleMs < MIN_GAP_MS || samples.size() >= MAX_SAMPLES_PER_HOUR) return null;
		Sample s = occasion ? new Sample(pendingTrigger, pendingKey, pendingValue) : new Sample("random", null, null);
		reset();
		lastSampleMs = nowMs;
		samples.addLast(nowMs);
		return s;
	}

	synchronized boolean zeroYieldDue(int loginTick)
	{
		if (loginTick != zeroYieldLogin)
		{
			zeroYieldLogin = loginTick;
			zeroYieldSamples = 0;
		}
		return zeroYieldSamples++ % ZERO_YIELD_ONE_IN == 0;
	}

	synchronized boolean takeEvent(long nowMs)
	{
		if (!take(events, MAX_EVENTS_PER_HOUR, nowMs)) return false;
		lastSampleMs = nowMs;
		eventBudgetReported = false;
		return true;
	}

	synchronized boolean reportEventBudget()
	{
		if (eventBudgetReported) return false;
		eventBudgetReported = true;
		return true;
	}

	synchronized boolean frameRoom(boolean event, long nowMs)
	{
		return event ? prune(eventFrames, nowMs) < MAX_EVENT_FRAMES_PER_HOUR : prune(frames, nowMs) < MAX_FRAMES_PER_HOUR;
	}

	synchronized boolean eventRoom(long nowMs)
	{
		return prune(events, nowMs) < MAX_EVENTS_PER_HOUR && frameRoom(true, nowMs);
	}

	synchronized boolean takeFrame(boolean event, long nowMs)
	{
		return event ? take(eventFrames, MAX_EVENT_FRAMES_PER_HOUR, nowMs) : take(frames, MAX_FRAMES_PER_HOUR, nowMs);
	}

	synchronized boolean fullWindowRoom(long nowMs)
	{
		return prune(fullWindows, nowMs) < FullWindowFrame.MAX_PER_HOUR;
	}

	synchronized boolean takeFullWindow(long nowMs)
	{
		return take(fullWindows, FullWindowFrame.MAX_PER_HOUR, nowMs);
	}

	static int prune(ArrayDeque<Long> times, long nowMs)
	{
		while (!times.isEmpty() && nowMs - times.peekFirst() >= HOUR_MS) times.pollFirst();
		return times.size();
	}

	private static boolean take(ArrayDeque<Long> times, int max, long nowMs)
	{
		if (prune(times, nowMs) >= max) return false;
		times.addLast(nowMs);
		return true;
	}

	@AllArgsConstructor
	static final class Sample
	{
		final String trigger;
		final String key;
		final Integer value;
	}

	private static final Pattern SAFE_KEY = Pattern.compile("[a-z0-9_]{1,48}");
	private static final Pattern SAFE_STRING = Pattern.compile("[A-Za-z0-9_:.\\-]{0,48}");

	static String safeKey(String s)
	{
		if (s == null) return null;
		String k = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
		if (k.length() > 48) k = k.substring(0, 48);
		return k.isEmpty() ? null : k;
	}

	static Map<String, Object> result(String key, Map<String, Object> inputs, Object expected, Object observed)
	{
		Map<String, Object> r = new LinkedHashMap<>();
		r.put("key", key);
		if (inputs != null && !inputs.isEmpty()) r.put("inputs", inputs);
		r.put("expected", expected);
		r.put("observed", observed);
		r.put("match", expected == null || observed == null ? null : same(expected, observed));
		return r;
	}

	static Map<String, Object> observed(String key, Object observed)
	{
		return Fields.of("key", key, "observed", observed, "match", null);
	}

	private static boolean same(Object a, Object b)
	{
		if (a instanceof Number && b instanceof Number) return ((Number) a).longValue() == ((Number) b).longValue();
		return a.equals(b);
	}

	static String item(int id, int qty)
	{
		return id <= 0 || qty <= 0 ? "empty" : id + "x" + qty;
	}

	static List<Map<String, Object>> rows(String area, String check, List<Map<String, Object>> results, Map<String, Object> common)
	{
		List<Map<String, Object>> out = new ArrayList<>();
		int mismatches = 0;
		int unknown = 0;
		for (Map<String, Object> r : results)
		{
			Object m = r.get("match");
			if (Boolean.FALSE.equals(m)) mismatches++;
			else if (m == null) unknown++;
		}
		int parts = Math.max(1, (results.size() + RESULTS_PER_ROW - 1) / RESULTS_PER_ROW);
		for (int p = 0; p < parts; p++)
		{
			Map<String, Object> row = new LinkedHashMap<>(common);
			row.put("area", area);
			row.put("check", check);
			row.put("part", p + 1);
			row.put("parts", parts);
			row.put("total", results.size());
			row.put("mismatches", mismatches);
			row.put("unknown", unknown);
			row.put("results", new ArrayList<>(results.subList(p * RESULTS_PER_ROW, Math.min(results.size(), (p + 1) * RESULTS_PER_ROW))));
			out.add(row);
		}
		return out;
	}

	static List<Object> project(Object input)
	{
		List<Object> out = new ArrayList<>();
		if (!(input instanceof List)) return out;
		for (Object o : (List<?>) input)
		{
			if (!(o instanceof Map) || out.size() >= RESULTS_PER_ROW) continue;
			Map<?, ?> r = (Map<?, ?>) o;
			if (!(r.get("key") instanceof String) || !SAFE_KEY.matcher((String) r.get("key")).matches()) continue;
			Map<String, Object> p = new LinkedHashMap<>();
			p.put("key", r.get("key"));
			if (r.get("inputs") instanceof Map)
			{
				Map<String, Object> in = new LinkedHashMap<>();
				for (Map.Entry<?, ?> e : ((Map<?, ?>) r.get("inputs")).entrySet())
					if (e.getKey() instanceof String && SAFE_KEY.matcher((String) e.getKey()).matches() && scalar(e.getValue()))
						in.put((String) e.getKey(), e.getValue());
				if (!in.isEmpty()) p.put("inputs", in);
			}
			if (r.containsKey("expected") && (scalar(r.get("expected")) || textOperand(r, r.get("expected")))) p.put("expected", r.get("expected"));
			if (scalar(r.get("observed"))) p.put("observed", r.get("observed"));
			p.put("match", p.get("expected") == null || p.get("observed") == null ? null
				: same(p.get("expected"), p.get("observed")));
			out.add(p);
		}
		return out;
	}

	private static boolean textOperand(Map<?, ?> row, Object value)
	{
		Object inputs = row.get("inputs");
		return inputs instanceof Map && ("text".equals(((Map<?, ?>) inputs).get("reader"))
			|| "discovery_text".equals(((Map<?, ?>) inputs).get("reader")))
			&& value instanceof String && value.equals(EventVerification.clean((String) value));
	}

	private static boolean scalar(Object v)
	{
		return v == null || v instanceof Number || v instanceof Boolean
			|| v instanceof String && SAFE_STRING.matcher((String) v).matches();
	}

	static List<Map<String, Object>> skillLevels(Map<String, int[]> xpAndLevel)
	{
		List<Map<String, Object>> out = new ArrayList<>();
		for (Map.Entry<String, int[]> e : xpAndLevel.entrySet())
		{
			int xp = e.getValue()[0];
			int expected = Math.min(Experience.MAX_REAL_LEVEL, Experience.getLevelForXp(Math.max(0, xp)));
			out.add(result(safeKey(e.getKey()), Fields.of("xp", xp), expected, e.getValue()[1]));
		}
		return out;
	}

	static List<Map<String, Object>> derivedLevels(Map<String, Integer> real, int clientTotal, int clientCombat)
	{
		List<Map<String, Object>> out = new ArrayList<>();
		int sum = 0;
		for (int v : real.values()) sum += v;
		out.add(result("total_level", Fields.of("skills", real.size()), sum, clientTotal));
		Integer a = real.get("attack"), s = real.get("strength"), d = real.get("defence"), h = real.get("hitpoints"),
			m = real.get("magic"), r = real.get("ranged"), p = real.get("prayer");
		Integer combat = a == null || s == null || d == null || h == null || m == null || r == null || p == null ? null
			: Experience.getCombatLevel(a, s, d, h, m, r, p);
		out.add(result("combat_level", Fields.of("attack", a, "strength", s, "defence", d, "hitpoints", h, "magic", m,
			"ranged", r, "prayer", p), combat, clientCombat));
		return out;
	}

	static List<Map<String, Object>> serverVsClient(List<Object[]> reads)
	{
		List<Map<String, Object>> out = new ArrayList<>();
		for (Object[] r : reads) out.add(result((String) r[0], Fields.of("var", r[1], "id", r[2]), r[3], r[4]));
		return out;
	}

	static final int BLANK_OBJECT = 6512;

	static List<Map<String, Object>> slots(Map<Integer, int[]> container, Map<Integer, int[]> widget, int slotCount)
	{
		List<Map<String, Object>> out = new ArrayList<>();
		for (int i = 0; i < slotCount; i++)
		{
			int[] c = container.get(i);
			int[] w = widget == null ? null : widget.get(i);
			if (w != null && w[0] == BLANK_OBJECT) w = null;
			String expected = c == null ? "empty" : item(c[0], c[1]);
			String observed = widget == null ? null : w == null ? "empty" : item(w[0], w[1]);
			if ("empty".equals(expected) && (observed == null || "empty".equals(observed))) continue;
			out.add(result("slot_" + i, Fields.of("slot", i), expected, observed));
		}
		return out;
	}

	static final int ORB_DRAW_TICKS = 25;

	static boolean orbUndrawn(int ticksSinceLogin, int expected, Integer orbText)
	{
		return ticksSinceLogin >= 0 && ticksSinceLogin <= ORB_DRAW_TICKS && orbText != null && orbText == 0 && expected != 0;
	}
}
