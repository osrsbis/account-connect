package com.osrsbestinslot.export;

import static com.osrsbestinslot.export.TestPlugins.inject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigManager;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

public class OrphanConfigKeyTest
{
	@Test
	public void startUpUnsetsTheOrphanedKey() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		ConfigManager cm = mock(ConfigManager.class);
		inject(plugin, "configManager", cm);

		Method startUp = AccountConnectPlugin.class.getDeclaredMethod("startUp");
		startUp.setAccessible(true);
		startUp.invoke(plugin);

		verify(cm, times(1)).unsetConfiguration(
			AccountConnectPlugin.CONFIG_GROUP, AccountConnectPlugin.ORPHAN_SCREENSHOT_KEY);
	}

	@Test
	public void aMissingConfigManagerIsASafeNoOp() throws Exception
	{
		AccountConnectPlugin plugin = new AccountConnectPlugin();
		inject(plugin, "configManager", null);
		plugin.removeOrphanedKeys();
	}

	@Test
	public void theKeyIsNotDeclaredByAnyConfigItem()
	{
		for (Method m : AccountConnectConfig.class.getDeclaredMethods())
		{
			ConfigItem item = m.getAnnotation(ConfigItem.class);
			if (item == null)
			{
				continue;
			}
			assertFalse("no live config item may own the orphaned key",
				AccountConnectPlugin.ORPHAN_SCREENSHOT_KEY.equals(item.keyName()));
		}
	}
}
