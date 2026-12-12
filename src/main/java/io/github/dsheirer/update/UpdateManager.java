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

import io.github.dsheirer.gui.SDRTrunk;
import io.github.dsheirer.properties.SystemProperties;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.jar.Manifest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Checks the nightly release for a newer build, downloads and installs it into the versions folder, and restarts
 * SDRTrunk through the versions folder launcher.  Nothing here runs unless the user asks for it.
 */
public class UpdateManager
{
    private static final Logger mLog = LoggerFactory.getLogger(UpdateManager.class);
    public static final String BUILD_INFO = "build_info.txt";
    public static final String CHECKSUMS = "SHA256SUMS.txt";
    public static final String COMMITS = "commits.txt";
    public static final long MINIMUM_FREE_SPACE = 500L * 1024 * 1024;
    public static final int WHATS_NEW_FALLBACK = 10;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration SMALL_FILE_TIMEOUT = Duration.ofSeconds(30);

    private final URI mReleaseBase;
    private final String mLocalId;
    private final String mLocalCommit;
    private final Path mRunningInstall;
    private final VersionsFolder mVersions;
    private final UpdatePlatform mPlatform;
    private final HttpClient mHttpClient;
    private long mStallSeconds = 60;

    /**
     * @param releaseBase URL of the release download folder, ending with '/', or null when unknown
     * @param localId build id of the running build, or null
     * @param localCommit commit of the running build, or null
     * @param runningInstall install folder of the running build (holds bin and lib), or null
     * @param versions folder
     * @param platform of this computer
     */
    public UpdateManager(URI releaseBase, String localId, String localCommit, Path runningInstall,
                         VersionsFolder versions, UpdatePlatform platform)
    {
        mReleaseBase = releaseBase;
        mLocalId = localId;
        mLocalCommit = localCommit;
        mRunningInstall = runningInstall;
        mVersions = versions;
        mPlatform = platform;
        mHttpClient = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    }

    /**
     * Update manager for the running application, using the release named in the jar manifest.
     */
    public static UpdateManager create()
    {
        Manifest manifest = SystemProperties.getManifest(SDRTrunk.class);
        String localId = manifestValue(manifest, "Build-Id");
        String localCommit = manifestValue(manifest, "Build-Commit");
        String repo = manifestValue(manifest, "Update-Repo");
        URI base = null;

        if(repo != null && repo.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))
        {
            base = URI.create("https://github.com/" + repo + "/releases/download/nightly/");
        }

