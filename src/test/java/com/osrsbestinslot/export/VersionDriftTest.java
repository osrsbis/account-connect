package com.osrsbestinslot.export;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

public class VersionDriftTest
{
	@Test
	public void pluginVersionConstantMatchesBuildGradle() throws Exception
	{
		String buildVersion = parseBuildGradleVersion();
		String pluginVersion = readPluginVersionConstant();
		assertEquals(
			"PLUGIN_VERSION must equal build.gradle's version — bump both together",
			buildVersion, pluginVersion);
	}

	private static String readPluginVersionConstant() throws Exception
	{
		Field f = AccountConnectPlugin.class.getDeclaredField("PLUGIN_VERSION");
		f.setAccessible(true);
		Object value = f.get(null);
		assertNotNull("PLUGIN_VERSION must be set", value);
		return (String) value;
	}

	private static String parseBuildGradleVersion() throws Exception
	{
		File gradle = locateBuildGradle();
		String text = new String(Files.readAllBytes(gradle.toPath()), StandardCharsets.UTF_8);
		Pattern p = Pattern.compile("(?m)^\\s*version\\s*=\\s*['\"]([^'\"]+)['\"]\\s*$");
		Matcher m = p.matcher(text);
		String found = null;
		int count = 0;
		while (m.find())
		{
			found = m.group(1);
			count++;
		}
		assertEquals("expected exactly one top-level version assignment in build.gradle", 1, count);
		return found;
	}

	private static File locateBuildGradle()
	{
		File[] candidates = {
			new File("build.gradle"),
			new File(System.getProperty("user.dir"), "build.gradle"),
		};
		for (File f : candidates)
		{
			if (f.isFile())
			{
				return f;
			}
		}
		fail("could not locate build.gradle (cwd=" + System.getProperty("user.dir") + ")");
		return null;
	}
}
