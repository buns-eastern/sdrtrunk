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

import io.github.dsheirer.alias.AliasList;
import io.github.dsheirer.identifier.Form;
import io.github.dsheirer.identifier.Identifier;
import io.github.dsheirer.identifier.IdentifierClass;
import io.github.dsheirer.identifier.IdentifierUpdateNotification;
import io.github.dsheirer.identifier.Role;
import io.github.dsheirer.identifier.configuration.ChannelNameConfigurationIdentifier;
import io.github.dsheirer.identifier.configuration.FrequencyConfigurationIdentifier;
import io.github.dsheirer.identifier.configuration.SiteConfigurationIdentifier;
import io.github.dsheirer.identifier.configuration.SystemConfigurationIdentifier;
import io.github.dsheirer.message.TimeslotMessage;
import io.github.dsheirer.module.decode.SignalQualityMeter;
import io.github.dsheirer.module.decode.p25.identifier.radio.APCO25RadioIdentifier;
import io.github.dsheirer.module.decode.p25.identifier.talkgroup.APCO25Talkgroup;
import io.github.dsheirer.sample.Listener;
import io.github.dsheirer.settings.swap.VoiceChannelSwapEntry;
import io.github.dsheirer.settings.swap.VoiceChannelSwapSettings;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Voice channel swap: stand-in calls carry the bad channel call's identity with the other system's audio.  The
 * system names and frequencies here are made up.
 */
public class VoiceChannelSwapManagerTest
{
    private static final int TALKGROUP = 4321;
    private static final long BAD = 460_000_000L;
    private static final long GOOD = 460_500_000L;
    private static final long OTHER = 770_000_000L;

    private VoiceChannelSwapSettings mSettings;
    private final List<AudioSegment> mOutput = new ArrayList<>();
    private VoiceChannelSwapManager mManager;

    @BeforeEach
    public void setup()
    {
        mSettings = new VoiceChannelSwapSettings(t -> {});
        mSettings.setEntries(List.of(new VoiceChannelSwapEntry(TALKGROUP, "System A", BAD, "System B")));
        mSettings.setEnabled(true);
        Listener<AudioSegment> output = mOutput::add;
        mManager = new VoiceChannelSwapManager(() -> mSettings, List.of(output));
    }

    @AfterEach
    public void cleanup()
    {
        mSettings.setEnabled(false);
        mSettings.setEntries(List.of());
    }

    private static AudioSegment call(String system, String site, long frequency, int talkgroup, int radio)
    {
        AudioSegment segment = new AudioSegment(new AliasList("test"), TimeslotMessage.TIMESLOT_0);
        segment.incrementConsumerCount();
        List<Identifier> ids = new ArrayList<>();
        ids.add(SystemConfigurationIdentifier.create(system));
        ids.add(SiteConfigurationIdentifier.create(site));
        ids.add(ChannelNameConfigurationIdentifier.create(site + " voice"));
        ids.add(FrequencyConfigurationIdentifier.create(frequency));
        ids.add(new APCO25Talkgroup(talkgroup, Role.TO));
        ids.add(new APCO25RadioIdentifier(radio, Role.FROM));
        segment.addIdentifiers(ids);
        return segment;
    }

    private void receive(AudioSegment segment)
    {
        segment.incrementConsumerCount();
        mManager.receive(segment);
    }

    private static String value(AudioSegment segment, IdentifierClass identifierClass, Form form)
    {
        Identifier identifier = segment.getIdentifierCollection().getIdentifier(identifierClass, form, Role.ANY);
        return identifier != null ? String.valueOf(identifier.getValue()) : null;
    }

