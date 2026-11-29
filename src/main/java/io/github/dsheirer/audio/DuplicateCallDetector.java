/*
 * *****************************************************************************
 * Copyright (C) 2014-2024 Dennis Sheirer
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
import io.github.dsheirer.identifier.configuration.SystemConfigurationIdentifier;
import io.github.dsheirer.identifier.patch.PatchGroupIdentifier;
import io.github.dsheirer.identifier.radio.RadioIdentifier;
import io.github.dsheirer.identifier.talkgroup.TalkgroupIdentifier;
import io.github.dsheirer.settings.Settings;
import io.github.dsheirer.settings.duplicate.ICallManagementProvider;
import io.github.dsheirer.sample.Listener;
import io.github.dsheirer.util.ThreadPool;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedTransferQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Detects duplicate calls that occur within the same system.  This detector is thread safe for the receive() method.
 *
 * Note: system in this context refers to the system name value that is used in channel configurations.  All decoder
 * channels must share the same system name for call duplication detection.
 */
public class DuplicateCallDetector implements Listener<AudioSegment>
{
    private final static Logger mLog = LoggerFactory.getLogger(DuplicateCallDetector.class);
    private ICallManagementProvider mCallManagementProvider;
    private Map<String,SystemDuplicateCallDetector> mDetectorMap = new HashMap();
    protected Listener<AudioSegment> mDuplicateCallDetectionListener;

    /**
     * Constructs an instance.
     * @param settings to access the duplicate call detection preferences.
     */
    public DuplicateCallDetector(Settings settings)
    {
        this(settings.getCallManagementSettings());
    }

    /**
     * Constructs an instance.
     * @param callManagementProvider to provide call management preferences.
     */
    public DuplicateCallDetector(ICallManagementProvider callManagementProvider)
    {
        mCallManagementProvider = callManagementProvider;
    }

    /**
     * Optional listener to be notified each time an audio segment is flagged as duplicate.
     * @param listener to register
     */
    public void setDuplicateCallDetectionListener(Listener<AudioSegment> listener)
    {
        mDuplicateCallDetectionListener = listener;
    }

    @Override
    public void receive(AudioSegment audioSegment)
    {
        if(mCallManagementProvider.isDuplicateCallDetectionEnabled())
        {
            Identifier identifier = audioSegment.getIdentifierCollection()
                .getIdentifier(IdentifierClass.CONFIGURATION, Form.SYSTEM, Role.ANY);

            if(identifier instanceof SystemConfigurationIdentifier)
            {
                String system = ((SystemConfigurationIdentifier)identifier).getValue();

                synchronized(mDetectorMap)
                {
                    SystemDuplicateCallDetector detector = mDetectorMap.get(system);

                    if(detector == null)
                    {
                        detector = new SystemDuplicateCallDetector(mCallManagementProvider, system);
                        mDetectorMap.put(system, detector);
                    }

                    //Every finished call teaches the voice channel health table its channel's bit error rate
                    audioSegment.completeProperty().addListener((observable, wasComplete, complete) -> {
                        if(complete)
                        {
                            VoiceChannelHealth.getInstance().record(audioSegment);
                            VoiceChannelHealth.getInstance().remove(audioSegment);
                        }
                    });

                    detector.add(audioSegment);
                }
            }
        }
    }

    /**
     * System level duplicate call detector.  Uses a scheduled executor to run every 25 ms to compare all ongoing call
     * audio segments to detect duplicates.
     *
     * All audio segments remain in the queue until they are flagged as complete.  While in the queue, each call is
     * compared against the others to detect duplicates.  Once all calls are either flagged as complete or flagged as
     * duplicate and removed, the queue is empty and the monitoring is shutdown until a new audio segment arrives and
     * then the monitoring starts again.
     */
    public class SystemDuplicateCallDetector
    {
        private final LinkedTransferQueue<AudioSegment> mAudioSegmentQueue = new LinkedTransferQueue<>();
        private final List<AudioSegment> mAudioSegments = new ArrayList<>();
        private ScheduledFuture<?> mProcessorFuture;
        private Lock mLock = new ReentrantLock();
        private boolean mMonitoring = false;
        private final ICallManagementProvider mCallManagementProvider;
        private String mSystem;

