package com.osrsbestinslot.export;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import com.google.common.hash.Hashing;
import com.google.common.io.BaseEncoding;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.ByteArrayOutputStream;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.NoSuchFileException;
import java.util.Arrays;
import java.util.Collections;
import java.nio.file.LinkOption;
import lombok.AllArgsConstructor;

final class EventSpool
{
	static final byte[] MAGIC = {'O', 'B', 'S', 'P'};
	static final int FORMAT = 1;
	static final int HEADER = 6;
	static final long MAX_AGE_MS = 48L * 3600_000L;
	static final int MAX_FRAME_PAYLOAD = 4 * 1024 * 1024;
	static final long COMPACT_DEAD_BYTES = 1024L * 1024L;
	static final long COMPACT_RETRY_MS = 60_000L;
	static final String MARKER = "purge-requested";
	static final String RECOVERY_LOCK = "recovery.lock";
	static final String QUARANTINE = "quarantine.jsonl";
	static final boolean POSIX = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");

	private static final SecureRandom RANDOM = new SecureRandom();
	private static final Pattern HEX32 = Pattern.compile("^[0-9a-f]{32}$");
	private static final Pattern TYPE = Pattern.compile("^[a-z0-9_]{1,32}$");
	private static final Pattern EV_HEAD = Pattern.compile(
		"^\\{\"v\":1,\"k\":\"ev\",\"id\":\"([0-9a-f]{32})\",\"c\":(\\d{1,19}),\"t\":\"([a-z0-9_]{1,32})\",\"e\":");
	private static final Pattern ACK = Pattern.compile(
		"^\\{\"v\":1,\"k\":\"ack\",\"ids\":\\[(\"[0-9a-f]{32}\"(,\"[0-9a-f]{32}\")*)?\\]\\}$");
	private static final Pattern END = Pattern.compile("^\\{\"v\":1,\"k\":\"end\",\"n\":\\d{1,9}\\}$");
	private static final Pattern ID_IN = Pattern.compile("\"([0-9a-f]{32})\"");
	private static final Pattern SHARD_NAME = Pattern.compile("^shard-([0-9a-f]{16})\\.(spl|spl\\.next|lock|corrupt)$");

	interface Mover
	{
		void move(Path from, Path to) throws IOException;
	}

