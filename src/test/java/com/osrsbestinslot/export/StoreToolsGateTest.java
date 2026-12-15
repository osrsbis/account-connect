package com.osrsbestinslot.export;

import java.awt.image.BufferedImage;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class StoreToolsGateTest
{
	private static java.awt.Graphics2D g()
	{
		return new BufferedImage(300, 200, BufferedImage.TYPE_INT_ARGB).createGraphics();
	}

	private static AccountConnectPlugin withToken(String token) throws Exception
	{
		AccountConnectPlugin p = new AccountConnectPlugin();
		java.lang.reflect.Field f = AccountConnectPlugin.class.getDeclaredField("config");
		f.setAccessible(true);
		f.set(p, new AccountConnectConfig()
		{
			@Override
			public String linkToken()
			{
				return token;
			}
		});
		return p;
	}

	@Test
	public void aFreshPluginGrantsNothing() throws Exception
	{
		System.clearProperty("osrsbis.storetools");
		assertFalse("default must be closed", withToken("0123456789abcdef0123456789abcdef").grants.storeToolsEnabled());
	}

	@Test
	public void noLinkedTokenMeansNoOverlaysEvenWithTheGrant() throws Exception
	{
		for (String bad : new String[]{"", "   ", "not-a-token", "0123456789abcdef"})
		{
			AccountConnectPlugin p = withToken(bad);
			p.grants.serverStoreToolsEnabled = true;
			assertFalse("token '" + bad + "' must not enable store tools", p.grants.storeToolsEnabled());
		}
	}

	@Test
	public void neitherOverlayDrawsWithoutTheGrant() throws Exception
	{
		AccountConnectPlugin p = withToken("0123456789abcdef0123456789abcdef");
		p.store.shopOpen = true;
		assertNull("reset overlay must stay hidden", new StoreResetOverlay(p).render(g()));
		assertNull("nearby overlay must stay hidden", new StoreNearbyOverlay(p).render(g()));
	}

	@Test
	public void bothOverlaysDrawWhenGrantedInsideAShop() throws Exception
	{
		AccountConnectPlugin p = withToken("0123456789abcdef0123456789abcdef");
		p.store.shopOpen = true;
		p.grants.serverStoreToolsEnabled = true;
		org.junit.Assert.assertNotNull(new StoreResetOverlay(p).render(g()));
		org.junit.Assert.assertNotNull(new StoreNearbyOverlay(p).render(g()));
	}

	@Test
	public void theGrantDoesNotFollowTheUserOutOfTheShop() throws Exception
	{
		AccountConnectPlugin p = withToken("0123456789abcdef0123456789abcdef");
		p.grants.serverStoreToolsEnabled = true;
		assertNull(new StoreResetOverlay(p).render(g()));
		assertNull(new StoreNearbyOverlay(p).render(g()));
	}

	@Test
	public void theOverrideIsAJvmPropertyAndNothingElse() throws Exception
	{
		System.clearProperty("osrsbis.storetools");
		assertFalse(ServerGrants.storeToolsDevOverride());
		try
		{
			System.setProperty("osrsbis.storetools", "on");
			assertTrue(ServerGrants.storeToolsDevOverride());
		}
		finally
		{
			System.clearProperty("osrsbis.storetools");
		}
		for (java.lang.reflect.Method m : AccountConnectConfig.class.getMethods())
		{
			assertFalse("config must expose no store-tools switch: " + m.getName(),
				m.getName().toLowerCase().contains("storetool"));
		}
	}

	@Test
	public void aRevokeClosesTheGate() throws Exception
	{
		AccountConnectPlugin p = withToken("0123456789abcdef0123456789abcdef");
		p.grants.serverStoreToolsEnabled = true;
		p.store.shopOpen = true;
		assertTrue(p.grants.storeToolsEnabled());
		p.grants.serverStoreToolsEnabled = false;
		assertFalse("revoke must take effect at once", p.grants.storeToolsEnabled());
		assertNull(new StoreNearbyOverlay(p).render(g()));
	}
}