        /**
         * Constructs an instance
         * @param callManagementProvider to check for duplicate monitoring preferences
         */
        public SystemDuplicateCallDetector(ICallManagementProvider callManagementProvider, String system)
        {
            mCallManagementProvider = callManagementProvider;
            mSystem = system;
        }

        /**
         * Adds the audio segment to the monitoring queue.
         * @param audioSegment to add
         */
        public void add(AudioSegment audioSegment)
        {
            mLock.lock();

            try
            {
                mAudioSegmentQueue.add(audioSegment);
                startMonitoring();
            }
            finally
            {
                mLock.unlock();
            }
        }

        /**
         * Starts the call monitoring thread if it's not already running.
         *
         * Note: this method should only be called from a thread with the lock acquired.
         */
        private void startMonitoring()
        {
            if(!mMonitoring)
            {
                mProcessorFuture = ThreadPool.SCHEDULED.scheduleAtFixedRate(this::process,
                    0, 25, TimeUnit.MILLISECONDS);
                mMonitoring = true;
            }
        }

        /**
         * Stops the call monitoring thread if the audio segements queue is empty.
         *
         * Note: this should only be called from a separate thread and not from within the scheduled monitoring thread
         * because cancelling the scheduled timer from within the process() method would kill the thread without
         * releasing the lock, causing a deadlock.
         */
        private void stopMonitoring()
        {
            mLock.lock();

            try
            {
                //Recheck the audio segments queue to make sure we didn't slip in another audio segment before we can
                //shut down the scheduled monitoring thread.
                if(mMonitoring && mAudioSegments.isEmpty())
                {
                    if(mProcessorFuture != null)
                    {
                        mProcessorFuture.cancel(true);
                        mProcessorFuture = null;
                    }

                    mMonitoring = false;
                }
            }
            finally
            {
                mLock.unlock();
            }
        }

        /**
         * Checks if either the TO or FROM integer identifiers for the audio segments are the same
         * @param segment1 to compare
         * @param segment2 to compare
         * @return true if integer identifiers are the same
         */
        private boolean isDuplicate(AudioSegment segment1, AudioSegment segment2)
        {
            if(mCallManagementProvider.isDuplicateCallDetectionByTalkgroupEnabled())
            {
                //Step 1 check for duplicate TO values
                List<Identifier> to1 = segment1.getIdentifierCollection().getIdentifiers(Role.TO);
                List<Identifier> to2 = segment2.getIdentifierCollection().getIdentifiers(Role.TO);

                if(isDuplicate(to1, to2))
                {
                    return true;
                }
            }

            if(mCallManagementProvider.isDuplicateCallDetectionByRadioEnabled())
            {
                //Step 2 check for duplicate FROM values
                List<Identifier> from1 = segment1.getIdentifierCollection().getIdentifiers(Role.FROM);
                List<Identifier> from2 = segment2.getIdentifierCollection().getIdentifiers(Role.FROM);

                return isDuplicate(from1, from2);
            }

            return false;
        }

        /**
         * Checks both lists of identifiers to determine if there are talkgroups or radio identifiers that are
         * the same in both lists.  Note: talkgroup check compares both talkgroups and patch groups.
         *
         * @param identifiers1
         * @param identifiers2
         * @return
         */
        public static boolean isDuplicate(List<Identifier> identifiers1, List<Identifier> identifiers2)
        {
            for(Identifier identifier1: identifiers1)
            {
                if(identifier1 instanceof TalkgroupIdentifier tgId1)
                {
                    int tg1 = tgId1.getValue();

                    for(Identifier identifier2: identifiers2)
                    {
                        if(identifier2 instanceof TalkgroupIdentifier tgId2 && tgId2.getValue() == tg1)
                        {
                            return true;
                        }
                        else if(identifier2 instanceof PatchGroupIdentifier pgId2 &&
                                pgId2.getValue().getPatchGroup().getValue() == tg1)
                        {
                            return true;
                        }
                    }
                }
                else if(identifier1 instanceof PatchGroupIdentifier pgId1)
                {
                    int talkgroup1 = pgId1.getValue().getPatchGroup().getValue();

                    for(Identifier identifier2: identifiers2)
                    {
                        if(identifier2 instanceof TalkgroupIdentifier tgId2 && tgId2.getValue() == talkgroup1)
                        {
                            return true;
                        }
                        else if(identifier2 instanceof PatchGroupIdentifier pgId2 &&
                                pgId2.getValue().getPatchGroup().getValue() == talkgroup1)
                        {
                            return true;
                        }
                    }
                }
                else if(identifier1 instanceof RadioIdentifier raId1)
                {
                    int radio1 = raId1.getValue();

                    for(Identifier identifier2: identifiers2)
                    {
                        if(identifier2 instanceof RadioIdentifier raId2 && raId2.getValue() == radio1)
                        {
                            return true;
                        }
                    }
                }
            }

            return false;
        }

