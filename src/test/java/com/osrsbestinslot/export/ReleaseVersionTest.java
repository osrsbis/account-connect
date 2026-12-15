package com.osrsbestinslot.export;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class ReleaseVersionTest
{
	private static final String SHIPPED_VERSION = "0.7.16";

	private static String declaredVersion() throws IOException
	{
		Path dir = Paths.get("").toAbsolutePath();
		while (dir != null && !Files.exists(dir.resolve("build.gradle")))
		{
			dir = dir.getParent();
		}
		assertTrue("build.gradle must be findable, or this test proves nothing", dir != null);

		List<String> lines = Files.readAllLines(dir.resolve("build.gradle"));
		Pattern p = Pattern.compile("^version\\s*=\\s*'([^']+)'\\s*$");
		String found = null;
		int hits = 0;
		for (String line : lines)
		{
			Matcher m = p.matcher(line);
			if (m.matches())
			{
				found = m.group(1);
				hits++;
			}
		}
		assertEquals("build.gradle must declare exactly one version", 1, hits);
		return found;
	}

	@Test
	public void theReleaseBranchDoesNotDeclareTheShippedVersion() throws IOException
	{
		assertNotEquals(
			"this branch still declares the SHIPPED version, so a Hub build and this build would be "
				+ "indistinguishable by version — bump build.gradle",
			SHIPPED_VERSION, declaredVersion());
	}

	@Test
	public void theDeclaredVersionIsAPlausibleRelease() throws IOException
	{
		assertTrue("the version must look like x.y.z", declaredVersion().matches("\\d+\\.\\d+\\.\\d+"));
	}
}
