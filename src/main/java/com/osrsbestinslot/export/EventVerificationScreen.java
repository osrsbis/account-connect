package com.osrsbestinslot.export;

import java.awt.Rectangle;
import java.util.*;
import java.util.regex.Pattern;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;

final class EventVerificationScreen
{
    static final int MAX_REGIONS = 16;

    static List<VerificationFrame.Region> regions(Client client, EventVerification.Source event)
    {
        List<VerificationFrame.Region> out = new ArrayList<>();
        if (event.text != null && !heldDiscovery(event))
        {
            List<Widget> matches = new ArrayList<>();
            if ("verification_discovery".equals(event.type) && event.fields.get("widget") instanceof Number
                && ((Number) event.fields.get("widget")).intValue() >= 0)
                match(client, client.getWidget(((Number) event.fields.get("widget")).intValue()), event.text, matches);
            else
            {
                List<Widget> copies = chatCopies(client, event.text);
                if (copies.size() == event.olderCopies + 1) match(client, copies.get(copies.size() - 1), event.text, matches);
                for (int id : MinigameLines.DIALOGUE_TEXTS) match(client, client.getWidget(id), event.text, matches);
            }
            if (matches.size() == 1) addMessage(out, matches.get(0), event);
        }
        if ("level_up".equals(event.type))
        {
            for (int id : LEVEL_TEXTS)
            {
                Widget w = client.getWidget(id);
                String text = w == null ? null : EventVerification.clean(w.getText());
                if (visible(client, w) && levelDialogueSkill(text, event.fields.get("skill")) == Boolean.TRUE)
                    addLevel(out, w, event);
            }
        }
        if ("minigame".equals(event.type) && event.fields.get("screen") instanceof Map)
        {
            Map<?, ?> screen = (Map<?, ?>) event.fields.get("screen");
            for (Object[] row : MinigameLines.SCREENS)
            {
                if (!Objects.equals(row[0], event.fields.get("minigame"))) continue;
                Widget w = client.getWidget((int) row[1]);
                if (visible(client, w) && screen.get(row[2]) instanceof Number)
                    add(out, w, (String) row[2], screen.get(row[2]), "integer", "screen." + row[2], null);
            }
        }
        if ("loot".equals(event.type)) reward(client, event, out);
        return out.size() > MAX_REGIONS ? new ArrayList<>(out.subList(0, MAX_REGIONS)) : out;
    }

    static boolean selectable(String type, Map<String, Object> fields, String text)
    {
        if ("level_up".equals(type) || "verification_discovery".equals(type)) return true;
        if ("loot".equals(type)) return KillActivity.rewardGroup(fields.get("source_name")) >= 0;
        return EventVerification.clean(text) != null || "minigame".equals(type) && fields.get("screen") instanceof Map;
    }

    static final int[] LEVEL_TEXTS = {InterfaceID.LevelupDisplay.TEXT1, InterfaceID.LevelupDisplay.TEXT2};
    private static final Pattern LEVEL_LINE = Pattern.compile("(?i)^(?:.*\\s)?your ([a-z]+) level is now [0-9,]+[.!]?.*$");

    static Boolean levelDialogueSkill(String text, Object skill)
    {
        if (text == null) return null;
        java.util.regex.Matcher m = LEVEL_LINE.matcher(text);
        if (!m.matches()) return null;
        return skill instanceof String && m.group(1).trim().equalsIgnoreCase(((String) skill).trim());
    }

    static String unseenReason(Client client, EventVerification.Source event)
    {
        if (heldDiscovery(event)) return "unknown_activity_held";
        if ("level_up".equals(event.type)) for (int id : LEVEL_TEXTS)
        {
            Widget w = client.getWidget(id);
            if (visible(client, w) && levelDialogueSkill(EventVerification.clean(w.getText()), event.fields.get("skill")) == Boolean.FALSE)
                return "other_skill_dialogue";
        }
        for (Widget w : chatCopies(client, event.text)) if (visible(client, w)) return "older_or_repeated_line";
        return "source_not_visible";
    }