        /**
         * Indicates whether the playlist keeps this call - i.e. its alias list flags it to be recorded and/or streamed.
         * Only kept calls take part in duplicate detection; a call that is neither recorded nor streamed cannot create
         * a duplicate output, so it is excluded from comparison and can never suppress a kept call.
         */
        private boolean isWanted(AudioSegment audioSegment)
        {
            return audioSegment.recordAudioProperty().get() || audioSegment.hasBroadcastChannels();
        }

        /**
         * Picks which copy of a call is recorded and streamed when a later copy arrives.  The later copy takes over only
         * when the bit error rate of its voice channel is clearly lower than the current pick's.  When either channel
         * has no history yet, the copy that arrived first keeps it.
         * @param first copy of the call, the one that arrived first
         * @param later copy of the call that just arrived
         */
        private void chooseOutput(AudioSegment first, AudioSegment later)
        {
            VoiceChannelHealth health = VoiceChannelHealth.getInstance();
            List<AudioSegment> group = first.getDuplicateGroup();

            if(group.isEmpty())
            {
                group.add(first);
            }

            if(!group.contains(later))
            {
                group.add(later);
            }

            AudioSegment pick = first.getOutputWinner() != null ? first.getOutputWinner() : first;
            Double pickRate = health.getBitErrorRate(pick);
            Double laterRate = health.getBitErrorRate(later);

            if(pickRate != null && laterRate != null && pickRate - laterRate >= VoiceChannelHealth.CLEAR_DIFFERENCE)
            {
                pick.setOutputDuplicate(true);
                later.setOutputDuplicate(false);
                first.setOutputWinner(later);
                pick = later;
            }
            else
            {
                later.setOutputDuplicate(true);
            }

            //Stream column in Now Playing: which copy gets the stream for a streamed talkgroup, otherwise only the
            //bit error rate of each copy's voice channel
            boolean streamed = pick.hasBroadcastChannels();

            for(AudioSegment copy: group)
            {
                health.publish(copy, new AudioSegment.StreamDecision(streamed ? copy == pick : null,
                    health.getBitErrorRate(copy)));
            }
        }

        /**
         * Stream column in Now Playing for copies of a call that duplicate detection leaves alone because the playlist
         * neither records nor streams them: shows each copy's voice channel bit error rate, so the sites can be
         * compared.  Nothing is flagged.
         */
        private void showBitErrorRates(List<AudioSegment> audioSegments)
        {
            VoiceChannelHealth health = VoiceChannelHealth.getInstance();

            for(int x = 0; x < audioSegments.size() - 1; x++)
            {
                AudioSegment first = audioSegments.get(x);

                if(!first.hasAudio())
                {
                    continue;
                }

                for(int y = x + 1; y < audioSegments.size(); y++)
                {
                    AudioSegment second = audioSegments.get(y);

                    if(second.hasAudio() && (!isWanted(first) || !isWanted(second)) &&
                        isOtherSite(first, second) && isDuplicate(first, second))
                    {
                        for(AudioSegment copy: List.of(first, second))
                        {
                            if(copy.getStreamDecision() == null)
                            {
                                health.publish(copy, new AudioSegment.StreamDecision(null,
                                    health.getBitErrorRate(copy)));
                            }
                        }
                    }
                }
            }
        }

        /**
         * True when the two calls are on different voice channels, so a talkgroup simulcast on one channel isn't shown.
         */
        private boolean isOtherSite(AudioSegment first, AudioSegment second)
        {
            String key1 = VoiceChannelHealth.getKey(first.getIdentifierCollection());
            String key2 = VoiceChannelHealth.getKey(second.getIdentifierCollection());
            return key1 != null && key2 != null && !key1.equals(key2);
        }

