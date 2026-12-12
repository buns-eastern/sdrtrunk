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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The versions folder: one sub-folder per installed build (named by build id), current.txt naming the build the
 * launcher starts, and the launcher script that always starts that build.
 */
public class VersionsFolder
{
    private static final Logger mLog = LoggerFactory.getLogger(VersionsFolder.class);
    public static final String FOLDER_NAME = "versions";
    public static final String CURRENT_FILE = "current.txt";
    public static final String DOWNLOAD_FOLDER = ".download";
    public static final String LAUNCHER_WINDOWS = "start-sdrtrunk.bat";
    public static final String LAUNCHER_MAC = "start-sdrtrunk.command";
    public static final String LAUNCHER_LINUX = "start-sdrtrunk.sh";
    public static final int KEEP_COUNT = 3;
    private static final Pattern BUILD_ID = Pattern.compile("\\d{8}\\.\\d{4}");

    private final Path mRoot;

    public VersionsFolder(Path root)
    {
        mRoot = root;
    }

    public Path getRoot()
    {
        return mRoot;
    }

    /**
     * True for a yyyyMMdd.HHmm build id, the only names used for version folders.
     */
    public static boolean isValidId(String id)
    {
        return id != null && BUILD_ID.matcher(id).matches();
    }

    public Path getVersionPath(String id)
    {
        if(!isValidId(id))
        {
            throw new IllegalArgumentException("Invalid build id");
        }

        return mRoot.resolve(id);
    }

    public Path getDownloadFolder()
    {
        return mRoot.resolve(DOWNLOAD_FOLDER);
    }

    /**
     * True when the folder holds a complete install (a bin and a lib folder).
     */
    public static boolean isInstall(Path folder)
    {
        return folder != null && Files.isDirectory(folder.resolve("bin")) && Files.isDirectory(folder.resolve("lib"));
    }

    public boolean has(String id)
    {
        return isValidId(id) && isInstall(mRoot.resolve(id));
    }

    /**
     * Installed builds, newest first.
     */
    public List<String> getVersions()
    {
        List<String> versions = new ArrayList<>();

        if(Files.isDirectory(mRoot))
        {
            try(DirectoryStream<Path> stream = Files.newDirectoryStream(mRoot))
            {
                for(Path path : stream)
                {
                    String name = path.getFileName().toString();

                    if(isValidId(name) && isInstall(path))
                    {
                        versions.add(name);
                    }
                }
            }
            catch(IOException e)
            {
                mLog.warn("Couldn't list the versions folder", e);
            }
        }

        versions.sort(Comparator.reverseOrder());
        return versions;
    }

    /**
     * Build named in current.txt, if any.
     */
    public Optional<String> getCurrent()
    {
        Path file = mRoot.resolve(CURRENT_FILE);

        try
        {
            if(Files.isRegularFile(file))
            {
                String id = Files.readString(file, StandardCharsets.UTF_8).trim();

                if(isValidId(id))
                {
                    return Optional.of(id);
                }
            }
        }
        catch(IOException e)
        {
            mLog.warn("Couldn't read " + CURRENT_FILE, e);
        }

        return Optional.empty();
    }

    /**
     * Names the build that the launcher starts.
     */
    public void setCurrent(String id) throws IOException
    {
        if(!has(id))
        {
            throw new IOException("Version folder missing for " + id);
        }

        writeAtomically(mRoot.resolve(CURRENT_FILE), id + "\r\n");
    }

    /**
     * Writes (or rewrites) the launcher for this operating system and returns it.
     */
    public Path writeLauncher(UpdatePlatform.Os os) throws IOException
    {
        Files.createDirectories(mRoot);

        if(os == UpdatePlatform.Os.WINDOWS)
        {
            Path launcher = mRoot.resolve(LAUNCHER_WINDOWS);
            writeAtomically(launcher, windowsLauncher());
            return launcher;
        }

        Path launcher = mRoot.resolve(os == UpdatePlatform.Os.MAC ? LAUNCHER_MAC : LAUNCHER_LINUX);
        writeAtomically(launcher, unixLauncher());
        makeExecutable(launcher);
        return launcher;
    }

    public Path getLauncher(UpdatePlatform.Os os)
    {
        return mRoot.resolve(switch(os)
        {
            case WINDOWS -> LAUNCHER_WINDOWS;
            case MAC -> LAUNCHER_MAC;
            case LINUX -> LAUNCHER_LINUX;
        });
    }

    /**
     * Windows launcher.  Starts the build in current.txt, or the newest build when that one is missing.
     */
    static String windowsLauncher()
    {
        return String.join("\r\n",
            "@echo off",
            "rem Starts the SDRTrunk version named in current.txt.  Written by SDRTrunk; changes are replaced.",
            "setlocal",
            "set \"V=%~dp0\"",
            "set \"CUR=\"",
            "if exist \"%V%current.txt\" set /p CUR=<\"%V%current.txt\"",
            "if defined CUR set \"CUR=%CUR: =%\"",
            "if defined CUR if exist \"%V%%CUR%\\bin\\sdr-trunk.bat\" goto run",
            "set \"CUR=\"",
            "for /f \"delims=\" %%D in ('dir /b /ad /o-n \"%V%\" 2^>nul') do (",
            "  if not defined CUR if exist \"%V%%%D\\bin\\sdr-trunk.bat\" set \"CUR=%%D\"",
            ")",
            "if defined CUR goto run",
            "echo No SDRTrunk version was found in %V%",
            "pause",
            "exit /b 1",
            ":run",
            "cd /d \"%V%%CUR%\"",
            "call \"%V%%CUR%\\bin\\sdr-trunk.bat\" %*",
            "") ;
    }

