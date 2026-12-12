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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Parsers for the small text files published with each nightly release.
 */
public final class ReleaseFiles
{
    private ReleaseFiles()
    {
    }

    /**
     * Build id and commit from build_info.txt (lines like "build id: 20261212.0100").
     */
    public record BuildInfo(String buildId, String commit)
    {
    }

    public static BuildInfo parseBuildInfo(String text)
    {
        String buildId = null;
        String commit = null;

        for(String line : lines(text))
        {
            int colon = line.indexOf(':');

            if(colon > 0)
            {
                String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String value = line.substring(colon + 1).trim();

                if(key.equals("build id"))
                {
                    buildId = value;
                }
                else if(key.equals("commit"))
                {
                    commit = value;
                }
            }
        }

        return new BuildInfo(buildId, commit);
    }

    /**
     * File name to lowercase SHA-256 hex from SHA256SUMS.txt (sha256sum output: hash, spaces, optional '*', name).
     */
    public static Map<String,String> parseChecksums(String text)
    {
        Map<String,String> sums = new TreeMap<>();

        for(String line : lines(text))
        {
            String[] parts = line.trim().split("\\s+", 2);

            if(parts.length == 2 && parts[0].matches("[0-9a-fA-F]{64}"))
            {
                String name = parts[1].startsWith("*") ? parts[1].substring(1) : parts[1];
                sums.put(name.trim(), parts[0].toLowerCase(Locale.ROOT));
            }
        }

        return sums;
    }

    /**
     * One commit from commits.txt (newest first, lines of full hash, space, subject).
     */
    public record Commit(String hash, String subject)
    {
    }

    public static List<Commit> parseCommits(String text)
    {
        List<Commit> commits = new ArrayList<>();

        for(String line : lines(text))
        {
            String[] parts = line.trim().split(" ", 2);

            if(parts.length == 2 && parts[0].matches("[0-9a-fA-F]{7,64}") && !parts[1].isBlank())
            {
                commits.add(new Commit(parts[0].toLowerCase(Locale.ROOT), parts[1].trim()));
            }
        }

        return commits;
    }

    /**
     * Subjects of the commits newer than the installed commit.  When the installed commit isn't known or isn't in
     * the list, the newest ones up to the fallback count.
     * @param commits newest first
     * @param installedCommit hash of the running build, or null
     * @param fallbackCount used when the installed commit isn't found
     */
    public static List<String> whatsNew(List<Commit> commits, String installedCommit, int fallbackCount)
    {
        List<String> subjects = new ArrayList<>();
        String installed = installedCommit == null ? "" : installedCommit.trim().toLowerCase(Locale.ROOT);
        boolean found = false;

        if(installed.length() >= 7)
        {
            for(Commit commit : commits)
            {
                if(commit.hash().startsWith(installed) || installed.startsWith(commit.hash()))
                {
                    found = true;
                    break;
                }

                subjects.add(commit.subject());
            }
        }

        if(!found)
        {
            subjects.clear();

            for(int x = 0; x < commits.size() && x < fallbackCount; x++)
            {
                subjects.add(commits.get(x).subject());
            }
        }

        return subjects;
    }

    /**
     * True when the remote build id is a newer yyyyMMdd.HHmm build than the local one.  A missing local id counts as
     * older.
     */
    public static boolean isNewer(String remoteId, String localId)
    {
        if(!VersionsFolder.isValidId(remoteId))
        {
            return false;
        }

        if(!VersionsFolder.isValidId(localId))
        {
            return true;
        }

        return remoteId.compareTo(localId) > 0;
    }

    private static List<String> lines(String text)
    {
        List<String> lines = new ArrayList<>();

        if(text != null)
        {
            for(String line : text.split("\\r?\\n"))
            {
                if(!line.isBlank())
                {
                    lines.add(line);
                }
            }
        }

        return lines;
    }
}