    @Test
    public void standInCarriesBadCallIdentityAndOtherSystemAudio()
    {
        AudioSegment bad = call("System A", "Site 1", BAD, TALKGROUP, 100);
        AudioSegment source = call("System B", "Site 9", OTHER, TALKGROUP, 900);
        float[] first = new float[]{1f};
        float[] second = new float[]{2f};
        float[] badAudio = new float[]{-1f};
        source.addAudio(first);
        bad.addAudio(badAudio);

        receive(bad);
        receive(source);

        assertEquals(1, mOutput.size());
        AudioSegment standIn = mOutput.get(0);
        assertTrue(standIn.isStandIn());
        assertTrue(bad.isSwappedOut());
        assertFalse(source.isSwappedOut());

        assertEquals("System A", value(standIn, IdentifierClass.CONFIGURATION, Form.SYSTEM));
        assertEquals("Site 1", value(standIn, IdentifierClass.CONFIGURATION, Form.SITE));
        assertEquals("Site 1 voice", value(standIn, IdentifierClass.CONFIGURATION, Form.CHANNEL));
        assertEquals(String.valueOf(BAD), value(standIn, IdentifierClass.CONFIGURATION, Form.CHANNEL_FREQUENCY));
        assertEquals(TALKGROUP, VoiceChannelSwapManager.getToTalkgroup(standIn));
        assertEquals(100, ((APCO25RadioIdentifier)standIn.getIdentifierCollection().getFromIdentifier()).getValue());

        //The other system's own call is unchanged
        assertEquals("System B", value(source, IdentifierClass.CONFIGURATION, Form.SYSTEM));
        assertEquals(String.valueOf(OTHER), value(source, IdentifierClass.CONFIGURATION, Form.CHANNEL_FREQUENCY));

        //Audio so far plus audio that arrives later, never the bad channel's
        source.addAudio(second);
        assertEquals(2, standIn.getAudioBufferCount());
        assertSame(first, standIn.getAudioBuffer(0));
        assertSame(second, standIn.getAudioBuffer(1));
        assertEquals(source.getStartTimestamp(), standIn.getStartTimestamp());

        //Identity learned later on the bad channel call follows to the stand-in
        bad.receive(new IdentifierUpdateNotification(new APCO25RadioIdentifier(101, Role.FROM),
            IdentifierUpdateNotification.Operation.ADD, TimeslotMessage.TIMESLOT_0));
        assertEquals(101, ((APCO25RadioIdentifier)standIn.getIdentifierCollection().getFromIdentifier()).getValue());

        //The stand-in ends when the other system's call ends
        assertFalse(standIn.isComplete());
        bad.completeProperty().set(true);
        assertFalse(standIn.isComplete());
        source.completeProperty().set(true);
        assertTrue(standIn.isComplete());
        source.addAudio(new float[]{3f});
        assertEquals(2, standIn.getAudioBufferCount());
    }

    @Test
    public void standInFollowsBadCallRecordSettingAndDuplicateStatus()
    {
        AudioSegment bad = call("System A", "Site 1", BAD, TALKGROUP, 100);
        AudioSegment source = call("System B", "Site 9", OTHER, TALKGROUP, 900);
        receive(bad);
        receive(source);
        AudioSegment standIn = mOutput.get(0);

        assertFalse(standIn.recordAudioProperty().get());
        bad.recordAudioProperty().set(true);
        assertTrue(standIn.recordAudioProperty().get());

        assertFalse(standIn.isOutputDuplicate());
        bad.setOutputDuplicate(true);
        assertTrue(standIn.isOutputDuplicate());
        source.setOutputDuplicate(true);
        bad.setOutputDuplicate(false);
        assertFalse(standIn.isOutputDuplicate());
    }

    @Test
    public void keepsBadCallWhenOtherSystemDoesNotCarryIt()
    {
        AudioSegment bad = call("System A", "Site 1", BAD, TALKGROUP, 100);
        receive(bad);
        receive(call("System B", "Site 9", OTHER, TALKGROUP + 1, 900));
        receive(call("System C", "Site 5", OTHER, TALKGROUP, 900));
        bad.completeProperty().set(true);

        assertTrue(mOutput.isEmpty());
        assertFalse(bad.isSwappedOut());
    }

    @Test
    public void otherVoiceChannelIsNotSwapped()
    {
        AudioSegment good = call("System A", "Site 1", GOOD, TALKGROUP, 100);
        receive(good);
        receive(call("System B", "Site 9", OTHER, TALKGROUP, 900));

        assertTrue(mOutput.isEmpty());
        assertFalse(good.isSwappedOut());
    }

    @Test
    public void sourceThatShowsUpLaterIsPaired()
    {
        AudioSegment bad = call("System A", "Site 1", BAD, TALKGROUP, 100);
        receive(bad);
        assertTrue(mOutput.isEmpty());

        receive(call("System B", "Site 9", OTHER, TALKGROUP, 900));
        assertEquals(1, mOutput.size());
        assertTrue(bad.isSwappedOut());
    }