    static boolean heldDiscovery(EventVerification.Source event)
    {
        return "verification_discovery".equals(event.type) && "unknown".equals(event.fields.get("activity"));
    }

    static List<Widget> chatCopies(Client client, String text)
    {
        List<Widget> out = new ArrayList<>();
        Widget scroll = text == null ? null : client.getWidget(InterfaceID.Chatbox.SCROLLAREA);
        Widget[] lines = scroll == null ? null : scroll.getDynamicChildren();
        if (lines != null) for (Widget line : lines)
            if (line != null && line.getBounds() != null && text.equals(EventVerification.clean(line.getText()))) out.add(line);
        out.sort(Comparator.comparingInt(w -> w.getBounds().y));
        return out;
    }

    private static void match(Client client, Widget w, String text, List<Widget> out)
    {
        if (visible(client, w) && text.equals(EventVerification.clean(w.getText()))) out.add(w);
    }

    static boolean visible(Client client, Widget w)
    {
        if (w == null || w.isHidden() || w.getBounds() == null) return false;
        Rectangle b = w.getBounds();
        if (b.width <= 0 || b.height <= 0 || b.width > 1200 || b.height > 500
            || !new Rectangle(0, 0, client.getCanvasWidth(), client.getCanvasHeight()).contains(b)) return false;
        Set<Widget> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Widget p = w.getParent(); p != null && seen.add(p); p = p.getParent())
            if (p.isHidden() || (p.getBounds() != null && !p.getBounds().contains(b))) return false;
        return true;
    }

    private static void addMessage(List<VerificationFrame.Region> out, Widget widget, EventVerification.Source event)
    {
        if ("verification_discovery".equals(event.type))
            add(out, widget, "message", event.fields.get("verification_text"), "discovery_text", "verification_text",
                Fields.of("activity", event.fields.get("activity"), "surface", event.fields.get("surface")));
        else if ("kill_count".equals(event.type))
            add(out, widget, "count", event.fields.get("count"), "kill_count", "count", null);
        else if ("minigame".equals(event.type))
        {
            Object[][][] tables = {MinigameLines.LINES, MinigameLines.DIALOGUE};
            for (int t = 0; t < tables.length; t++) for (int i = 0; i < tables[t].length; i++)
            {
                Object[] pattern = tables[t][i];
                if (!Pattern.compile((String) pattern[3]).matcher(event.text).matches()) continue;
                for (String field : new String[]{"count", "total", "result"})
                    if (event.fields.get(field) != null)
                        add(out, widget, field, event.fields.get(field), "minigame", field,
                            Fields.of("pattern_table", t == 0 ? "line" : "dialogue", "pattern_index", i));
                return;
            }
        }
        else if ("level_up".equals(event.type))
            addLevel(out, widget, event);
        else if (event.fields.get("verification_text") instanceof String)
            add(out, widget, "message", event.fields.get("verification_text"), "text", "verification_text", null);
    }

    private static void addLevel(List<VerificationFrame.Region> out, Widget w, EventVerification.Source event)
    {
        add(out, w, "level", event.fields.get("level"), "level_up", "level",
            Fields.of("skill", VerificationProbe.safeKey(String.valueOf(event.fields.get("skill")))));
    }

    private static void add(List<VerificationFrame.Region> out, Widget w, String key, Object value,
        String reader, String field, Map<String, Object> extra)
    {
        if (value == null || out.size() >= MAX_REGIONS) return;
        Map<String, Object> inputs = Fields.of("reader", reader, "field", field);
        if (extra != null) inputs.putAll(extra);
        VerificationFrame.Region region = new VerificationFrame.Region(key, w.getId(), w.getBounds(), value,
            inputs, EventVerification.clean(w.getText()));
        region.sourceWidget = w;
        region.sourceItemQuantity = w.getItemQuantity();
        out.add(region);
    }

    private static void reward(Client client, EventVerification.Source event, List<VerificationFrame.Region> out)
    {
        int group = KillActivity.rewardGroup(event.fields.get("source_name"));
        if (group < 0 || !(event.fields.get("items") instanceof List)) return;
        Map<Integer, Number> quantities = new LinkedHashMap<>();
        for (Object value : (List<?>) event.fields.get("items")) if (value instanceof Map)
        {
            Map<?, ?> item = (Map<?, ?>) value;
            if (item.get("id") instanceof Number && item.get("qty") instanceof Number)
                quantities.put(((Number) item.get("id")).intValue(), (Number) item.get("qty"));
        }
        Set<Widget> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        int[] budget = {512};
        for (int i = 0; i < 256 && budget[0] > 0; i++)
            rewardWidget(client, client.getWidget(group, i), quantities, out, seen, budget, 0);
    }

    private static void rewardWidget(Client client, Widget w, Map<Integer, Number> quantities,
        List<VerificationFrame.Region> out, Set<Widget> seen, int[] budget, int depth)
    {
        if (w == null || depth > 4 || budget[0]-- <= 0 || !seen.add(w) || w.isHidden()) return;
        int item = w.getItemId();
        if (visible(client, w) && quantities.containsKey(item))
            add(out, w, "item_" + item, quantities.get(item), "item_quantity", "items",
                Fields.of("item_id", item));
        for (Widget[] children : new Widget[][]{w.getChildren(), w.getDynamicChildren(), w.getStaticChildren()})
            if (children != null) for (Widget child : children) rewardWidget(client, child, quantities, out, seen, budget, depth + 1);
    }

    static List<Map<String, Object>> missing(EventVerification.Source event, List<VerificationFrame.Region> regions, String reason)
    {
        Set<String> shown = new HashSet<>();
        for (VerificationFrame.Region region : regions)
            shown.add(String.valueOf(region.inputs.get("field")) + ":" + String.valueOf(region.inputs.get("item_id")));
        List<Map<String, Object>> out = new ArrayList<>();
        for (String field : new String[]{"count", "total", "level", "tasks_completed", "outcome", "verification_text"})
        {
            if ("verification_text".equals(field) && !regions.isEmpty()) continue;
            Object value = event.fields.get(field);
            if (value != null && !shown.contains(field + ":null"))
                out.add(VerificationProbe.result(field, Fields.of("field", field,
                    "reader", value instanceof Number ? "integer" : "text", "reason", reason), value, null));
        }
        if (event.fields.get("screen") instanceof Map)
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) event.fields.get("screen")).entrySet())
            {
                String field = "screen." + entry.getKey();
                if (!shown.contains(field + ":null") && out.size() < MAX_REGIONS)
                    out.add(VerificationProbe.result(String.valueOf(entry.getKey()),
                        Fields.of("field", field, "reader", "integer", "reason", reason), entry.getValue(), null));
            }
        if (out.isEmpty() && regions.isEmpty())
            out.add(VerificationProbe.result("evidence", Fields.of("reason", reason), null, null));
        return out;
    }

    private static boolean attached(Widget current, Widget wanted, Set<Widget> seen, int depth)
    {
        if (current == wanted) return true;
        if (current == null || depth > 4 || seen.size() > 512 || !seen.add(current)) return false;
        for (Widget[] children : new Widget[][]{current.getChildren(), current.getDynamicChildren(), current.getStaticChildren()})
            if (children != null) for (Widget child : children)
                if (attached(child, wanted, seen, depth + 1)) return true;
        return false;
    }

    static boolean unchanged(Client client, List<VerificationFrame.Region> regions)
    {
        for (VerificationFrame.Region r : regions)
        {
            Widget w = r.sourceWidget;
            if (!attached(client.getWidget(r.widget), w, Collections.newSetFromMap(new IdentityHashMap<>()), 0)
                || !visible(client, w) || !r.bounds.equals(w.getBounds())
                || !Objects.equals(r.text, EventVerification.clean(w.getText()))) return false;
            if ("item_quantity".equals(r.inputs.get("reader"))
                && (!Objects.equals(r.inputs.get("item_id"), w.getItemId()) || r.sourceItemQuantity != w.getItemQuantity())) return false;
        }
        return true;
    }
}
