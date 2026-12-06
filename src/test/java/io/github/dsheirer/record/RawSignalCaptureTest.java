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

package io.github.dsheirer.record;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Manual raw signal capture requests
 */
public class RawSignalCaptureTest
{
    @Test
    void recordsOnlyTheRequestedNumberOfCallsOnTheFrequency()
    {
        RawSignalCapture capture = new RawSignalCapture();
        Object row = new Object();
        assertFalse(capture.claim(450_000_000), "nothing is recorded until asked");

        capture.request(450_000_000, 2, row);
        assertTrue(capture.isRequestedBy(row));
        assertFalse(capture.claim(450_012_500), "a different channel doesn't count");
        assertTrue(capture.claim(450_000_000));
        assertTrue(capture.isWaiting());
        assertTrue(capture.claim(450_000_400), "a frequency typed with fewer decimals still matches");
        assertFalse(capture.isWaiting(), "done after the requested calls");
        assertFalse(capture.isRequestedBy(row));
        assertFalse(capture.claim(450_000_000));
    }

    @Test
    void cancelStopsWaitingAndListenersHear()
    {
        RawSignalCapture capture = new RawSignalCapture();
        AtomicInteger changes = new AtomicInteger();
        capture.addListener(changes::incrementAndGet);

        capture.request(450_000_000, 1, null);
        capture.cancelAll();
        assertFalse(capture.claim(450_000_000));
        assertEquals(2, changes.get());
    }

    @Test
    void ignoresInvalidRequests()
    {
        RawSignalCapture capture = new RawSignalCapture();
        capture.request(0, 1, null);
        capture.request(450_000_000, 0, null);
        assertFalse(capture.isWaiting());
    }
}
