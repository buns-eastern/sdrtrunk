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
import io.github.dsheirer.identifier.Role;
import io.github.dsheirer.identifier.configuration.FrequencyConfigurationIdentifier;
import io.github.dsheirer.identifier.configuration.SystemConfigurationIdentifier;
import io.github.dsheirer.identifier.talkgroup.TalkgroupIdentifier;
import io.github.dsheirer.sample.Listener;
import io.github.dsheirer.settings.swap.VoiceChannelSwapEntry;
import io.github.dsheirer.settings.swap.VoiceChannelSwapSettings;
import io.github.dsheirer.util.ThreadPool;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Voice channel swap.  When a rule's talkgroup is heard on the rule's system on the rule's bad voice channel, and
 * the same talkgroup is live on the rule's other system, this makes a stand-in call that carries the identity of
 * the bad channel call (system, site, channel, frequency, talkgroup, radio and alias settings) with the audio of the
 * other system's call.  The stand-in goes to recording and streaming, and the bad channel call is skipped there.
 * The other system's own call is not changed in any way.  When the other system doesn't carry the call, the bad
 * channel call is kept.
 *
 * Registered as an audio segment listener ahead of the duplicate detector.  Does nothing unless turned on with at
 * least one rule, and a failure here never affects audio.
 */
public class VoiceChannelSwapManager implements Listener<AudioSegment>
{
    private static final Logger mLog = LoggerFactory.getLogger(VoiceChannelSwapManager.class);

    /**
     * The other system's call must start within this window of the bad channel call to stand in for it, so a call
     * from an earlier or later transmission is never used.
     */
    public static final long MAX_SOURCE_LEAD_MS = 5_000;
    public static final long MAX_SOURCE_LAG_MS = 3_000;

    private final Supplier<VoiceChannelSwapSettings> mSettings;
    private final List<Listener<AudioSegment>> mOutputs;
    private final List<AudioSegment> mTracked = new ArrayList<>();
    private final List<AudioSegment> mUsedSources = new ArrayList<>();
    private ScheduledFuture<?> mCheckFuture;

    /**
     * Constructs an instance
     * @param settings provider for the swap rules
     * @param outputs that receive stand-in calls (recording and streaming)
     */
    public VoiceChannelSwapManager(Supplier<VoiceChannelSwapSettings> settings, List<Listener<AudioSegment>> outputs)
    {
        mSettings = settings;
        mOutputs = List.copyOf(outputs);
    }

