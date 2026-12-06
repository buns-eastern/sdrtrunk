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

import io.github.dsheirer.sample.Listener;
import io.github.dsheirer.settings.AbstractSettings;
import io.github.dsheirer.settings.SettingsType;
import java.util.ArrayList;
import java.util.List;
import java.util.prefs.Preferences;

/**
 * Voice channel swap rules.  Off and empty by default, in which case nothing in the audio path changes.
 */
public class VoiceChannelSwapSettings extends AbstractSettings
{
    private static final String NODE_PATH = "/io/github/dsheirer/settings/swap";
    private static final String KEY_ENABLED = "voicechannelswap.enabled";
    private static final String KEY_COUNT = "voicechannelswap.count";
    private static final String KEY_PREFIX = "voicechannelswap.";

    private final Preferences mPreferences = Preferences.userRoot().node(NODE_PATH);
    private volatile boolean mEnabled;
    private volatile List<VoiceChannelSwapEntry> mEntries;

    public VoiceChannelSwapSettings(Listener<SettingsType> updateListener)
    {
        super(updateListener);
        mEnabled = mPreferences.getBoolean(KEY_ENABLED, false);
        mEntries = load();
    }

    @Override
    public SettingsType getSettingsType()
    {
        return SettingsType.VOICE_CHANNEL_SWAP;
    }

    public boolean isEnabled()
    {
        return mEnabled;
    }

    /**
     * True when turned on with at least one rule
     */
    public boolean isActive()
    {
        return mEnabled && !mEntries.isEmpty();
    }

    /**
     * @return the rules
     */
    public List<VoiceChannelSwapEntry> getEntries()
    {
        return List.copyOf(mEntries);
    }

    /**
     * Turns the feature on or off and stores it
     */
    public void setEnabled(boolean enabled)
    {
        mEnabled = enabled;
        mPreferences.putBoolean(KEY_ENABLED, enabled);
        notifySettingsUpdated();
    }

    /**
     * Replaces the rules and stores them
     */
    public void setEntries(List<VoiceChannelSwapEntry> entries)
    {
        int oldCount = mEntries.size();
        mEntries = entries != null ? List.copyOf(entries) : List.of();
        mPreferences.putInt(KEY_COUNT, mEntries.size());

        for(int x = 0; x < mEntries.size(); x++)
        {
            VoiceChannelSwapEntry entry = mEntries.get(x);
            mPreferences.putInt(KEY_PREFIX + x + ".talkgroup", entry.talkgroup());
            mPreferences.put(KEY_PREFIX + x + ".system", entry.system());
            mPreferences.putLong(KEY_PREFIX + x + ".frequency", entry.frequency());
            mPreferences.put(KEY_PREFIX + x + ".sourceSystem", entry.sourceSystem());
        }

        for(int x = mEntries.size(); x < oldCount; x++)
        {
            mPreferences.remove(KEY_PREFIX + x + ".talkgroup");
            mPreferences.remove(KEY_PREFIX + x + ".system");
            mPreferences.remove(KEY_PREFIX + x + ".frequency");
            mPreferences.remove(KEY_PREFIX + x + ".sourceSystem");
        }

        notifySettingsUpdated();
    }

    private List<VoiceChannelSwapEntry> load()
    {
        List<VoiceChannelSwapEntry> entries = new ArrayList<>();
        int count = mPreferences.getInt(KEY_COUNT, 0);

        for(int x = 0; x < count; x++)
        {
            entries.add(new VoiceChannelSwapEntry(mPreferences.getInt(KEY_PREFIX + x + ".talkgroup", 0),
                mPreferences.get(KEY_PREFIX + x + ".system", ""),
                mPreferences.getLong(KEY_PREFIX + x + ".frequency", 0),
                mPreferences.get(KEY_PREFIX + x + ".sourceSystem", "")));
        }

        return List.copyOf(entries);
    }
}