        /**
         * Processes audio segments to detect duplicates
         */
        private void process()
        {
            mLock.lock();

            try
            {
                //Transfer in newly arrived audio segments
                mAudioSegmentQueue.drainTo(mAudioSegments);

                //Remove any completed audio segments.
                mAudioSegments.removeIf(audioSegment -> {
                    boolean complete = audioSegment.completeProperty().get();

                    if(complete)
                    {
                        audioSegment.decrementConsumerCount();
                    }

                    return complete;
                });

                //Remove any encrypted audio segments.
                mAudioSegments.removeIf(audioSegment -> {
                    boolean encrypted = audioSegment.isEncrypted();

                    if(encrypted)
                    {
                        audioSegment.decrementConsumerCount();
                    }


                    return encrypted;
                });

                //Only check for duplicates if there is more than one call
                if(mAudioSegments.size() > 1)
                {
                    showBitErrorRates(mAudioSegments);

                    List<AudioSegment> duplicates = new ArrayList<>();

                    int currentIndex = 0;
                    while(currentIndex < mAudioSegments.size() - 1)
                    {
                        AudioSegment current = mAudioSegments.get(currentIndex);

                        //Filter-first: only calls the playlist actually keeps (record and/or stream) take part in
                        //duplicate detection. A call that is neither recorded nor streamed cannot produce a duplicate
                        //recording/stream, so it is excluded from the comparison entirely and can never suppress a
                        //call you keep. This removes the collision instead of refereeing it after the fact - an ignored
                        //copy of a talkgroup shared across systems can no longer knock out the copy another system keeps.
                        if(current.hasAudio() && !current.isDuplicate() && isWanted(current))
                        {
                            int checkIndex = currentIndex + 1;

                            while(checkIndex < mAudioSegments.size())
                            {
                                AudioSegment toCheck = mAudioSegments.get(checkIndex);

                                if(!toCheck.isDuplicate() && isWanted(toCheck))
                                {
                                    if(isDuplicate(current, toCheck))
                                    {
                                        //ISSI Call Merge preference: keep the true primary copy over a re-pointed
                                        //source copy, regardless of arrival order.  A merged source copy is tagged;
                                        //the primary copy is not.  When exactly one of the pair is a merged source,
                                        //that one loses.  Otherwise this falls back to first-come (the later-arriving
                                        //toCheck loses), so normal duplicate handling for every other call is unchanged.
                                        AudioSegment loser = toCheck;
                                        boolean issiMerge = current.isIssiMergedSource() != toCheck.isIssiMergedSource();

                                        if(current.isIssiMergedSource() && !toCheck.isIssiMergedSource())
                                        {
                                            loser = current;
                                        }

                                        loser.setDuplicate(true);

                                        //The speaker keeps the copy that arrived first.  Recording and streaming
                                        //take the copy on the voice channel with the clearly lower bit error rate.
                                        if(!issiMerge)
                                        {
                                            chooseOutput(current, toCheck);
                                        }
                                        loser.decrementConsumerCount();
                                        duplicates.add(loser);

                                        //Notify optional listener that we flagged the call as duplicate.
                                        if(mDuplicateCallDetectionListener != null)
                                        {
                                            mDuplicateCallDetectionListener.receive(loser);
                                        }

                                        //If the current (earlier) call is the one we dropped, stop comparing it.
                                        if(loser == current)
                                        {
                                            break;
                                        }
                                    }
                                }

                                checkIndex++;
                            }
                        }

                        currentIndex++;
                    }

                    mAudioSegments.removeAll(duplicates);
                }

                //Finally, if the audio segment queue is now empty, shutdown monitoring until a new segment arrives.
                //The monitor shutdown method has to be called on a separate thread so that we don't kill our current
                // thread and fail to release the lock.
                if(mAudioSegments.isEmpty())
                {
                    ThreadPool.CACHED.submit(this::stopMonitoring);
                }
            }
            catch(Throwable t)
            {
                mLog.error("Unknown error while processing audio segments for duplicate call detection.  Please report " +
                    "this to the developer.", t);
            }
            finally
            {
                mLock.unlock();
            }
        }
    }
}