    /**
     * Starts the periodic check that pairs calls as their talkgroups become known.
     */
    public void start()
    {
        if(mCheckFuture == null)
        {
            mCheckFuture = ThreadPool.SCHEDULED.scheduleAtFixedRate(this::check, 100, 100, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Stops the periodic check.
     */
    public void stop()
    {
        if(mCheckFuture != null)
        {
            mCheckFuture.cancel(false);
            mCheckFuture = null;
        }
    }

    @Override
    public void receive(AudioSegment audioSegment)
    {
        boolean tracked = false;

        try
        {
            VoiceChannelSwapSettings settings = mSettings.get();

            if(audioSegment != null && settings != null && settings.isActive() && isRuleSystem(audioSegment, settings))
            {
                synchronized(mTracked)
                {
                    mTracked.add(audioSegment);
                }

                tracked = true;

                audioSegment.completeProperty().addListener((observable, wasComplete, complete) -> {
                    if(complete)
                    {
                        onComplete(audioSegment);
                    }
                });

                check();
            }
        }
        catch(Throwable t)
        {
            mLog.warn("Voice channel swap error (ignored): {}", t.getMessage());
        }

        if(!tracked && audioSegment != null)
        {
            audioSegment.decrementConsumerCount();
        }
    }

    /**
     * Gives a bad channel call one last chance to pair as it ends, then lets go of the call.
     */
    private void onComplete(AudioSegment audioSegment)
    {
        try
        {
            check();
        }
        catch(Throwable t)
        {
            mLog.warn("Voice channel swap error (ignored): {}", t.getMessage());
        }

        boolean removed;

        synchronized(mTracked)
        {
            removed = mTracked.remove(audioSegment);
            mUsedSources.remove(audioSegment);
        }

        if(removed)
        {
            audioSegment.decrementConsumerCount();
        }
    }

    /**
     * Pairs each bad channel call that has no stand-in yet with the best live call on the rule's other system.
     */
    void check()
    {
        try
        {
            VoiceChannelSwapSettings settings = mSettings.get();

            if(settings == null || !settings.isActive())
            {
                return;
            }

            List<VoiceChannelSwapEntry> rules = settings.getEntries();

            synchronized(mTracked)
            {
                for(AudioSegment call: new ArrayList<>(mTracked))
                {
                    if(call.isSwappedOut() || call.isStandIn() || mUsedSources.contains(call))
                    {
                        continue;
                    }

                    VoiceChannelSwapEntry rule = findBadCallRule(call, rules);

                    if(rule != null)
                    {
                        AudioSegment source = findSource(call, rule);

                        if(source != null)
                        {
                            swap(call, source);
                        }
                    }
                }
            }
        }
        catch(Throwable t)
        {
            mLog.warn("Voice channel swap error (ignored): {}", t.getMessage());
        }
    }

    /**
     * Rule that swaps out the call, or null.  An encrypted call is not swapped.
     */
    static VoiceChannelSwapEntry findBadCallRule(AudioSegment call, List<VoiceChannelSwapEntry> rules)
    {
        if(call.isEncrypted())
        {
            return null;
        }

        String system = getSystem(call);
        int talkgroup = getToTalkgroup(call);
        long frequency = getFrequency(call);

        if(system == null || talkgroup == 0 || frequency <= 0)
        {
            return null;
        }

        for(VoiceChannelSwapEntry rule: rules)
        {
            if(rule.matchesBadCall(system, talkgroup, frequency))
            {
                return rule;
            }
        }

        return null;
    }

    /**
     * Best live call on the rule's other system for the bad channel call: the copy whose voice channel has the
     * lowest bit error rate, or null when the other system doesn't carry the call.
     */
    private AudioSegment findSource(AudioSegment call, VoiceChannelSwapEntry rule)
    {
        List<AudioSegment> candidates = new ArrayList<>();

        for(AudioSegment other: mTracked)
        {
            if(other != call && !other.isComplete() && !other.isEncrypted() && !other.isStandIn() &&
                !mUsedSources.contains(other) &&
                other.getStartTimestamp() >= call.getStartTimestamp() - MAX_SOURCE_LEAD_MS &&
                other.getStartTimestamp() <= call.getStartTimestamp() + MAX_SOURCE_LAG_MS &&
                rule.matchesSourceCall(getSystem(other), getToTalkgroup(other)) &&
                findBadCallRule(other, List.of(rule)) == null)
            {
                candidates.add(other);
            }
        }

        if(candidates.isEmpty())
        {
            return null;
        }

        VoiceChannelHealth health = VoiceChannelHealth.getInstance();
        candidates.sort(Comparator.comparing(health::getBitErrorRate, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(VoiceChannelSwapManager::getLiveBitErrorRate,
                Comparator.nullsLast(Comparator.naturalOrder())));
        return candidates.get(0);
    }

    /**
     * Makes the stand-in for the bad channel call with the source call's audio and sends it to the outputs.
     */
    private void swap(AudioSegment call, AudioSegment source)
    {
        AudioSegment standIn = new AudioSegment(call.getAliasList(), call.getTimeslot());
        standIn.incrementConsumerCount();
        standIn.addIdentifiers(call.getIdentifierCollection().getIdentifiers());
        standIn.monitorPriorityProperty().set(call.monitorPriorityProperty().get());

        if(call.recordAudioProperty().get())
        {
            standIn.recordAudioProperty().set(true);
        }

        call.recordAudioProperty().addListener((observable, wasRecord, record) -> {
            if(record)
            {
                standIn.recordAudioProperty().set(true);
            }
        });

        //Anything the bad channel call learns from here on (radio, talkgroup, alias) is copied to the stand-in
        call.addIdentifierUpdateNotificationListener(standIn);
        standIn.setStandsInFor(call);
        source.mirrorAudioTo(standIn);
        mUsedSources.add(source);

        call.setSwappedOutBy(standIn);

        for(Listener<AudioSegment> output: mOutputs)
        {
            standIn.incrementConsumerCount();

            try
            {
                output.receive(standIn);
            }
            catch(Throwable t)
            {
                mLog.warn("Voice channel swap output error (ignored): {}", t.getMessage());
            }
        }

        //Outputs are holding the stand-in before it can end, so none of them misses its end
        AtomicBoolean finished = new AtomicBoolean();
        Runnable finish = () -> {
            if(finished.compareAndSet(false, true))
            {
                source.stopMirroringAudioTo(standIn);
                call.removeIdentifierUpdateNotificationListener(standIn);
                standIn.completeProperty().set(true);
            }
        };

        source.completeProperty().addListener((observable, wasComplete, complete) -> {
            if(complete)
            {
                finish.run();
            }
        });

        if(source.isComplete())
        {
            finish.run();
        }

        //The outputs hold the stand-in now
        standIn.decrementConsumerCount();
        mLog.info("Voice channel swap: a call was taken from the other system");
    }

    private static boolean isRuleSystem(AudioSegment audioSegment, VoiceChannelSwapSettings settings)
    {
        String system = getSystem(audioSegment);

        if(system == null)
        {
            return false;
        }

        for(VoiceChannelSwapEntry rule: settings.getEntries())
        {
            if(system.equalsIgnoreCase(rule.system()) || system.equalsIgnoreCase(rule.sourceSystem()))
            {
                return true;
            }
        }

        return false;
    }

    private static Double getLiveBitErrorRate(AudioSegment audioSegment)
    {
        long checked = audioSegment.getCallBitsChecked();
        return checked > 0 ? (double)audioSegment.getCallBitErrors() / checked : null;
    }

    static String getSystem(AudioSegment audioSegment)
    {
        Identifier identifier = audioSegment.getIdentifierCollection()
            .getIdentifier(IdentifierClass.CONFIGURATION, Form.SYSTEM, Role.ANY);
        return identifier instanceof SystemConfigurationIdentifier system ? system.getValue() : null;
    }

    static long getFrequency(AudioSegment audioSegment)
    {
        Identifier identifier = audioSegment.getIdentifierCollection()
            .getIdentifier(IdentifierClass.CONFIGURATION, Form.CHANNEL_FREQUENCY, Role.ANY);

        if(identifier instanceof FrequencyConfigurationIdentifier frequency && frequency.getValue() != null)
        {
            return frequency.getValue();
        }

        return 0;
    }

    static int getToTalkgroup(AudioSegment audioSegment)
    {
        List<Identifier> toIdentifiers = audioSegment.getIdentifierCollection().getIdentifiers(Role.TO);

        if(toIdentifiers != null)
        {
            for(Identifier identifier: toIdentifiers)
            {
                if(identifier instanceof TalkgroupIdentifier talkgroup)
                {
                    return talkgroup.getValue();
                }
            }
        }

        return 0;
    }
}
