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

package io.github.dsheirer.monitor;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Holds the most recent tuner sample stream fault (a stream that stopped, was restarted or went silent) so that the
 * USB / tuner error monitor can report it to its Uptime Kuma push monitor.  A tuner whose stream stops still shows as
 * Enabled, so without this the error monitor would not see it.
 */
public final class TunerStreamEvents
{
    /**
     * A stream fault.
     * @param timeMs when it happened (System.currentTimeMillis)
     * @param detail shown in the Kuma message
     */
    public record Event(long timeMs, String detail)
    {
    }

    private static final AtomicReference<Event> LAST = new AtomicReference<>();

    private TunerStreamEvents()
    {
    }

    /**
     * Records a stream fault.
     * @param detail for the Kuma message, starting with the tuner name
     */
    public static void report(String detail)
    {
        LAST.set(new Event(System.currentTimeMillis(), detail));
    }

    /**
     * Most recent stream fault, or null if none since startup.
     */
    public static Event getLast()
    {
        return LAST.get();
    }
}
