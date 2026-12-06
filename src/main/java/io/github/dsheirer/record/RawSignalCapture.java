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

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manual raw signal (baseband I/Q) capture: the user asks for the next calls on one frequency, and each traffic
 * channel that starts on that frequency gets a baseband recorder until the requested number of calls is reached.
 * Nothing is recorded while nothing is requested.
 */
public final class RawSignalCapture
{
    /**
     * Folder under the recordings folder that holds the captures
     */
    public static final String FOLDER = "raw";

    /**
     * A channel within this many hertz of a requested frequency matches it, so a frequency typed in megahertz with
     * fewer decimals still matches the channel.
     */
    static final long MATCH_TOLERANCE_HZ = 1_000;

    private static final RawSignalCapture INSTANCE = new RawSignalCapture();

    private final Map<Long,Integer> mRemainingCalls = new ConcurrentHashMap<>();
    private final Map<Long,Object> mRequestedBy = new ConcurrentHashMap<>();
    private final List<Runnable> mListeners = new CopyOnWriteArrayList<>();

    RawSignalCapture()
    {
    }

    public static RawSignalCapture getInstance()
    {
        return INSTANCE;
    }

    /**
     * Requests the next calls on a frequency
     * @param frequency in hertz
     * @param calls to record, at least 1
     * @param requestedBy what the request was made from (for display), or null
     */
    public void request(long frequency, int calls, Object requestedBy)
    {
        if(frequency <= 0 || calls <= 0)
        {
            return;
        }

        mRemainingCalls.put(frequency, calls);

        if(requestedBy != null)
        {
            mRequestedBy.put(frequency, requestedBy);
        }

        notifyListeners();
    }

    /**
     * Cancels every request
     */
    public void cancelAll()
    {
        mRemainingCalls.clear();
        mRequestedBy.clear();
        notifyListeners();
    }

    /**
     * @return true when any request is waiting
     */
    public boolean isWaiting()
    {
        return !mRemainingCalls.isEmpty();
    }

    /**
     * @return true when a waiting request was made from the object
     */
    public boolean isRequestedBy(Object requestedBy)
    {
        return requestedBy != null && mRequestedBy.containsValue(requestedBy);
    }

    /**
     * @return the waiting requests, frequency in hertz to calls left
     */
    public Map<Long,Integer> getWaiting()
    {
        return Map.copyOf(mRemainingCalls);
    }

    /**
     * Claims one call for a channel starting on the frequency.
     * @param frequency of the channel in hertz
     * @return true when the channel should be recorded
     */
    public boolean claim(long frequency)
    {
        if(frequency <= 0 || mRemainingCalls.isEmpty())
        {
            return false;
        }

        for(Long requested: mRemainingCalls.keySet())
        {
            if(Math.abs(requested - frequency) <= MATCH_TOLERANCE_HZ)
            {
                boolean[] claimed = {false};

                mRemainingCalls.computeIfPresent(requested, (key, left) -> {
                    claimed[0] = true;
                    return left > 1 ? left - 1 : null;
                });

                if(claimed[0])
                {
                    if(!mRemainingCalls.containsKey(requested))
                    {
                        mRequestedBy.remove(requested);
                    }

                    notifyListeners();
                    return true;
                }
            }
        }

        return false;
    }

    /**
     * Adds a listener notified when requests change
     */
    public void addListener(Runnable listener)
    {
        mListeners.add(listener);
    }

    private void notifyListeners()
    {
        for(Runnable listener: mListeners)
        {
            listener.run();
        }
    }
}