	static final Mover ATOMIC = (from, to) -> Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);

	@AllArgsConstructor
	static final class Limits
	{
		static final Limits DEFAULT = new Limits(5L * 1024 * 1024, 5000, MAX_AGE_MS);
		final long maxBytes;
		final int maxRecords;
		final long maxAgeMs;
	}

	static final class Counters
	{
		final AtomicLong corrupt = new AtomicLong();
		final AtomicLong dropped = new AtomicLong();
		final AtomicLong compactionFailed = new AtomicLong();
		final AtomicLong purged = new AtomicLong();
		final AtomicLong quarantined = new AtomicLong();
		final AtomicLong filtered = new AtomicLong();
		final AtomicLong acked = new AtomicLong();
		final AtomicLong replayed = new AtomicLong();
		final AtomicLong unacked2xx = new AtomicLong();
		final AtomicLong appendFailed = new AtomicLong();
		final AtomicLong reopenFailed = new AtomicLong();
		final AtomicLong gateTimeout = new AtomicLong();
		final AtomicLong replayAgedAtDispatch = new AtomicLong();
		final AtomicLong lastAckMs = new AtomicLong();
	}

	static final class Record
	{
		final String eventId;
		final String type;
		final String eventJson;
		final long createdMs;
		final int payloadBytes;

		Record(String eventId, String type, String eventJson, long createdMs)
		{
			this.eventId = eventId;
			this.type = type;
			this.eventJson = eventJson;
			this.createdMs = createdMs;
			this.payloadBytes = eventJson.getBytes(StandardCharsets.UTF_8).length;
		}
	}

	enum ScanStatus
	{
		CLEAN, TORN_TAIL, CORRUPT
	}

	static final class Scan
	{
		ScanStatus status;
		long validEnd;
		final List<String> payloads = new ArrayList<>();
	}

	static final class Gen
	{
		boolean corrupt;
		final LinkedHashMap<String, Record> live = new LinkedHashMap<>();
		long newestCreated = -1L;
	}

	private final Path pluginData;
	private final Path dir;
	private final LongSupplier clock;
	private final Mover mover;
	private final Limits limits;
	final Counters counters;
	final String shardId;

	private FileChannel ch;
	private Locked ownLock;
	private boolean closed;
	private long fileBytes;
	private long liveFrameBytes;
	private long payloadBytes;
	private long noCompactBeforeMs;
	private LinkedHashMap<String, Record> pending = new LinkedHashMap<>();

	EventSpool(Path pluginData, Path dir, LongSupplier clock, Mover mover, Limits limits, Counters counters)
	{
		this.pluginData = pluginData;
		this.dir = dir;
		this.clock = clock;
		this.mover = mover;
		this.limits = limits;
		this.counters = counters;
		byte[] b = new byte[8];
		RANDOM.nextBytes(b);
		this.shardId = hex(b);
	}

	static String identityKey(String token, String accountHash)
	{
		return sha256Hex("spool-identity:" + token + ":" + accountHash).substring(0, 32);
	}

	static String newEventId()
	{
		byte[] b = new byte[16];
		RANDOM.nextBytes(b);
		return hex(b);
	}

	Path shardFile()
	{
		return dir.resolve("shard-" + shardId + ".spl");
	}

	Path dir()
	{
		return dir;
	}

	boolean isOpen()
	{
		return ch != null;
	}

	boolean purgeRequested()
	{
		return Files.exists(dir.resolve(MARKER));
	}

	List<Record> pending()
	{
		return new ArrayList<>(pending.values());
	}

	int pendingCount()
	{
		return pending.size();
	}

	long pendingPayloadBytes()
	{
		return payloadBytes;
	}

	long oldestCreatedMs()
	{
		long oldest = -1L;
		for (Record r : pending.values())
		{
			if (oldest < 0 || r.createdMs < oldest)
			{
				oldest = r.createdMs;
			}
		}
		return oldest;
	}

	Record get(String eventId)
	{
		return pending.get(eventId);
	}

	boolean append(String eventId, String type, long createdMs, String eventJson) throws IOException
	{
		if (closed || failed || purgeRequested())
		{
			return false;
		}
		if (eventId == null || !HEX32.matcher(eventId).matches() || type == null || !TYPE.matcher(type).matches()
			|| eventJson == null || !isJsonObject(eventJson))
		{
			return false;
		}
		if (pending.containsKey(eventId))
		{
			return true;
		}
		Record r = new Record(eventId, type, eventJson, createdMs);
		ensureOpen();
		writeFrames(Collections.singletonList(evPayload(r)));
		put(pending, r);
		enforceBounds();
		return true;
	}

	int ack(Collection<String> eventIds) throws IOException
	{
		List<String> hit = new ArrayList<>();
		for (String id : eventIds)
		{
			if (id != null && pending.containsKey(id) && !hit.contains(id))
			{
				hit.add(id);
			}
		}
		tombstone(hit);
		return hit.size();
	}

	int quarantine(Collection<String> eventIds) throws IOException
	{
		int n = ack(eventIds);
		counters.quarantined.addAndGet(n);
		return n;
	}

	void maybeCompact() throws IOException
	{
		if (ch == null || closed)
		{
			return;
		}
		long dead = fileBytes - HEADER - liveFrameBytes;
		if (dead <= 0 || clock.getAsLong() < noCompactBeforeMs)
		{
			return;
		}
		if (dead * 4 > fileBytes || dead > COMPACT_DEAD_BYTES)
		{
			if (!compactNow())
			{
				noCompactBeforeMs = clock.getAsLong() + COMPACT_RETRY_MS;
			}
		}
	}

	boolean compactNow() throws IOException
	{
		if (ch == null || closed)
		{
			return true;
		}
		Path next = dir.resolve("shard-" + shardId + ".spl.next");
		List<String> payloads = new ArrayList<>();
		for (Record r : pending.values())
		{
			payloads.add(evPayload(r));
		}
		try (FileChannel n = open(next, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE))
		{
			long pos = 0;
			pos += writeFully(n, ByteBuffer.wrap(header()), pos);
			for (String p : payloads)
			{
				pos += writeFully(n, ByteBuffer.wrap(frame(p)), pos);
			}
			n.force(true);
		}
		catch (IOException e)
		{
			Files.deleteIfExists(next);
			counters.compactionFailed.incrementAndGet();
			return false;
		}
		ch.close();
		ch = null;
		boolean moved;
		try
		{
			mover.move(next, shardFile());
			moved = true;
		}
		catch (IOException e)
		{
			Files.deleteIfExists(next);
			counters.compactionFailed.incrementAndGet();
			moved = false;
		}
		if (moved)
		{
			forceDir(dir);
		}
		try
		{
			ch = reopener.reopen(shardFile());
		}
		catch (IOException | RuntimeException e)
		{
			failed = true;
			counters.reopenFailed.incrementAndGet();
			throw e instanceof IOException ? (IOException) e : new IOException(e);
		}
		if (!moved)
		{
			return false;
		}
		fileBytes = ch.size();
		liveFrameBytes = fileBytes - HEADER;
		return true;
	}

	interface Reopener
	{
		FileChannel reopen(Path shard) throws IOException;
	}

	Reopener reopener = p -> FileChannel.open(p, StandardOpenOption.READ, StandardOpenOption.WRITE);
	private boolean failed;

	boolean isFailed()
	{
		return failed;
	}

	int recover() throws IOException
	{
		if (closed || !Files.isDirectory(dir) || purgeRequested())
		{
			return 0;
		}
		Locked rl = lock(dir.resolve(RECOVERY_LOCK));
		if (rl == null)
		{
			return 0;
		}
		LinkedHashMap<String, Record> merged = new LinkedHashMap<>();
		try
		{
			long cutoff = clock.getAsLong() - limits.maxAgeMs;
			for (String sid : shardIds(dir))
			{
				if (sid.equals(shardId))
				{
					continue;
				}
				Locked sl = lockOther(dir, sid);
				if (sl == null)
				{
					continue;
				}
				try
				{
					Gen g = load(dir, sid, counters);
					if (g.corrupt)
					{
						dropCorrupt(dir, sid, counters);
						continue;
					}
					List<Record> add = new ArrayList<>();
					for (Record r : g.live.values())
					{
						if (r.createdMs < cutoff)
						{
							counters.dropped.incrementAndGet();
						}
						else if (!pending.containsKey(r.eventId) && !merged.containsKey(r.eventId))
						{
							add.add(new Record(r.eventId, r.type, r.eventJson, r.createdMs));
						}
					}
					if (!add.isEmpty())
					{
						ensureOpen();
						List<String> payloads = new ArrayList<>();
						for (Record r : add)
						{
							payloads.add(evPayload(r));
						}
						writeFrames(payloads);
						for (Record r : add)
						{
							merged.put(r.eventId, r);
						}
					}
					Files.deleteIfExists(dir.resolve("shard-" + sid + ".spl"));
					Files.deleteIfExists(dir.resolve("shard-" + sid + ".spl.next"));
					forceDir(dir);
				}
				finally
				{
					sl.releaseAndDelete();
				}
			}
		}
		finally
		{
			rl.close();
		}
		if (!merged.isEmpty())
		{
			LinkedHashMap<String, Record> reordered = new LinkedHashMap<>();
			for (Record r : merged.values())
			{
				reordered.put(r.eventId, r);
			}
			for (Record r : pending.values())
			{
				reordered.put(r.eventId, r);
			}
			pending = reordered;
			for (Record r : merged.values())
			{
				payloadBytes += r.payloadBytes;
				liveFrameBytes += frame(evPayload(r)).length;
			}
			enforceBounds();
		}
		return merged.size();
	}

	void close()
	{
		if (!closed && purgeRequested())
		{
			closeAndDeleteOwn();
			try
			{
				purgeIfIdle(dir);
			}
			catch (IOException ignored)
			{
			}
			return;
		}
		closed = true;
		closeQuietly();
	}

	void crashForTest()
	{
		closed = true;
		closeQuietly();
	}

	void closeAndDeleteOwn()
	{
		closed = true;
		closeQuietly();
		try
		{
			Files.deleteIfExists(shardFile());
			Files.deleteIfExists(dir.resolve("shard-" + shardId + ".spl.next"));
			Files.deleteIfExists(lockPath(dir, shardId));
		}
		catch (IOException ignored)
		{
		}
		pending.clear();
		payloadBytes = 0;
	}

	private void closeQuietly()
	{
		try
		{
			if (ch != null)
			{
				ch.close();
			}
		}
		catch (IOException ignored)
		{
		}
		ch = null;
		if (ownLock != null)
		{
			ownLock.close();
			ownLock = null;
		}
	}

	static boolean purgeIdentityDir(Path dir, LongSupplier clock) throws IOException
	{
		if (!Files.isDirectory(dir))
		{
			return true;
		}
		Locked rl = lock(dir.resolve(RECOVERY_LOCK));
		if (rl == null)
		{
			writeMarker(dir, clock.getAsLong());
			return false;
		}
		boolean live = false;
		try
		{
			for (String sid : shardIds(dir))
			{
				Locked sl = lockOther(dir, sid);
				if (sl == null)
				{
					live = true;
					continue;
				}
				try
				{
					deleteShardFiles(dir, sid);
				}
				finally
				{
					sl.releaseAndDelete();
				}
			}
			Files.deleteIfExists(dir.resolve(QUARANTINE));
			Files.deleteIfExists(dir.resolve(QUARANTINE + ".next"));
			if (live)
			{
				writeMarker(dir, clock.getAsLong());
				return false;
			}
			Files.deleteIfExists(dir.resolve(MARKER));
		}
		finally
		{
			rl.releaseAndDelete();
		}
		return deleteDirIfEmpty(dir);
	}

	static boolean purgeIfIdle(Path dir) throws IOException
	{
		if (!Files.isDirectory(dir))
		{
			return true;
		}
		Locked rl = lock(dir.resolve(RECOVERY_LOCK));
		if (rl == null)
		{
			return false;
		}
		List<Locked> held = new ArrayList<>();
		boolean live = false;
		try
		{
			for (String sid : shardIds(dir))
			{
				Locked sl = lockOther(dir, sid);
				if (sl == null)
				{
					live = true;
					break;
				}
				held.add(sl);
			}
			if (live)
			{
				for (Locked sl : held)
				{
					sl.close();
				}
				held.clear();
				return false;
			}
			for (String sid : shardIds(dir))
			{
				deleteShardFiles(dir, sid);
			}
			deleteIdentityFiles(dir);
		}
		finally
		{
			for (Locked sl : held)
			{
				sl.releaseAndDelete();
			}
			rl.releaseAndDelete();
		}
		return deleteDirIfEmpty(dir);
	}

	private static void deleteShardFiles(Path dir, String sid) throws IOException
	{
		Files.deleteIfExists(dir.resolve("shard-" + sid + ".spl"));
		Files.deleteIfExists(dir.resolve("shard-" + sid + ".spl.next"));
		Files.deleteIfExists(dir.resolve("shard-" + sid + ".corrupt"));
	}

	private static void deleteIdentityFiles(Path dir) throws IOException
	{
		Files.deleteIfExists(dir.resolve(QUARANTINE));
		Files.deleteIfExists(dir.resolve(QUARANTINE + ".next"));
		Files.deleteIfExists(dir.resolve(MARKER));
	}

	private static boolean deleteDirIfEmpty(Path dir) throws IOException
	{
		try
		{
			Files.deleteIfExists(dir);
			return true;
		}
		catch (DirectoryNotEmptyException e)
		{
			return false;
		}
	}

	private static void writeMarker(Path dir, long nowMs) throws IOException
	{
		writeForced(dir.resolve(MARKER), "{\"v\":1,\"requested_ms\":" + nowMs + "}");
	}

	private static void writeForced(Path p, String text) throws IOException
	{
		try (FileChannel c = open(p, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE))
		{
			writeFully(c, ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8)), 0L);
			c.force(true);
		}
	}

	static void sweepAged(Path root, LongSupplier clock, long maxAgeMs, Counters counters) throws IOException
	{
		if (!Files.isDirectory(root))
		{
			return;
		}
		retireLegacyIndex(root);
		long cutoff = clock.getAsLong() - maxAgeMs;
		for (String name : identities(root))
		{
			Path d = root.resolve(name);
			if (Files.exists(d.resolve(MARKER)))
			{
				purgeIfIdle(d);
				continue;
			}
			Locked rl = lock(d.resolve(RECOVERY_LOCK));
			if (rl == null)
			{
				continue;
			}
			boolean empty;
			try
			{
				for (String sid : shardIds(d))
				{
					Locked sl = lockOther(d, sid);
					if (sl == null)
					{
						continue;
					}
					try
					{
						Path spl = d.resolve("shard-" + sid + ".spl");
						Path next = d.resolve("shard-" + sid + ".spl.next");
						if (Files.exists(spl) || Files.exists(next))
						{
							Gen g = load(d, sid, counters);
							if (g.corrupt)
							{
								dropCorrupt(d, sid, counters);
							}
							else if (g.live.isEmpty() || g.newestCreated < cutoff)
							{
								Files.deleteIfExists(spl);
								Files.deleteIfExists(next);
							}
						}
						Files.deleteIfExists(d.resolve("shard-" + sid + ".corrupt"));
					}
					finally
					{
						if (hasShardData(d, sid))
						{
							sl.close();
						}
						else
						{
							sl.releaseAndDelete();
						}
					}
				}
				Files.deleteIfExists(d.resolve(QUARANTINE));
				Files.deleteIfExists(d.resolve(QUARANTINE + ".next"));
				empty = shardIds(d).isEmpty();
				if (empty)
				{
					deleteIdentityFiles(d);
				}
			}
			finally
			{
				rl.releaseAndDelete();
			}
			if (empty)
			{
				deleteDirIfEmpty(d);
			}
		}
	}

	static List<String> identities(Path root)
	{
		List<String> out = new ArrayList<>();
		if (Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
		{
			try (DirectoryStream<Path> ds = Files.newDirectoryStream(root))
			{
				for (Path d : ds)
				{
					if (HEX32.matcher(d.getFileName().toString()).matches() && Files.isDirectory(d, LinkOption.NOFOLLOW_LINKS))
					{
						out.add(d.getFileName().toString());
					}
				}
			}
			catch (IOException e)
			{
				out.clear();
			}
		}
		return out;
	}

	private static void retireLegacyIndex(Path root) throws IOException
	{
		if (!Files.exists(root.resolve("active.json")) && !Files.exists(root.resolve("active.json.next")))
		{
			return;
		}
		Locked il = lock(root.resolve("index.lock"));
		if (il == null)
		{
			return;
		}
		try
		{
			Files.deleteIfExists(root.resolve("active.json"));
			Files.deleteIfExists(root.resolve("active.json.next"));
		}
		finally
		{
			il.close();
		}
	}

	static byte[] header()
	{
		return new byte[]{MAGIC[0], MAGIC[1], MAGIC[2], MAGIC[3], (byte) (FORMAT >>> 8), (byte) FORMAT};
	}

	static byte[] frame(String payload)
	{
		byte[] p = payload.getBytes(StandardCharsets.UTF_8);
		CRC32 crc = new CRC32();
		crc.update(p, 0, p.length);
		ByteBuffer b = ByteBuffer.allocate(8 + p.length);
		b.putInt(p.length);
		b.putInt((int) crc.getValue());
		b.put(p);
		return b.array();
	}

	static Scan scan(Path file) throws IOException
	{
		return scan(Files.readAllBytes(file));
	}

	static Scan scan(byte[] b)
	{
		Scan s = new Scan();
		int n = Math.min(b.length, HEADER);
		boolean prefix = Arrays.equals(b, 0, n, header(), 0, n);
		if (!prefix || n < HEADER)
		{
			s.status = prefix ? ScanStatus.TORN_TAIL : ScanStatus.CORRUPT;
			s.validEnd = 0;
			return s;
		}
		int pos = HEADER;
		while (true)
		{
			if (pos == b.length)
			{
				s.status = ScanStatus.CLEAN;
				s.validEnd = pos;
				return s;
			}
			String p = frameAt(b, pos);
			if (p == null)
			{
				s.status = anyValidFrameAfter(b, pos + 1) ? ScanStatus.CORRUPT : ScanStatus.TORN_TAIL;
				s.validEnd = pos;
				return s;
			}
			s.payloads.add(p);
			pos += 8 + p.getBytes(StandardCharsets.UTF_8).length;
		}
	}

	private static String frameAt(byte[] b, int pos)
	{
		if (b.length - pos < 8)
		{
			return null;
		}
		long len = ByteBuffer.wrap(b, pos, 4).getInt() & 0xffffffffL;
		if (len < 2 || len > MAX_FRAME_PAYLOAD || len > b.length - pos - 8L)
		{
			return null;
		}
		int n = (int) len;
		int start = pos + 8;
		if (b[start] != '{' || b[start + n - 1] != '}')
		{
			return null;
		}
		CRC32 crc = new CRC32();
		crc.update(b, start, n);
		int stored = ByteBuffer.wrap(b, pos + 4, 4).getInt();
		if ((int) crc.getValue() != stored)
		{
			return null;
		}
		try
		{
			CharBuffer cb = StandardCharsets.UTF_8.newDecoder()
				.onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT)
				.decode(ByteBuffer.wrap(b, start, n));
			return cb.toString();
		}
		catch (CharacterCodingException e)
		{
			return null;
		}
	}

	private static boolean anyValidFrameAfter(byte[] b, int from)
	{
		for (int q = from; q <= b.length - 10; q++)
		{
			if (frameAt(b, q) != null)
			{
				return true;
			}
		}
		return false;
	}

	static Gen load(Path dir, String sid, Counters counters) throws IOException
	{
		Path spl = dir.resolve("shard-" + sid + ".spl");
		Path next = dir.resolve("shard-" + sid + ".spl.next");
		if (Files.exists(next))
		{
			boolean splCorrupt = Files.exists(spl) && scan(spl).status == ScanStatus.CORRUPT;
			if (Files.exists(spl) && !splCorrupt)
			{
				Files.deleteIfExists(next);
			}
			else if (scan(next).status == ScanStatus.CLEAN)
			{
				Files.move(next, spl, StandardCopyOption.ATOMIC_MOVE);
				if (splCorrupt)
				{
					counters.corrupt.incrementAndGet();
				}
			}
		}
		Gen g = new Gen();
		if (!Files.exists(spl))
		{
			return g;
		}
		Scan s = scan(spl);
		if (s.status == ScanStatus.CORRUPT)
		{
			g.corrupt = true;
			return g;
		}
		Gen applied = apply(s.payloads);
		return applied == null ? corruptGen() : applied;
	}

	private static Gen corruptGen()
	{
		Gen g = new Gen();
		g.corrupt = true;
		return g;
	}

	private static Gen apply(List<String> payloads)
	{
		Gen g = new Gen();
		for (String p : payloads)
		{
			Matcher m = EV_HEAD.matcher(p);
			if (m.find())
			{
				String json = p.substring(m.end(), p.length() - 1);
				if (!isJsonObject(json))
				{
					return null;
				}
				Record r = new Record(m.group(1), m.group(3), json, Long.parseLong(m.group(2)));
				g.live.put(r.eventId, r);
				g.newestCreated = Math.max(g.newestCreated, r.createdMs);
				continue;
			}
			if (ACK.matcher(p).matches())
			{
				Matcher ids = ID_IN.matcher(p);
				while (ids.find())
				{
					g.live.remove(ids.group(1));
				}
				continue;
			}
			if (!END.matcher(p).matches())
			{
				return null;
			}
		}
		return g;
	}

	private static void dropCorrupt(Path dir, String sid, Counters counters) throws IOException
	{
		deleteShardFiles(dir, sid);
		counters.corrupt.incrementAndGet();
	}

	private void ensureOpen() throws IOException
	{
		if (ch != null)
		{
			return;
		}
		if (closed)
		{
			throw new IOException("spool closed");
		}
		createOwnerOnlyDirs(pluginData, dir);
		if (ownLock == null)
		{
			ownLock = lock(lockPath(dir, shardId));
			if (ownLock == null || !Files.exists(lockPath(dir, shardId)) || purgeRequested())
			{
				if (ownLock != null)
				{
					ownLock.close();
					ownLock = null;
				}
				throw new IOException("shard lock unavailable");
			}
		}
		ch = open(shardFile(), StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE);
		writeFully(ch, ByteBuffer.wrap(header()), 0L);
		ch.force(true);
		forceDir(dir);
		forceDir(dir.getParent());
		fileBytes = HEADER;
		liveFrameBytes = 0;
	}

	private void writeFrames(List<String> payloads) throws IOException
	{
		if (payloads.isEmpty())
		{
			return;
		}
		ByteArrayOutputStream all = new ByteArrayOutputStream();
		for (String p : payloads)
		{
			all.writeBytes(frame(p));
		}
		byte[] bytes = all.toByteArray();
		writeFully(ch, ByteBuffer.wrap(bytes), fileBytes);
		ch.force(false);
		fileBytes += bytes.length;
	}

	private void put(Map<String, Record> into, Record r)
	{
		into.put(r.eventId, r);
		payloadBytes += r.payloadBytes;
		liveFrameBytes += frame(evPayload(r)).length;
	}

	private void tombstone(List<String> ids) throws IOException
	{
		if (ids.isEmpty())
		{
			return;
		}
		List<String> payloads = new ArrayList<>();
		for (int i = 0; i < ids.size(); i += 500)
		{
			StringBuilder sb = new StringBuilder("{\"v\":1,\"k\":\"ack\",\"ids\":[");
			for (int j = i; j < Math.min(ids.size(), i + 500); j++)
			{
				if (j > i)
				{
					sb.append(',');
				}
				sb.append('"').append(ids.get(j)).append('"');
			}
			payloads.add(sb.append("]}").toString());
		}
		writeFrames(payloads);
		for (String id : ids)
		{
			Record r = pending.remove(id);
			if (r != null)
			{
				payloadBytes -= r.payloadBytes;
				liveFrameBytes -= frame(evPayload(r)).length;
			}
		}
	}

	void enforceBoundsNow() throws IOException
	{
		if (ch != null && !closed && !failed && !pending.isEmpty())
		{
			enforceBounds();
		}
	}

	private void enforceBounds() throws IOException
	{
		long cutoff = clock.getAsLong() - limits.maxAgeMs;
		List<String> drop = new ArrayList<>();
		Set<String> dropSet = new HashSet<>();
		long bytes = payloadBytes;
		int count = pending.size();
		for (Record r : pending.values())
		{
			if (r.createdMs < cutoff)
			{
				drop.add(r.eventId);
				dropSet.add(r.eventId);
				bytes -= r.payloadBytes;
				count--;
			}
		}
		for (Record r : pending.values())
		{
			if (count <= limits.maxRecords && bytes <= limits.maxBytes)
			{
				break;
			}
			if (dropSet.contains(r.eventId))
			{
				continue;
			}
			drop.add(r.eventId);
			dropSet.add(r.eventId);
			bytes -= r.payloadBytes;
			count--;
		}
		if (!drop.isEmpty())
		{
			tombstone(drop);
			counters.dropped.addAndGet(drop.size());
		}
	}

	static String evPayload(Record r)
	{
		return "{\"v\":1,\"k\":\"ev\",\"id\":\"" + r.eventId + "\",\"c\":" + r.createdMs + ",\"t\":\"" + r.type
			+ "\",\"e\":" + r.eventJson + "}";
	}

	private static boolean isJsonObject(String json)
	{
		try (JsonReader r = new JsonReader(new StringReader(json)))
		{
			if (r.peek() != JsonToken.BEGIN_OBJECT)
			{
				return false;
			}
			r.skipValue();
			return r.peek() == JsonToken.END_DOCUMENT;
		}
		catch (IOException | RuntimeException e)
		{
			return false;
		}
	}

	private static Set<String> shardIds(Path dir) throws IOException
	{
		Set<String> ids = new TreeSet<>();
		try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir))
		{
			for (Path p : ds)
			{
				Matcher m = SHARD_NAME.matcher(p.getFileName().toString());
				if (m.matches())
				{
					ids.add(m.group(1));
				}
			}
		}
		return ids;
	}

	private static Path lockPath(Path dir, String sid)
	{
		return dir.resolve("shard-" + sid + ".lock");
	}

	private static Locked lockOther(Path dir, String sid) throws IOException
	{
		return lock(lockPath(dir, sid), hasShardData(dir, sid));
	}

	private static boolean hasShardData(Path dir, String sid)
	{
		return Files.exists(dir.resolve("shard-" + sid + ".spl"))
			|| Files.exists(dir.resolve("shard-" + sid + ".spl.next"))
			|| Files.exists(dir.resolve("shard-" + sid + ".corrupt"));
	}

	static Locked lock(Path file) throws IOException
	{
		return lock(file, true);
	}

	static Locked lock(Path file, boolean create) throws IOException
	{
		FileChannel c;
		try
		{
			c = create ? open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
				: FileChannel.open(file, StandardOpenOption.WRITE);
		}
		catch (NoSuchFileException e)
		{
			return null;
		}
		try
		{
			FileLock l = c.tryLock();
			if (l == null)
			{
				c.close();
				return null;
			}
			return new Locked(file, c, l);
		}
		catch (OverlappingFileLockException e)
		{
			c.close();
			return null;
		}
		catch (IOException | RuntimeException e)
		{
			c.close();
			throw e;
		}
	}

	@AllArgsConstructor
	static final class Locked
	{
		private final Path file;
		private final FileChannel channel;
		private final FileLock lock;

		void close()
		{
			try
			{
				lock.release();
			}
			catch (IOException ignored)
			{
			}
			try
			{
				channel.close();
			}
			catch (IOException ignored)
			{
			}
		}

		void releaseAndDelete()
		{
			close();
			try
			{
				Files.deleteIfExists(file);
			}
			catch (IOException ignored)
			{
			}
		}
	}

	private static FileAttribute<?>[] fileAttrs()
	{
		return POSIX
			? new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
			: new FileAttribute<?>[0];
	}

	private static FileChannel open(Path p, OpenOption... options) throws IOException
	{
		Set<OpenOption> set = new HashSet<>(Arrays.asList(options));
		return FileChannel.open(p, set, fileAttrs());
	}

	static void createOwnerOnlyDirs(Path pluginData, Path target) throws IOException
	{
		Files.createDirectories(pluginData);
		Path rel = pluginData.relativize(target);
		Path cur = pluginData;
		for (Path part : rel)
		{
			cur = cur.resolve(part);
			if (Files.isDirectory(cur))
			{
				continue;
			}
			try
			{
				if (POSIX)
				{
					Files.createDirectory(cur, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
				}
				else
				{
					Files.createDirectory(cur);
				}
			}
			catch (FileAlreadyExistsException ignored)
			{
			}
		}
	}

	private static void forceDir(Path dir)
	{
		try (FileChannel d = FileChannel.open(dir, StandardOpenOption.READ))
		{
			d.force(true);
		}
		catch (IOException | RuntimeException ignored)
		{
		}
	}

	private static long writeFully(FileChannel c, ByteBuffer b, long pos) throws IOException
	{
		long written = 0;
		while (b.hasRemaining())
		{
			int n = pos < 0 ? c.write(b) : c.write(b, pos + written);
			written += n;
		}
		return written;
	}

	static String sha256Hex(String s)
	{
		return Hashing.sha256().hashString(s, StandardCharsets.UTF_8).toString();
	}

	private static String hex(byte[] b)
	{
		return BaseEncoding.base16().lowerCase().encode(b);
	}
}
