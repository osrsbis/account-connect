package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.inject;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.StatChanged;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class XpAndRegionEventsTest
{
	private static final String TOKEN = "0123456789abcdef0123456789abcdef";

	private static AccountConnectConfig onConfig()
	{
		return new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return TOKEN;
			}
		};
	}

	private static AccountConnectPlugin plug() throws Exception
	{
		AccountConnectPlugin p = new AccountConnectPlugin();
		inject(p, "config", onConfig());
		return p;
	}

	private static StatChanged stat(Skill skill, int level, int xp)
	{
		return new StatChanged(skill, xp, level, level);
	}

	@Test
	public void xpGainCoalescesPerSkillThenFlushesOnce() throws Exception
	{
		AccountConnectPlugin p = plug();
		p.onStatChanged(stat(Skill.WOODCUTTING, 50, 1000));
		p.onStatChanged(stat(Skill.WOODCUTTING, 50, 1050));
		p.onStatChanged(stat(Skill.FISHING, 40, 500));
		p.onStatChanged(stat(Skill.FISHING, 40, 530));
		assertTrue("nothing emitted before a flush", p.events.pendingEvents.isEmpty());

		p.session.flushXpGain();
		assertEquals(1, p.events.pendingEvents.size());
		Map<String, Object> ev = p.events.pendingEvents.get(0);
		assertEquals("xp_gain", ev.get("type"));
		assertEquals(80L, ev.get("total"));
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> gains = (List<Map<String, Object>>) ev.get("gains");
		assertEquals(2, gains.size());
		assertEquals("Woodcutting", gains.get(0).get("skill"));
		assertEquals(50L, gains.get(0).get("xp"));
		assertEquals("Fishing", gains.get(1).get("skill"));
		assertEquals(30L, gains.get(1).get("xp"));

		p.session.flushXpGain();
		assertEquals("empty flush emits nothing", 1, p.events.pendingEvents.size());
	}

	@Test
	public void firstXpObservationOnlyBaselines() throws Exception
	{
		AccountConnectPlugin p = plug();
		p.onStatChanged(stat(Skill.MINING, 60, 273742));
		p.session.flushXpGain();
		assertTrue("baseline alone yields no xp_gain", p.events.pendingEvents.isEmpty());
	}

	@Test
	public void regionEmittedOnChangeOnly() throws Exception
	{
		AccountConnectPlugin p = plug();
		Client c = mock(Client.class);
		Player self = mock(Player.class);
		when(c.getLocalPlayer()).thenReturn(self);
		inject(p, "client", c);

		when(self.getWorldLocation()).thenReturn(new WorldPoint(3200, 3200, 0));
		p.session.checkRegionChange();
		assertTrue("first region only baselines", p.events.pendingEvents.isEmpty());

		p.session.checkRegionChange();
		assertTrue("no move = no event", p.events.pendingEvents.isEmpty());

		when(self.getWorldLocation()).thenReturn(new WorldPoint(2500, 3000, 0));
		p.session.checkRegionChange();
		assertEquals(1, p.events.pendingEvents.size());
		Map<String, Object> ev = p.events.pendingEvents.get(0);
		assertEquals("region", ev.get("type"));
		assertEquals(new WorldPoint(3200, 3200, 0).getRegionID(), ev.get("from"));
		assertEquals(new WorldPoint(2500, 3000, 0).getRegionID(), ev.get("to"));
		assertEquals(2500, ev.get("x"));
	}
}
