/*
 * *****************************************************************************
 * Copyright (C) 2014-2026 Dennis Sheirer
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>
 * ****************************************************************************
 */

package io.github.dsheirer.update;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class UpdateManagerTest
{
    private static final String NEW_ID = "20261212.0100";
    private static final String OLD_ID = "20261210.1500";
    private static final String NEW_COMMIT = "c".repeat(40);
    private static final String OLD_COMMIT = "a".repeat(40);

    @TempDir
    Path mTemp;

    private HttpServer mServer;
    private final Map<String,byte[]> mFiles = new ConcurrentHashMap<>();
    private final Map<String,Long> mDeclaredLength = new ConcurrentHashMap<>();
    private URI mBase;
    private final UpdatePlatform mPlatform = UpdatePlatform.of("Linux", "amd64");

    @BeforeEach
    public void start() throws IOException
    {
        mServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        //Release downloads redirect to a storage host, like GitHub does
        mServer.createContext("/releases/", exchange -> {
            String name = exchange.getRequestURI().getPath().substring("/releases/".length());
            exchange.getResponseHeaders().add("Location", "/storage/" + name);
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        mServer.createContext("/storage/", exchange -> {
            String name = exchange.getRequestURI().getPath().substring("/storage/".length());
            byte[] body = mFiles.get(name);

            if(body == null)
            {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }

            long length = mDeclaredLength.getOrDefault(name, (long)body.length);
            exchange.sendResponseHeaders(200, length);

            try(OutputStream out = exchange.getResponseBody())
            {
                out.write(body);
                out.flush();
            }
            catch(IOException e)
            {
                //Short body
            }

            exchange.close();
        });
        mServer.start();
        mBase = URI.create("http://127.0.0.1:" + mServer.getAddress().getPort() + "/releases/");
    }

    @AfterEach
    public void stop()
    {
        mServer.stop(0);
    }

    private void publish(byte[] zip, String checksum)
    {
        mFiles.put("build_info.txt", ("ref: refs/heads/master \ncommit: " + NEW_COMMIT + "\nbuild: x\nbuild id: " +
            NEW_ID + "\n").getBytes(StandardCharsets.UTF_8));
        mFiles.put("commits.txt", (NEW_COMMIT + " Newest change\n" + "b".repeat(40) + " Middle change\n" + OLD_COMMIT +
            " Installed change\n").getBytes(StandardCharsets.UTF_8));
        mFiles.put(mPlatform.assetName(), zip);
        mFiles.put("SHA256SUMS.txt", (checksum + "  " + mPlatform.assetName() + "\n" + "0".repeat(64) +
            "  other.zip\n").getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] bytes) throws Exception
    {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    static byte[] releaseZip(String top) throws IOException
    {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        try(ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bytes))
        {
            addDir(zip, top + "/");
            addDir(zip, top + "/bin/");
            addDir(zip, top + "/lib/");
            addFile(zip, top + "/bin/sdr-trunk", "#!/bin/sh\necho started \"$(pwd)\"\n", 0755);
            addFile(zip, top + "/bin/sdr-trunk.bat", "@echo off\r\n", 0644);
            addFile(zip, top + "/lib/sdr-trunk.jar", "jar", 0644);
        }

        return bytes.toByteArray();
    }

    private static void addDir(ZipArchiveOutputStream zip, String name) throws IOException
    {
        ZipArchiveEntry entry = new ZipArchiveEntry(name);
        entry.setUnixMode(040755);
        zip.putArchiveEntry(entry);
        zip.closeArchiveEntry();
    }

    private static void addFile(ZipArchiveOutputStream zip, String name, String text, int mode) throws IOException
    {
        ZipArchiveEntry entry = new ZipArchiveEntry(name);
        entry.setUnixMode(0100000 | mode);
        zip.putArchiveEntry(entry);
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeArchiveEntry();
    }

    private Path runningInstall() throws IOException
    {
        Path install = mTemp.resolve("dated").resolve("sdr-trunk-linux-x86_64-vnightly");
        Files.createDirectories(install.resolve("bin"));
        Files.createDirectories(install.resolve("lib"));
        Files.writeString(install.resolve("bin/sdr-trunk"), "#!/bin/sh\n");
        Files.writeString(install.resolve("lib/sdr-trunk.jar"), "old");
        return install;
    }

    private UpdateManager manager(Path running)
    {
        return new UpdateManager(mBase, OLD_ID, OLD_COMMIT, running, new VersionsFolder(mTemp.resolve("versions")),
            mPlatform);
    }

    @Test
    public void checkFindsNewerBuildAndWhatsNew() throws Exception
    {
        byte[] zip = releaseZip("sdr-trunk-linux-x86_64-vnightly");
        publish(zip, sha256(zip));
        UpdateManager.Release release = manager(null).check();
        assertTrue(release.newer());
        assertEquals(NEW_ID, release.buildId());
        assertEquals(List.of("Newest change", "Middle change"), release.whatsNew());
    }

    @Test
    public void checkSameCommitIsUpToDate() throws Exception
    {
        byte[] zip = releaseZip("x");
        publish(zip, sha256(zip));
        UpdateManager manager = new UpdateManager(mBase, OLD_ID, NEW_COMMIT, null,
            new VersionsFolder(mTemp.resolve("versions")), mPlatform);
        assertFalse(manager.check().newer());
    }

    @Test
    public void checkWithNothingPublishedIsNoConnection()
    {
        UpdateException e = assertThrows(UpdateException.class, () -> manager(null).check());
        assertEquals(UpdateException.Reason.NO_CONNECTION, e.getReason());
    }

    @Test
    public void checkWithServerDownIsNoConnection()
    {
        mServer.stop(0);
        UpdateException e = assertThrows(UpdateException.class, () -> manager(null).check());
        assertEquals(UpdateException.Reason.NO_CONNECTION, e.getReason());
    }

    @Test
    public void checkWithNoRepositoryIsNoConnection()
    {
        UpdateManager manager = new UpdateManager(null, OLD_ID, OLD_COMMIT, null,
            new VersionsFolder(mTemp.resolve("versions")), mPlatform);
        UpdateException e = assertThrows(UpdateException.class, manager::check);
        assertEquals(UpdateException.Reason.NO_CONNECTION, e.getReason());
    }

    @Test
    public void installUnpacksSavesRunningBuildAndStartsFromLauncher() throws Exception
    {
        byte[] zip = releaseZip("sdr-trunk-linux-x86_64-vnightly");
        publish(zip, sha256(zip));
        UpdateManager manager = manager(runningInstall());
        long[] last = new long[2];
        manager.install(manager.check(), (bytes, total) -> {
            last[0] = bytes;
            last[1] = total;
        }, () -> false);

        VersionsFolder versions = manager.getVersions();
        assertEquals(List.of(NEW_ID, OLD_ID), versions.getVersions());
        assertEquals(NEW_ID, versions.getCurrent().orElseThrow());
        assertEquals(zip.length, last[0]);
        assertEquals(zip.length, last[1]);
        assertFalse(Files.exists(versions.getDownloadFolder()));
        assertEquals("old", Files.readString(versions.getVersionPath(OLD_ID).resolve("lib/sdr-trunk.jar")));

        Path script = versions.getVersionPath(NEW_ID).resolve("bin/sdr-trunk");
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(script);
        assertTrue(permissions.contains(PosixFilePermission.OWNER_EXECUTE));
        assertFalse(Files.getPosixFilePermissions(script.resolveSibling("sdr-trunk.bat"))
            .contains(PosixFilePermission.OWNER_EXECUTE));

        //The launcher starts the build in current.txt from inside its folder
        Path launcher = versions.getLauncher(UpdatePlatform.Os.LINUX);
        assertTrue(Files.isExecutable(launcher));
        assertEquals("started " + versions.getVersionPath(NEW_ID).toRealPath(), run(launcher));

        //and the newest one when current.txt names a missing build
        Files.writeString(versions.getRoot().resolve(VersionsFolder.CURRENT_FILE), "20200101.0000\n");
        assertEquals("started " + versions.getVersionPath(NEW_ID).toRealPath(), run(launcher));
    }

    private static String run(Path launcher) throws Exception
    {
        Process process = new ProcessBuilder(launcher.toString()).redirectErrorStream(true).start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
    }

    @Test
    public void badChecksumChangesNothing() throws Exception
    {
        byte[] zip = releaseZip("sdr-trunk-linux-x86_64-vnightly");
        publish(zip, "f".repeat(64));
        UpdateManager manager = manager(null);
        UpdateException e = assertThrows(UpdateException.class,
            () -> manager.install(manager.check(), (b, t) -> {}, () -> false));
        assertEquals(UpdateException.Reason.CHECK_FAILED, e.getReason());
        assertEquals(List.of(), manager.getVersions().getVersions());
        assertTrue(manager.getVersions().getCurrent().isEmpty());
        assertFalse(Files.exists(manager.getVersions().getDownloadFolder()));
    }

    @Test
    public void missingChecksumFails() throws Exception
    {
        byte[] zip = releaseZip("sdr-trunk-linux-x86_64-vnightly");
        publish(zip, sha256(zip));
        mFiles.put("SHA256SUMS.txt", ("0".repeat(64) + "  other.zip\n").getBytes(StandardCharsets.UTF_8));
        UpdateManager manager = manager(null);
        UpdateException e = assertThrows(UpdateException.class,
            () -> manager.install(manager.check(), (b, t) -> {}, () -> false));
        assertEquals(UpdateException.Reason.CHECK_FAILED, e.getReason());
    }

    @Test
    public void shortDownloadIsDownloadStopped() throws Exception
    {
        byte[] zip = releaseZip("sdr-trunk-linux-x86_64-vnightly");
        publish(zip, sha256(zip));
        mDeclaredLength.put(mPlatform.assetName(), (long)zip.length + 5000);
        UpdateManager manager = manager(null);
        manager.setStallSeconds(3);
        UpdateException e = assertThrows(UpdateException.class,
            () -> manager.install(manager.check(), (b, t) -> {}, () -> false));
        assertEquals(UpdateException.Reason.DOWNLOAD_STOPPED, e.getReason());
        assertEquals(List.of(), manager.getVersions().getVersions());
    }

    @Test
    public void stalledDownloadIsDownloadStopped() throws Exception
    {
        byte[] zip = releaseZip("sdr-trunk-linux-x86_64-vnightly");
        publish(zip, sha256(zip));
        mServer.createContext("/storage/" + mPlatform.assetName(), exchange -> {
            exchange.sendResponseHeaders(200, zip.length);
            OutputStream out = exchange.getResponseBody();
            out.write(zip, 0, 100);
            out.flush();
            //Never sends the rest and never closes
        });
        UpdateManager manager = manager(null);
        manager.setStallSeconds(3);
        UpdateManager.Release release = manager.check();
        long start = System.nanoTime();
        UpdateException e = assertThrows(UpdateException.class,
            () -> manager.install(release, (b, t) -> {}, () -> false));
        assertEquals(UpdateException.Reason.DOWNLOAD_STOPPED, e.getReason());
        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 20);
        assertEquals(List.of(), manager.getVersions().getVersions());
    }

    @Test
    public void noHeadersIsDownloadStopped() throws Exception
    {
        byte[] zip = releaseZip("sdr-trunk-linux-x86_64-vnightly");
        publish(zip, sha256(zip));
        mServer.createContext("/storage/" + mPlatform.assetName(), exchange -> {
            //Never answers
        });
        UpdateManager manager = manager(null);
        manager.setStallSeconds(3);
        UpdateManager.Release release = manager.check();
        UpdateException e = assertThrows(UpdateException.class,
            () -> manager.install(release, (b, t) -> {}, () -> false));
        assertEquals(UpdateException.Reason.DOWNLOAD_STOPPED, e.getReason());
    }

    @Test
    public void unsafeZipFailsCheck() throws Exception
    {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        try(ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bytes))
        {
            addFile(zip, "../escape.txt", "x", 0644);
        }

        byte[] zip = bytes.toByteArray();
        publish(zip, sha256(zip));
        UpdateManager manager = manager(null);
        UpdateException e = assertThrows(UpdateException.class,
            () -> manager.install(manager.check(), (b, t) -> {}, () -> false));
        assertEquals(UpdateException.Reason.CHECK_FAILED, e.getReason());
        assertFalse(Files.exists(mTemp.resolve("versions").resolve("escape.txt")));
        assertFalse(Files.exists(mTemp.resolve("escape.txt")));
    }

    @Test
    public void cancelChangesNothing() throws Exception
    {
        byte[] zip = releaseZip("sdr-trunk-linux-x86_64-vnightly");
        publish(zip, sha256(zip));
        UpdateManager manager = manager(null);
        UpdateManager.Release release = manager.check();
        assertThrows(CancellationException.class, () -> manager.install(release, (b, t) -> {}, () -> true));
        assertEquals(List.of(), manager.getVersions().getVersions());
        assertTrue(manager.getVersions().getCurrent().isEmpty());
    }

    @Test
    public void pruneKeepsThreeNewestAndProtected() throws Exception
    {
        VersionsFolder versions = new VersionsFolder(mTemp.resolve("versions"));

        for(String id : List.of("20261201.0000", "20261202.0000", "20261203.0000", "20261204.0000", "20261205.0000"))
        {
            Files.createDirectories(versions.getVersionPath(id).resolve("bin"));
            Files.createDirectories(versions.getVersionPath(id).resolve("lib"));
        }

        versions.setCurrent("20261205.0000");
        List<String> deleted = versions.prune(Set.of("20261201.0000"));
        assertEquals(List.of("20261202.0000"), deleted);
        assertEquals(List.of("20261205.0000", "20261204.0000", "20261203.0000", "20261201.0000"),
            versions.getVersions());

        versions.prune(Set.of());
        assertEquals(List.of("20261205.0000", "20261204.0000", "20261203.0000"), versions.getVersions());
    }

    @Test
    public void runningFromVersionsFolderIsDetected() throws Exception
    {
        VersionsFolder versions = new VersionsFolder(mTemp.resolve("versions"));
        Path install = versions.getVersionPath(OLD_ID);
        Files.createDirectories(install.resolve("bin"));
        Files.createDirectories(install.resolve("lib"));
        UpdateManager manager = new UpdateManager(mBase, OLD_ID, OLD_COMMIT, install, versions, mPlatform);
        assertEquals(OLD_ID, manager.getRunningVersionFolderId());
        assertNull(manager(runningInstall()).getRunningVersionFolderId());
    }

    @Test
    public void parsers()
    {
        ReleaseFiles.BuildInfo info = ReleaseFiles.parseBuildInfo("ref: refs/heads/master \r\ncommit: abc\r\n" +
            "build: 2026-12-12T07:00:00Z\r\nbuild id: 20261212.0100\r\n");
        assertEquals("20261212.0100", info.buildId());
        assertEquals("abc", info.commit());
        assertEquals("ab".repeat(32), ReleaseFiles.parseChecksums("AB".repeat(32) + " *a.zip\n").get("a.zip"));
        assertTrue(ReleaseFiles.isNewer("20261212.0100", "20261210.1500"));
        assertFalse(ReleaseFiles.isNewer("20261210.1500", "20261210.1500"));
        assertTrue(ReleaseFiles.isNewer("20261212.0100", null));
        assertFalse(ReleaseFiles.isNewer("garbage", null));
        assertFalse(VersionsFolder.isValidId("../20261212.0100"));

        List<ReleaseFiles.Commit> commits = ReleaseFiles.parseCommits("1111111 one\n2222222 two\n3333333 three\n");
        assertEquals(List.of("one", "two"), ReleaseFiles.whatsNew(commits, "3333333aaaa", 10));
        assertEquals(List.of("one", "two"), ReleaseFiles.whatsNew(commits, null, 2));
        assertEquals(List.of("one"), ReleaseFiles.whatsNew(commits, "9999999", 1));
    }

    @Test
    public void platforms()
    {
        assertEquals("sdr-trunk-windows-x86_64-vnightly.zip", UpdatePlatform.of("Windows 11", "amd64").assetName());
        assertEquals("sdr-trunk-osx-aarch64-vnightly.zip", UpdatePlatform.of("Mac OS X", "aarch64").assetName());
        assertEquals("sdr-trunk-osx-x86_64-vnightly.zip", UpdatePlatform.of("Mac OS X", "x86_64").assetName());
        assertEquals("sdr-trunk-linux-aarch64-vnightly.zip", UpdatePlatform.of("Linux", "arm64").assetName());
    }

    @Test
    public void restartScripts()
    {
        String helper = UpdateManager.windowsRestartHelper(4321, Path.of("/v/start-sdrtrunk.bat"));
        assertTrue(helper.contains("PID eq 4321"));
        assertTrue(helper.contains("find \" 4321 \""));
        assertEquals("'it'\\''s'", UpdateManager.quote("it's"));
        assertTrue(UpdateManager.unixRestartCommand(55, Path.of("/a b/start-sdrtrunk.sh"))
            .contains("kill -0 55"));
    }

    @Test
    public void unixRestartHelperWaitsThenLaunches() throws Exception
    {
        Path marker = mTemp.resolve("marker.txt");
        Path launcher = mTemp.resolve("dir with space").resolve("launch.sh");
        Files.createDirectories(launcher.getParent());
        Files.writeString(launcher, "#!/bin/sh\necho done > '" + marker + "'\n");
        VersionsFolder.makeExecutable(launcher);
        Process sleeper = new ProcessBuilder("sleep", "2").start();
        new ProcessBuilder("/bin/sh", "-c", UpdateManager.unixRestartCommand(sleeper.pid(), launcher)).start()
            .waitFor(5, TimeUnit.SECONDS);
        Thread.sleep(500);
        assertFalse(Files.exists(marker));
        sleeper.waitFor(5, TimeUnit.SECONDS);

        for(int x = 0; x < 50 && !Files.exists(marker); x++)
        {
            Thread.sleep(100);
        }

        assertTrue(Files.exists(marker));
    }
}