        Path versions = SystemProperties.getInstance().getApplicationRootPath().resolve(VersionsFolder.FOLDER_NAME);
        return new UpdateManager(base, localId, localCommit, findRunningInstall(), new VersionsFolder(versions),
            UpdatePlatform.current());
    }

    private static String manifestValue(Manifest manifest, String name)
    {
        if(manifest == null)
        {
            return null;
        }

        String value = manifest.getMainAttributes().getValue(name);
        return (value == null || value.isBlank() || value.equals("unknown")) ? null : value.trim();
    }

    /**
     * Install folder of the running build: the parent of the lib folder holding the application jar.
     */
    static Path findRunningInstall()
    {
        try
        {
            Path jar = Path.of(SDRTrunk.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path lib = jar.getParent();

            if(lib != null && lib.getFileName() != null && lib.getFileName().toString().equals("lib"))
            {
                Path install = lib.getParent();

                if(VersionsFolder.isInstall(install))
                {
                    return install.toAbsolutePath().normalize();
                }
            }
        }
        catch(Exception e)
        {
            mLog.info("Couldn't find the running install folder - " + e.getMessage());
        }

        return null;
    }

    /**
     * Seconds without any downloaded data before the download is treated as stopped.  For tests.
     */
    void setStallSeconds(long seconds)
    {
        mStallSeconds = seconds;
    }

    public String getLocalId()
    {
        return mLocalId;
    }

    public VersionsFolder getVersions()
    {
        return mVersions;
    }

    public UpdatePlatform getPlatform()
    {
        return mPlatform;
    }

    /**
     * Build id of the running build when it runs from the versions folder, otherwise null.
     */
    public String getRunningVersionFolderId()
    {
        if(mRunningInstall != null && mRunningInstall.getParent() != null &&
            mRunningInstall.getParent().toAbsolutePath().normalize()
                .equals(mVersions.getRoot().toAbsolutePath().normalize()))
        {
            String name = mRunningInstall.getFileName().toString();
            return VersionsFolder.isValidId(name) ? name : null;
        }

        return null;
    }

    /**
     * Result of a check: the newest published build and what changed since the running build.
     */
    public record Release(String buildId, String commit, List<String> whatsNew, boolean newer)
    {
    }

    /**
     * Reads the newest published build.
     * @throws UpdateException NO_CONNECTION when the release can't be read
     */
    public Release check() throws UpdateException
    {
        if(mReleaseBase == null)
        {
            throw new UpdateException(UpdateException.Reason.NO_CONNECTION, "No update release is set for this build");
        }

        ReleaseFiles.BuildInfo info = ReleaseFiles.parseBuildInfo(fetchText(BUILD_INFO));

        if(!VersionsFolder.isValidId(info.buildId()))
        {
            throw new UpdateException(UpdateException.Reason.NO_CONNECTION, "The release has no valid build id");
        }

        boolean sameCode = info.commit() != null && mLocalCommit != null &&
            info.commit().equalsIgnoreCase(mLocalCommit);
        boolean newer = !sameCode && ReleaseFiles.isNewer(info.buildId(), mLocalId);
        List<String> whatsNew = List.of();

        if(newer)
        {
            try
            {
                whatsNew = ReleaseFiles.whatsNew(ReleaseFiles.parseCommits(fetchText(COMMITS)), mLocalCommit,
                    WHATS_NEW_FALLBACK);
            }
            catch(UpdateException e)
            {
                mLog.info("No change list for the update - " + e.getMessage());
            }
        }

        mLog.info("Update check: running [" + mLocalId + "] newest [" + info.buildId() + "] update available [" +
            newer + "] download [" + mPlatform.assetName() + "]");
        return new Release(info.buildId(), info.commit(), whatsNew, newer);
    }

    /**
     * Download progress.
     */
    public interface ProgressListener
    {
        void progress(long bytes, long total);
    }

    /**
     * Downloads, checks and installs the release into the versions folder and makes it the build the launcher
     * starts.  Nothing in the versions folder changes until the download has passed its checks.
     * @throws UpdateException with the reason to show the user
     * @throws CancellationException when cancelled
     */
    public void install(Release release, ProgressListener listener, BooleanSupplier cancelled)
        throws UpdateException
    {
        String id = release.buildId();

        try
        {
            Files.createDirectories(mVersions.getRoot());

            if(!mVersions.has(id))
            {
                download(id, listener, cancelled);
            }

            keepRunningBuild();
            mVersions.writeLauncher(mPlatform.os());
            mVersions.setCurrent(id);
        }
        catch(UpdateException | CancellationException e)
        {
            mVersions.clearDownloads();
            throw e;
        }
        catch(Exception e)
        {
            mVersions.clearDownloads();
            throw new UpdateException(UpdateException.Reason.DOWNLOAD_STOPPED, "Update failed - " + e.getMessage(), e);
        }

        Set<String> keep = new HashSet<>();
        keep.add(id);

        if(VersionsFolder.isValidId(mLocalId))
        {
            keep.add(mLocalId);
        }

        String runningFolder = getRunningVersionFolderId();

        if(runningFolder != null)
        {
            keep.add(runningFolder);
        }

        mVersions.prune(keep);
        mLog.info("Installed SDRTrunk version " + id);
    }

    private void download(String id, ProgressListener listener, BooleanSupplier cancelled)
        throws UpdateException, IOException
    {
        String asset = mPlatform.assetName();
        String expected = ReleaseFiles.parseChecksums(fetchText(CHECKSUMS)).get(asset);

        if(expected == null)
        {
            throw new UpdateException(UpdateException.Reason.CHECK_FAILED, "No checksum published for " + asset);
        }

        Path downloads = mVersions.getDownloadFolder();
        VersionsFolder.deleteTree(downloads);
        Files.createDirectories(downloads);
        Path part = downloads.resolve(asset + ".part");

        HttpResponse<InputStream> response = send(HttpRequest.newBuilder(mReleaseBase.resolve(asset))
            .header("User-Agent", "sdrtrunk-updater").timeout(Duration.ofSeconds(mStallSeconds)).GET().build(), HttpResponse.BodyHandlers.ofInputStream(),
            UpdateException.Reason.DOWNLOAD_STOPPED);

        long total = response.headers().firstValueAsLong("Content-Length").orElse(-1);

        try
        {
            checkFreeSpace(total);
        }
        catch(UpdateException e)
        {
            response.body().close();
            throw e;
        }

        MessageDigest digest;

        try
        {
            digest = MessageDigest.getInstance("SHA-256");
        }
        catch(NoSuchAlgorithmException e)
        {
            throw new UpdateException(UpdateException.Reason.CHECK_FAILED, "SHA-256 unavailable", e);
        }

        AtomicLong lastProgress = new AtomicLong(System.nanoTime());
        AtomicBoolean stalled = new AtomicBoolean();
        ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "sdrtrunk update download watchdog");
            thread.setDaemon(true);
            return thread;
        });
        long bytes = 0;

        try(InputStream in = response.body(); OutputStream out = Files.newOutputStream(part))
        {
            watchdog.scheduleAtFixedRate(() -> {
                long idle = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - lastProgress.get());

                if(idle >= mStallSeconds || cancelled.getAsBoolean())
                {
                    stalled.set(idle >= mStallSeconds);

                    try
                    {
                        in.close();
                    }
                    catch(IOException e)
                    {
                        //Closing only to unblock the read
                    }
                }
            }, 1, 1, TimeUnit.SECONDS);

            byte[] buffer = new byte[64 * 1024];
            int read;

            while((read = in.read(buffer)) != -1)
            {
                if(cancelled.getAsBoolean())
                {
                    throw new CancellationException();
                }

                out.write(buffer, 0, read);
                digest.update(buffer, 0, read);
                bytes += read;
                lastProgress.set(System.nanoTime());
                listener.progress(bytes, total);
            }
        }
        catch(IOException e)
        {
            if(cancelled.getAsBoolean())
            {
                throw new CancellationException();
            }

            throw new UpdateException(UpdateException.Reason.DOWNLOAD_STOPPED, (stalled.get() ? "Download stalled" :
                "Download failed") + " after " + bytes + " bytes - " + e.getMessage(), e);
        }
        finally
        {
            watchdog.shutdownNow();
        }

        if(cancelled.getAsBoolean())
        {
            throw new CancellationException();
        }

        if(total > 0 && bytes != total)
        {
            throw new UpdateException(UpdateException.Reason.DOWNLOAD_STOPPED, "Download ended at " + bytes + " of " +
                total + " bytes");
        }

        String actual = HexFormat.of().formatHex(digest.digest());

        if(!actual.equalsIgnoreCase(expected))
        {
            throw new UpdateException(UpdateException.Reason.CHECK_FAILED, "Checksum mismatch for " + asset);
        }

        Path install = ReleaseZip.extract(part, downloads.resolve("extract-" + id), cancelled);
        Files.deleteIfExists(part);
        VersionsFolder.move(install, mVersions.getVersionPath(id));
    }

    /**
     * Copies the running build into the versions folder the first time, so that it can be picked again later.
     */
    private void keepRunningBuild()
    {
        if(mRunningInstall == null || !VersionsFolder.isValidId(mLocalId) || getRunningVersionFolderId() != null ||
            mVersions.has(mLocalId))
        {
            return;
        }

        try
        {
            mVersions.copyInstall(mRunningInstall, mLocalId);
            mLog.info("Saved the running SDRTrunk version " + mLocalId + " to the versions folder");
        }
        catch(IOException e)
        {
            mLog.warn("Couldn't save the running SDRTrunk version to the versions folder", e);

            try
            {
                VersionsFolder.deleteTree(mVersions.getDownloadFolder().resolve("copy-" + mLocalId));
            }
            catch(IOException ignored)
            {
                //Cleared again by the prune step
            }
        }
    }

    private void checkFreeSpace(long downloadSize) throws UpdateException
    {
        long needed = Math.max(MINIMUM_FREE_SPACE, downloadSize > 0 ? downloadSize * 4 : 0);

        if(mRunningInstall != null && getRunningVersionFolderId() == null && VersionsFolder.isValidId(mLocalId) &&
            !mVersions.has(mLocalId))
        {
            needed += VersionsFolder.size(mRunningInstall);
        }

        try
        {
            long usable = Files.getFileStore(mVersions.getRoot()).getUsableSpace();

            if(usable < needed)
            {
                throw new UpdateException(UpdateException.Reason.DISK_SPACE, "Free space " + usable + " bytes, need " +
                    needed);
            }
        }
        catch(IOException e)
        {
            mLog.warn("Couldn't read free disk space", e);
        }
    }

    /**
     * Makes the build the one the launcher starts.
     */
    public void select(String id) throws IOException
    {
        mVersions.writeLauncher(mPlatform.os());
        mVersions.setCurrent(id);
    }

    /**
     * Starts a helper that waits for this process to end and then runs the versions folder launcher.  The caller
     * closes the application afterwards.
     */
    public void startRestartHelper() throws IOException
    {
        Path launcher = mVersions.writeLauncher(mPlatform.os());
        long pid = ProcessHandle.current().pid();
        ProcessBuilder builder;

        if(mPlatform.os() == UpdatePlatform.Os.WINDOWS)
        {
            Path helper = mVersions.getRoot().resolve("restart-sdrtrunk.bat");
            VersionsFolder.writeAtomically(helper, windowsRestartHelper(pid, launcher));
            builder = new ProcessBuilder("cmd.exe", "/c", helper.toString());
            builder.redirectInput(new File("NUL"));
        }
        else
        {
            builder = new ProcessBuilder("/bin/sh", "-c", unixRestartCommand(pid, launcher));
            builder.redirectInput(new File("/dev/null"));
        }

        builder.directory(mVersions.getRoot().toFile());
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.start();
        mLog.info("Restarting SDRTrunk through " + launcher);
    }

    static String windowsRestartHelper(long pid, Path launcher)
    {
        return String.join("\r\n",
            "@echo off",
            "rem Waits for SDRTrunk to close, then starts it again.  Written by SDRTrunk.",
            ":wait",
            "tasklist /FI \"PID eq " + pid + "\" /NH 2>nul | find \" " + pid + " \" >nul",
            "if errorlevel 1 goto start",
            "ping -n 2 127.0.0.1 >nul",
            "goto wait",
            ":start",
            "start \"SDRTrunk\" /D \"" + launcher.getParent() + "\" \"" + launcher + "\"",
            "");
    }

    static String unixRestartCommand(long pid, Path launcher)
    {
        String inner = "while kill -0 " + pid + " 2>/dev/null; do sleep 1; done; exec " + quote(launcher.toString());
        return "nohup /bin/sh -c " + quote(inner) + " </dev/null >/dev/null 2>&1 &";
    }

    /**
     * Single-quotes a value for /bin/sh.
     */
    static String quote(String value)
    {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private String fetchText(String name) throws UpdateException
    {
        HttpRequest request = HttpRequest.newBuilder(mReleaseBase.resolve(name))
            .header("User-Agent", "sdrtrunk-updater")
            .timeout(SMALL_FILE_TIMEOUT)
            .GET().build();
        HttpResponse<byte[]> response = send(request, HttpResponse.BodyHandlers.ofByteArray(),
            UpdateException.Reason.NO_CONNECTION);
        byte[] body = response.body();

        if(body.length > 1024 * 1024)
        {
            throw new UpdateException(UpdateException.Reason.NO_CONNECTION, name + " is too large");
        }

        return new String(body, StandardCharsets.UTF_8);
    }

    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler,
                                     UpdateException.Reason reason) throws UpdateException
    {
        try
        {
            HttpResponse<T> response = mHttpClient.send(request, handler);

            if(response.statusCode() != 200)
            {
                if(response.body() instanceof InputStream stream)
                {
                    stream.close();
                }

                throw new UpdateException(reason, "HTTP " + response.statusCode() + " for " +
                    request.uri().getPath());
            }

            return response;
        }
        catch(InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        }
        catch(UpdateException e)
        {
            throw e;
        }
        catch(Exception e)
        {
            throw new UpdateException(reason, "Couldn't reach " + request.uri().getHost() + " - " + e, e);
        }
    }
}
