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

import java.util.Locale;

/**
 * Operating system and processor of this computer, and the name of the release zip built for them.
 */
public record UpdatePlatform(Os os, String arch)
{
    public enum Os
    {
        WINDOWS("windows"),
        MAC("osx"),
        LINUX("linux");

        private final String mAssetLabel;

        Os(String assetLabel)
        {
            mAssetLabel = assetLabel;
        }

        public String getAssetLabel()
        {
            return mAssetLabel;
        }
    }

    /**
     * Platform of the running JVM.
     */
    public static UpdatePlatform current()
    {
        return of(System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
    }

    /**
     * Platform from the os.name and os.arch system property values.
     */
    public static UpdatePlatform of(String osName, String osArch)
    {
        String name = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        Os os;

        if(name.contains("win"))
        {
            os = Os.WINDOWS;
        }
        else if(name.contains("mac") || name.contains("darwin"))
        {
            os = Os.MAC;
        }
        else
        {
            os = Os.LINUX;
        }

        String a = osArch == null ? "" : osArch.toLowerCase(Locale.ROOT);
        String arch = (a.equals("aarch64") || a.equals("arm64")) ? "aarch64" : "x86_64";
        return new UpdatePlatform(os, arch);
    }

    /**
     * Name of the release zip for this platform.
     */
    public String assetName()
    {
        return "sdr-trunk-" + os.getAssetLabel() + "-" + arch + "-vnightly.zip";
    }
}
