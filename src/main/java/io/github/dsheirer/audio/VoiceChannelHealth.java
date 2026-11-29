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

package io.github.dsheirer.audio;

import io.github.dsheirer.identifier.Form;
import io.github.dsheirer.identifier.Identifier;
import io.github.dsheirer.identifier.IdentifierClass;
import io.github.dsheirer.identifier.IdentifierCollection;
import io.github.dsheirer.identifier.Role;
import io.github.dsheirer.identifier.configuration.FrequencyConfigurationIdentifier;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Bit error rate (BER) of each voice channel, learned from every decoded call.  Each voice channel is a frequency at a
 * site of a system.  A call's bit errors are added when the call ends, and older calls count less over time, so the
 * rate follows a channel that gets better or worse.  Used to pick which copy of a call to stream when the same call is
 * live on more than one site.  Also holds the stream decisions of calls in progress for the Now Playing table.
 */
public class VoiceChannelHealth
{
    private static final VoiceChannelHealth INSTANCE = new VoiceChannelHealth();
    //Each new call counts fully; the history before it counts this much
    private static final double HISTORY_WEIGHT = 0.85;
    //Bits a call needs before it counts, and bits of history a channel needs before its rate is used
    private static final long MIN_CALL_BITS = 100;
    private static final double MIN_HISTORY_BITS = 1000;
    //A copy that arrived later only takes the stream when its channel's rate is lower by at least this much
    public static final double CLEAR_DIFFERENCE = 0.01;

    private final Map<String,Channel> mChannels = new ConcurrentHashMap<>();
    private final Map<AudioSegment,String> mDecisionKeys = new ConcurrentHashMap<>();
    private final List<Runnable> mDecisionListeners = new CopyOnWriteArrayList<>();

    private static class Channel
    {
        private double mBitErrors;
        private double mBitsChecked;

        private synchronized void add(long bitErrors, long bitsChecked)
        {
            mBitErrors = mBitErrors * HISTORY_WEIGHT + bitErrors;
            mBitsChecked = mBitsChecked * HISTORY_WEIGHT + bitsChecked;
        }

        private synchronized Double getBitErrorRate()
        {
            return mBitsChecked >= MIN_HISTORY_BITS ? mBitErrors / mBitsChecked : null;
        }
    }

    public static VoiceChannelHealth getInstance()
    {
        return INSTANCE;
    }

    /**
     * Voice channel key: system, site and frequency from the configuration identifiers, or null without a frequency.
     */
    public static String getKey(IdentifierCollection identifiers)
    {
        if(identifiers == null)
        {
            return null;
        }

        Identifier frequency = identifiers.getIdentifier(IdentifierClass.CONFIGURATION, Form.CHANNEL_FREQUENCY, Role.ANY);

        if(!(frequency instanceof FrequencyConfigurationIdentifier frequencyIdentifier) ||
            frequencyIdentifier.getValue() == null || frequencyIdentifier.getValue() <= 0)
        {
            return null;
        }

        Identifier system = identifiers.getIdentifier(IdentifierClass.CONFIGURATION, Form.SYSTEM, Role.ANY);
        Identifier site = identifiers.getIdentifier(IdentifierClass.CONFIGURATION, Form.SITE, Role.ANY);
        return getKey(system, site, frequencyIdentifier.getValue());
    }

    /**
     * Voice channel key from the system and site identifiers and the frequency.
     */
    public static String getKey(Identifier system, Identifier site, long frequency)
    {
        return (system != null ? system.getValue() : "") + "|" + (site != null ? site.getValue() : "") + "|" +
            frequency;
    }

    /**
     * Adds a finished call's bit errors to its voice channel.
     */
    public void record(AudioSegment audioSegment)
    {
        long bitsChecked = audioSegment.getCallBitsChecked();

        if(bitsChecked < MIN_CALL_BITS)
        {
            return;
        }

        String key = getKey(audioSegment.getIdentifierCollection());

        if(key != null)
        {
            mChannels.computeIfAbsent(key, k -> new Channel()).add(audioSegment.getCallBitErrors(), bitsChecked);
        }
    }

    /**
     * Bit error rate of the voice channel that carries the call, 0.0 to 1.0, or null when the channel doesn't have
     * enough history yet.
     */
    public Double getBitErrorRate(AudioSegment audioSegment)
    {
        String key = getKey(audioSegment.getIdentifierCollection());
        Channel channel = key != null ? mChannels.get(key) : null;
        return channel != null ? channel.getBitErrorRate() : null;
    }

    /**
     * Shows the call's stream decision in Now Playing.
     */
    public void publish(AudioSegment audioSegment, AudioSegment.StreamDecision decision)
    {
        String key = getKey(audioSegment.getIdentifierCollection());

        //Nothing to update when the call already shows this
        if(key != null && key.equals(mDecisionKeys.get(audioSegment)) &&
            java.util.Objects.equals(decision, audioSegment.getStreamDecision()))
        {
            return;
        }

        audioSegment.setStreamDecision(decision);

        if(key != null)
        {
            mDecisionKeys.put(audioSegment, key);
        }

        notifyDecisionListeners();
    }

    /**
     * Removes the call's stream decision when the call ends.
     */
    public void remove(AudioSegment audioSegment)
    {
        if(mDecisionKeys.remove(audioSegment) != null)
        {
            notifyDecisionListeners();
        }
    }

    /**
     * Stream decision of a call in progress on the voice channel, or null.
     * @param timeslot of the channel, or null to match any timeslot
     */
    public AudioSegment.StreamDecision getDecision(Identifier system, Identifier site, long frequency, Integer timeslot)
    {
        String key = getKey(system, site, frequency);

        for(Map.Entry<AudioSegment,String> entry: new ArrayList<>(mDecisionKeys.entrySet()))
        {
            if(entry.getValue().equals(key) && (timeslot == null || entry.getKey().getTimeslot() == timeslot))
            {
                return entry.getKey().getStreamDecision();
            }
        }

        return null;
    }

    /**
     * Registers a listener to run when a stream decision is added or removed.
     */
    public void addDecisionListener(Runnable listener)
    {
        mDecisionListeners.add(listener);
    }

    public void removeDecisionListener(Runnable listener)
    {
        mDecisionListeners.remove(listener);
    }

    private void notifyDecisionListeners()
    {
        for(Runnable listener: mDecisionListeners)
        {
            listener.run();
        }
    }
}
