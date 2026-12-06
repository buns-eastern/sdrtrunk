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

package io.github.dsheirer.gui.nowplaying;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Entries in the raw signal recording dialog
 */
public class RawSignalCaptureDialogTest
{
    @Test
    void parsesEntries()
    {
        assertEquals(450_012_500, RawSignalCaptureDialog.parseFrequency(" 450.0125 "));
        assertEquals(0, RawSignalCaptureDialog.parseFrequency("abc"));
        assertEquals(0, RawSignalCaptureDialog.parseFrequency("0.5"));
        assertEquals("450.0125", RawSignalCaptureDialog.formatMegahertz(450_012_500));
        assertEquals("851", RawSignalCaptureDialog.formatMegahertz(851_000_000));
        assertEquals(3, RawSignalCaptureDialog.parseCalls("3"));
        assertEquals(0, RawSignalCaptureDialog.parseCalls("0"));
        assertEquals(0, RawSignalCaptureDialog.parseCalls("1.5"));
    }
}
