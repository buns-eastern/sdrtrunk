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

package io.github.dsheirer.settings.swap;

/**
 * One voice channel swap rule: when the talkgroup's call on the system lands on the bad voice channel, the same
 * call from the other system is recorded and streamed in its place, under the first system's identity.
 *
 * @param talkgroup to watch
 * @param system the call is expected on
 * @param frequency of the bad voice channel, in hertz
 * @param sourceSystem to take the audio from
 */
public record VoiceChannelSwapEntry(int talkgroup, String system, long frequency, String sourceSystem)
{
    /**
     * Channels within this many hertz of the entered frequency match it, so a frequency typed in megahertz with
     * fewer decimals still matches.
     */
    public static final long FREQUENCY_TOLERANCE_HZ = 1_000;

    public VoiceChannelSwapEntry
    {
        system = system != null ? system : "";
        sourceSystem = sourceSystem != null ? sourceSystem : "";
    }

    /**
     * @return a rule, or null when a value is missing or not valid, or both systems are the same
     */
    public static VoiceChannelSwapEntry create(int talkgroup, String system, long frequency, String sourceSystem)
    {
        if(talkgroup <= 0 || system == null || system.isBlank() || frequency <= 0 || sourceSystem == null ||
            sourceSystem.isBlank() || system.equalsIgnoreCase(sourceSystem))
        {
            return null;
        }

        return new VoiceChannelSwapEntry(talkgroup, system, frequency, sourceSystem);
    }

    /**
     * Indicates if a call on the system, talkgroup and voice channel frequency is one this rule swaps out
     */
    public boolean matchesBadCall(String callSystem, int callTalkgroup, long callFrequency)
    {
        return callTalkgroup == talkgroup && callSystem != null && callSystem.equalsIgnoreCase(system) &&
            Math.abs(callFrequency - frequency) <= FREQUENCY_TOLERANCE_HZ;
    }

    /**
     * Indicates if a call on the system and talkgroup can stand in for this rule's bad call
     */
    public boolean matchesSourceCall(String callSystem, int callTalkgroup)
    {
        return callTalkgroup == talkgroup && callSystem != null && callSystem.equalsIgnoreCase(sourceSystem);
    }
}
