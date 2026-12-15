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

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the stream counter's age and longest-gap measurements.
 */
public class StreamCounterTest
{
    @Test
    void ageIsNeverNegative()
    {
        StreamCounter counter = new StreamCounter();
        assertEquals(-1, counter.getMillisecondsSinceLast(System.nanoTime()), "no buffer yet");

        long before = System.nanoTime();
        counter.add(10);
        assertEquals(0, counter.getMillisecondsSinceLast(before), "a buffer after the time was read is 0 ms ago");
    }

    @Test
    void gapInProgressAtResetIsCounted() throws InterruptedException
    {
        StreamCounter counter = new StreamCounter();
        counter.add(10);
        Thread.sleep(50);
        counter.resetMaxGap();
        Thread.sleep(50);
        counter.add(10);
        assertTrue(counter.getMaxGapNanos() >= 100_000_000L, "the whole gap is measured: " +
            counter.getMaxGapNanos());
    }
}