    /**
     * Mac and Linux launcher.  Starts the build in current.txt, or the newest build when that one is missing.
     */
    static String unixLauncher()
    {
        return String.join("\n",
            "#!/bin/sh",
            "# Starts the SDRTrunk version named in current.txt.  Written by SDRTrunk; changes are replaced.",
            "V=\"$(cd \"$(dirname \"$0\")\" && pwd)\"",
            "CUR=\"$(head -n 1 \"$V/current.txt\" 2>/dev/null | tr -d '\\r\\n ')\"",
            "if [ -z \"$CUR\" ] || [ ! -x \"$V/$CUR/bin/sdr-trunk\" ]; then",
            "  CUR=\"$(ls -1 \"$V\" | grep -E '^[0-9]{8}\\.[0-9]{4}$' | sort -r | while read -r D; do " +
                "if [ -x \"$V/$D/bin/sdr-trunk\" ]; then echo \"$D\"; break; fi; done)\"",
            "fi",
            "if [ -z \"$CUR\" ]; then",
            "  echo \"No SDRTrunk version was found in $V\"",
            "  exit 1",
            "fi",
            "cd \"$V/$CUR\" && exec \"$V/$CUR/bin/sdr-trunk\" \"$@\"",
            "");
    }

    /**
     * Deletes the oldest builds so that at most KEEP_COUNT remain, never deleting a protected build (the running
     * one, the new one and the one in current.txt).  Also removes leftover download files.
     * @return deleted build ids
     */
    public List<String> prune(Set<String> protectedIds)
    {
        List<String> deleted = new ArrayList<>();
        List<String> versions = getVersions();
        Optional<String> current = getCurrent();
        int kept = 0;

        for(String id : versions)
        {
            boolean isProtected = protectedIds.contains(id) || current.map(id::equals).orElse(false);

            if(isProtected || kept < KEEP_COUNT)
            {
                kept++;
                continue;
            }

            try
            {
                deleteTree(mRoot.resolve(id));
                deleted.add(id);
                mLog.info("Removed old SDRTrunk version " + id);
            }
            catch(IOException e)
            {
                mLog.warn("Couldn't remove old SDRTrunk version " + id, e);
            }
        }

        clearDownloads();
        return deleted;
    }

    /**
     * Removes the download working folder.
     */
    public void clearDownloads()
    {
        try
        {
            deleteTree(getDownloadFolder());
        }
        catch(IOException e)
        {
            mLog.warn("Couldn't clear the update download folder", e);
        }
    }

    /**
     * Copies an install folder (for example the one running before the first update) into the versions folder.
     */
    public void copyInstall(Path source, String id) throws IOException
    {
        if(has(id) || !isInstall(source))
        {
            return;
        }

        Path staging = getDownloadFolder().resolve("copy-" + id);
        deleteTree(staging);
        Files.createDirectories(staging);

        Files.walkFileTree(source, new SimpleFileVisitor<>()
        {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException
            {
                Files.createDirectories(staging.resolve(source.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException
            {
                Files.copy(file, staging.resolve(source.relativize(file).toString()), StandardCopyOption.COPY_ATTRIBUTES,
                    LinkOption.NOFOLLOW_LINKS);
                return FileVisitResult.CONTINUE;
            }
        });

        move(staging, mRoot.resolve(id));
    }

    /**
     * Total size of the files in a folder.
     */
    public static long size(Path folder)
    {
        long[] total = new long[1];

        try
        {
            Files.walkFileTree(folder, new SimpleFileVisitor<>()
            {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                {
                    total[0] += attrs.size();
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc)
                {
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        catch(IOException e)
        {
            mLog.warn("Couldn't measure folder size", e);
        }

        return total[0];
    }

    /**
     * Moves a folder, atomically when the file system allows it.
     */
    static void move(Path from, Path to) throws IOException
    {
        try
        {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        }
        catch(IOException e)
        {
            Files.move(from, to);
        }
    }

    static void writeAtomically(Path file, String text) throws IOException
    {
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, text, StandardCharsets.UTF_8);

        try
        {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        catch(IOException e)
        {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    static void makeExecutable(Path file)
    {
        try
        {
            Set<PosixFilePermission> permissions = EnumSet.copyOf(Files.getPosixFilePermissions(file));
            permissions.add(PosixFilePermission.OWNER_EXECUTE);
            permissions.add(PosixFilePermission.GROUP_EXECUTE);
            permissions.add(PosixFilePermission.OTHERS_EXECUTE);
            Files.setPosixFilePermissions(file, permissions);
        }
        catch(UnsupportedOperationException | IOException e)
        {
            //Not a POSIX file system
        }
    }

    /**
     * Deletes a folder and everything in it.  Links are removed, never followed.
     */
    public static void deleteTree(Path folder) throws IOException
    {
        if(!Files.exists(folder, LinkOption.NOFOLLOW_LINKS))
        {
            return;
        }

        Files.walkFileTree(folder, new SimpleFileVisitor<>()
        {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException
            {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException
            {
                if(exc != null)
                {
                    throw exc;
                }

                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
