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
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

/**
 * Unzips a release zip, keeping the Unix file permissions stored in the zip so the launch scripts and the bundled
 * Java stay executable on Mac and Linux.
 */
public final class ReleaseZip
{
    private ReleaseZip()
    {
    }

    /**
     * Extracts the zip into an empty folder and returns the install folder inside it (the folder holding bin and lib).
     * @throws UpdateException CHECK_FAILED when the zip has unsafe paths or holds no install
     * @throws IOException on read or write errors
     * @throws java.util.concurrent.CancellationException when cancelled
     */
    public static Path extract(Path zip, Path target, BooleanSupplier cancelled) throws UpdateException, IOException
    {
        Files.createDirectories(target);
        Path root = target.toAbsolutePath().normalize();
        boolean posix = supportsPosix(root);

        try(ZipFile zipFile = ZipFile.builder().setPath(zip).get())
        {
            for(ZipArchiveEntry entry : Collections.list(zipFile.getEntries()))
            {
                if(cancelled.getAsBoolean())
                {
                    throw new java.util.concurrent.CancellationException();
                }

                Path out = root.resolve(entry.getName()).normalize();

                if(!out.startsWith(root) || out.equals(root))
                {
                    if(out.equals(root) && entry.isDirectory())
                    {
                        continue;
                    }

                    throw new UpdateException(UpdateException.Reason.CHECK_FAILED, "Unsafe path in zip: " +
                        entry.getName());
                }

                if(entry.isDirectory())
                {
                    Files.createDirectories(out);
                    continue;
                }

                Files.createDirectories(out.getParent());

                if(entry.isUnixSymlink())
                {
                    String link = zipFile.getUnixSymlink(entry);

                    if(posix && link != null && out.getParent().resolve(link).normalize().startsWith(root))
                    {
                        Files.createSymbolicLink(out, Path.of(link));
                        continue;
                    }

                    throw new UpdateException(UpdateException.Reason.CHECK_FAILED, "Unsupported link in zip: " +
                        entry.getName());
                }

                try(InputStream in = zipFile.getInputStream(entry))
                {
                    Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
                }

                if(posix && entry.getPlatform() == ZipArchiveEntry.PLATFORM_UNIX)
                {
                    Files.setPosixFilePermissions(out, permissions(entry.getUnixMode()));
                }
            }
        }

        return findInstall(root);
    }

    /**
     * The install folder: the extract folder itself, or its single sub-folder holding bin and lib.
     */
    static Path findInstall(Path root) throws UpdateException, IOException
    {
        if(VersionsFolder.isInstall(root))
        {
            return root;
        }

        List<Path> installs = new ArrayList<>();

        try(DirectoryStream<Path> stream = Files.newDirectoryStream(root))
        {
            for(Path path : stream)
            {
                if(Files.isDirectory(path) && VersionsFolder.isInstall(path))
                {
                    installs.add(path);
                }
            }
        }

        if(installs.size() != 1)
        {
            throw new UpdateException(UpdateException.Reason.CHECK_FAILED, "Zip doesn't hold one SDRTrunk install");
        }

        return installs.getFirst();
    }

    static Set<PosixFilePermission> permissions(int mode)
    {
        Set<PosixFilePermission> permissions = EnumSet.noneOf(PosixFilePermission.class);
        PosixFilePermission[] order = {
            PosixFilePermission.OTHERS_EXECUTE, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_READ,
            PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_READ,
            PosixFilePermission.OWNER_EXECUTE, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_READ};

        for(int bit = 0; bit < order.length; bit++)
        {
            if((mode & (1 << bit)) != 0)
            {
                permissions.add(order[bit]);
            }
        }

        //Never leave a file the user can't read or replace
        permissions.add(PosixFilePermission.OWNER_READ);
        permissions.add(PosixFilePermission.OWNER_WRITE);
        return permissions;
    }

    private static boolean supportsPosix(Path path)
    {
        return path.getFileSystem().supportedFileAttributeViews().contains("posix");
    }
}
