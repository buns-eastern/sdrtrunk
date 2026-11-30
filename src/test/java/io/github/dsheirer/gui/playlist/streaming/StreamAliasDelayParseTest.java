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

package io.github.dsheirer.gui.playlist.streaming;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Delay (seconds) entry in the stream Aliases tab
 */
public class StreamAliasDelayParseTest
{
    @Test
    void parsesDelayEntries()
    {
        assertEquals(0, StreamAliasSelectionEditor.parseDelay(""));
        assertEquals(0, StreamAliasSelectionEditor.parseDelay(null));
        assertEquals(30, StreamAliasSelectionEditor.parseDelay(" 30 "));
        assertEquals(0, StreamAliasSelectionEditor.parseDelay("0"));
        assertNull(StreamAliasSelectionEditor.parseDelay("-5"));
        assertNull(StreamAliasSelectionEditor.parseDelay("abc"));
        assertNull(StreamAliasSelectionEditor.parseDelay("1.5"));
        assertNull(StreamAliasSelectionEditor.parseDelay("100000"));
    }
}