    @Test
    public void talkgroupLearnedLaterIsPairedByTheCheck()
    {
        AudioSegment bad = new AudioSegment(new AliasList("test"), TimeslotMessage.TIMESLOT_0);
        bad.addIdentifiers(List.of(SystemConfigurationIdentifier.create("System A"),
            FrequencyConfigurationIdentifier.create(BAD)));
        receive(bad);
        receive(call("System B", "Site 9", OTHER, TALKGROUP, 900));
        assertTrue(mOutput.isEmpty());

        bad.addIdentifier(new APCO25Talkgroup(TALKGROUP, Role.TO));
        mManager.check();
        assertEquals(1, mOutput.size());
    }

    @Test
    public void usesTheCopyWithTheLowerErrorRate()
    {
        AudioSegment bad = call("System A", "Site 1", BAD, TALKGROUP, 100);
        AudioSegment noisy = call("System B", "Site 8", OTHER, TALKGROUP, 900);
        AudioSegment clean = call("System B", "Site 9", OTHER + 25_000, TALKGROUP, 900);
        FixedMeter noisyMeter = new FixedMeter(0, 0);
        FixedMeter cleanMeter = new FixedMeter(0, 0);
        noisy.setSignalQualityMeter(noisyMeter);
        clean.setSignalQualityMeter(cleanMeter);
        noisyMeter.set(50, 1000);
        cleanMeter.set(5, 1000);
        float[] cleanAudio = new float[]{7f};
        clean.addAudio(cleanAudio);
        noisy.addAudio(new float[]{8f});

        receive(noisy);
        receive(clean);
        receive(bad);

        assertEquals(1, mOutput.size());
        assertSame(cleanAudio, mOutput.get(0).getAudioBuffer(0));
    }

    @Test
    public void inertWhenTurnedOff()
    {
        mSettings.setEnabled(false);
        AudioSegment bad = call("System A", "Site 1", BAD, TALKGROUP, 100);
        receive(bad);
        receive(call("System B", "Site 9", OTHER, TALKGROUP, 900));

        assertTrue(mOutput.isEmpty());
        assertFalse(bad.isSwappedOut());
    }

    @Test
    public void ruleMatching()
    {
        VoiceChannelSwapEntry rule = new VoiceChannelSwapEntry(TALKGROUP, "System A", BAD, "System B");
        assertTrue(rule.matchesBadCall("system a", TALKGROUP, BAD + 500));
        assertFalse(rule.matchesBadCall("System A", TALKGROUP, BAD + 12_500));
        assertFalse(rule.matchesBadCall("System B", TALKGROUP, BAD));
        assertFalse(rule.matchesBadCall("System A", TALKGROUP + 1, BAD));
        assertTrue(rule.matchesSourceCall("SYSTEM B", TALKGROUP));
        assertFalse(rule.matchesSourceCall("System A", TALKGROUP));
    }

    @Test
    public void ruleValues()
    {
        assertEquals(new VoiceChannelSwapEntry(42, "System A", BAD, "System B"),
            VoiceChannelSwapEntry.create(42, "System A", BAD, "System B"));
        assertNull(VoiceChannelSwapEntry.create(0, "System A", BAD, "System B"));
        assertNull(VoiceChannelSwapEntry.create(42, null, BAD, "System B"));
        assertNull(VoiceChannelSwapEntry.create(42, "System A", 0, "System B"));
        assertNull(VoiceChannelSwapEntry.create(42, "System A", BAD, " "));
        assertNull(VoiceChannelSwapEntry.create(42, "System A", BAD, "system a"));
    }

    @Test
    public void settingsAreStored()
    {
        mSettings.setEntries(List.of(new VoiceChannelSwapEntry(1, "A", BAD, "B"),
            new VoiceChannelSwapEntry(2, "C", GOOD, "D")));
        VoiceChannelSwapSettings reloaded = new VoiceChannelSwapSettings(t -> {});
        assertTrue(reloaded.isEnabled());
        assertEquals(mSettings.getEntries(), reloaded.getEntries());

        mSettings.setEntries(List.of(new VoiceChannelSwapEntry(2, "C", GOOD, "D")));
        assertEquals(1, new VoiceChannelSwapSettings(t -> {}).getEntries().size());
        assertNotNull(reloaded.getSettingsType());
    }

    private static class FixedMeter extends SignalQualityMeter
    {
        private long mErrors;
        private long mChecked;

        FixedMeter(long errors, long checked)
        {
            mErrors = errors;
            mChecked = checked;
        }

        void set(long errors, long checked)
        {
            mErrors = errors;
            mChecked = checked;
        }

        @Override
        public long getBitErrors()
        {
            return mErrors;
        }

        @Override
        public long getBitsChecked()
        {
            return mChecked;
        }
    }
}
