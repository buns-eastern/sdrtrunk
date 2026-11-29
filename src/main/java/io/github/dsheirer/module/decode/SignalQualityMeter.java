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

package io.github.dsheirer.module.decode;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Running count of the bits a channel's decoder checked and the bit errors it corrected.  One meter is shared by the
 * decoder and the audio module of a processing chain, so each call can work out its own bit error rate (BER) from
 * the counts at its start and end.
 */
public class SignalQualityMeter
{
    private final AtomicLong mBitErrors = new AtomicLong();
    private final AtomicLong mBitsChecked = new AtomicLong();

    /**
     * Adds a decoder bit error report to the running counts.
     */
    public void add(BitErrorReport report)
    {
        if(report != null && report.bitsChecked() > 0)
        {
            mBitErrors.addAndGet(Math.max(report.bitErrors(), 0));
            mBitsChecked.addAndGet(report.bitsChecked());
        }
    }

    /**
     * @return bit errors corrected so far
     */
    public long getBitErrors()
    {
        return mBitErrors.get();
    }

    /**
     * @return bits checked so far
     */
    public long getBitsChecked()
    {
        return mBitsChecked.get();
    }
}
