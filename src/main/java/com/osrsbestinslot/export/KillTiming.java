package com.osrsbestinslot.export;

import com.google.common.primitives.Longs;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Locale;

final class KillTiming
{
	private KillTiming() {}

	private static final String TIME = "([0-9]{1,3}(?::[0-9]{2}){1,2}(?:\\.[0-9]{1,2})?)";

	private static final Pattern RAID = Pattern.compile(
		"^Congratulations - your raid is complete!\\s*Team size:\\s*([0-9]{1,2}(?:\\+|-[0-9]{1,2})? players?|Solo)\\s+"
			+ "Duration:\\s*" + TIME + "\\s*(\\(new personal best\\))?(?:\\s*Personal best:\\s*" + TIME + ")?");
	private static final Pattern PART = Pattern.compile(
		"((?:Fight |Lap |Challenge |Corrupted challenge )?[Dd]uration:|Subdued in|Total:"
			+ "|[A-Z][A-Za-z' ]{2,40}(?:: [A-Za-z ]{2,20})? (?:challenge |total )?completion time:)\\s*"
			+ TIME + "(\\s*\\(new personal best\\))?(?:\\.?\\s*Personal best:\\s*" + TIME + ")?");
	private static final Pattern ROOM = Pattern.compile("^Challenge complete: ([A-Z][A-Za-z' -]{1,40})\\.");

	private static final Pattern HS_FLOOR = Pattern.compile(
		"^You have completed Floor ([1-5]) of the Hallowed Sepulchre! Total completions: ([0-9,]{1,13})\\.$");
	private static final Pattern HS_COFFIN = Pattern.compile(
		"^You have opened the Grand Hallowed Coffin ([0-9,]{1,13}) times?!$");
	private static final Pattern RIFTS = Pattern.compile(
		"^Amount of Rifts you have closed: ([0-9,]{1,13})\\.$", Pattern.CASE_INSENSITIVE);

	static String clean(String message)
	{
		if (message == null || message.length() > 512) return "";
		String s = message.replace("<br>", " ");
		s = KillActivity.CHAT_MARKUP_RE.matcher(s).replaceAll("");
		return s.replace(' ', ' ').replaceAll("\\s+", " ").trim();
	}

	static Double seconds(String time)
	{
		if (time == null) return null;
		String[] frac = time.split("\\.", 2);
		String[] parts = frac[0].split(":");
		double total = 0;
		for (String p : parts)
		{
			total = total * 60 + Integer.parseInt(p);
		}
		if (frac.length == 2)
		{
			total += Integer.parseInt(frac[1]) / Math.pow(10, frac[1].length());
		}
		return Math.round(total * 100) / 100.0;
	}

	static Map<String, Object> parse(String message)
	{
		String text = clean(message);
		if (text.isEmpty()) return null;
		List<Map<String, Object>> timings = new ArrayList<>();
		Map<String, Object> out = new LinkedHashMap<>();
		Matcher raid = RAID.matcher(text);
		if (raid.find())
		{
			out.put("team_size", raid.group(1));
			timings.add(timing("raid duration", raid.group(2), raid.group(3) != null, raid.group(4)));
		}
		else
		{
			Matcher room = ROOM.matcher(text);
			if (room.find()) out.put("room", room.group(1));
			Matcher m = PART.matcher(text);
			while (m.find() && timings.size() < 4)
			{
				String label = m.group(1).replaceAll(":$", "").trim().toLowerCase(Locale.ROOT);
				timings.add(timing(label, m.group(2), m.group(3) != null, m.group(4)));
			}
		}
		if (timings.isEmpty() || timings.contains(null)) return null;
		out.put("timings", timings);
		return out;
	}

	private static Map<String, Object> timing(String label, String time, boolean newPb, String pbTime)
	{
		Double duration = seconds(time);
		if (duration == null) return null;
		return Fields.of("label", label, "duration_s", duration, "new_pb", newPb,
			"personal_best_s", newPb ? duration : seconds(pbTime));
	}

	static Map<String, Object> parseActivityCount(String message)
	{
		String text = clean(message);
		Matcher m;
		String source;
		String kind;
		if ((m = HS_FLOOR.matcher(text)).matches())
		{
			source = "Hallowed Sepulchre Floor " + m.group(1);
			kind = "completion";
			return count(source, kind, m.group(2));
		}
		if ((m = HS_COFFIN.matcher(text)).matches()) return count("Grand Hallowed Coffin", "count", m.group(1));
		if ((m = RIFTS.matcher(text)).matches()) return count("Guardians of the Rift", "count", m.group(1));
		return null;
	}

	private static Map<String, Object> count(String source, String kind, String digits)
	{
		Long n = Longs.tryParse(digits.replace(",", ""));
		return n == null ? null : Fields.of("source", source, "kind", kind, "count", n);
	}
}
