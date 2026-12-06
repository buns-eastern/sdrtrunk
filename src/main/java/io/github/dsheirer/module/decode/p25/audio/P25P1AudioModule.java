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
package io.github.dsheirer.module.decode.p25.audio;

import io.github.dsheirer.dsp.gain.NonClippingGain;
import io.github.dsheirer.alias.AliasList;
import io.github.dsheirer.audio.codec.mbe.ImbeAudioModule;
import io.github.dsheirer.audio.squelch.SquelchState;
import io.github.dsheirer.audio.squelch.SquelchStateEvent;
import io.github.dsheirer.message.IMessage;
import io.github.dsheirer.module.decode.p25.phase1.message.hdu.HDUMessage;
import io.github.dsheirer.module.decode.p25.phase1.message.ldu.LDU1Message;
import io.github.dsheirer.module.decode.p25.phase1.message.ldu.LDU2Message;
import io.github.dsheirer.module.decode.p25.phase1.message.ldu.LDUMessage;
import io.github.dsheirer.settings.Settings;
import io.github.dsheirer.sample.Listener;
import java.util.ArrayList;
import java.util.List;
import jmbe.frame.CorrectedIMBEFrame;

public class P25P1AudioModule extends ImbeAudioModule
{
    //Fixed gain for audio from JMBE 1.x libraries, which have no AGC
    private final NonClippingGain mLegacyGain = new NonClippingGain(5.0f, 0.95f);
    private boolean mEncryptedCall = false;
    private boolean mEncryptedCallStateEstablished = false;

    private SquelchStateListener mSquelchStateListener = new SquelchStateListener();
    private List<LDUMessage> mCachedLDUMessages = new ArrayList<>();

    public P25P1AudioModule(Settings settings, AliasList aliasList)
    {
        super(settings, aliasList);
    }

    @Override
    protected int getTimeslot()
    {
        return 0;
    }

    @Override
    public Listener<SquelchStateEvent> getSquelchStateListener()
    {
        return mSquelchStateListener;
    }

    @Override
    public void reset()
    {
        getIdentifierCollection().clear();
    }

    @Override
    public void start()
    {
    }

    /**
     * Processes call header (HDU) and voice frame (LDU1/LDU2) messages to decode audio and to determine the
     * encrypted audio status of a call event. Only the HDU and LDU2 messages convey encrypted call status. If an
     * LDU1 message is received without a preceding HDU message, then the LDU1 message is cached until the first
     * LDU2 message is received and the encryption state can be determined. Both the LDU1 and the LDU2 message are
     * then processed for audio if the call is unencrypted.
     */
    public void receive(IMessage message)
    {
        if(hasAudioCodec())
        {
            //A valid HDU opens a (new) transmission and carries that transmission's own encryption status. Honor it
            //even mid-squelch-session and re-evaluate, rather than only on the first determination. On a conventional
            //channel where several transmissions share one squelch session, a clear PTT following an encrypted (or
            //mis-flagged) one would otherwise stay muted - the encryption state was locked by the first transmission
            //and only resets when squelch closes. Re-evaluating per HDU also correctly mutes a real encrypted PTT that
            //follows a clear one in the same session, instead of decoding it as garbage.
            if(message instanceof HDUMessage hdu && hdu.isValid())
            {
                mEncryptedCallStateEstablished = true;
                mEncryptedCall = hdu.getHeaderData().isEncryptedAudio();
                mCachedLDUMessages.clear();
                return;
            }

            if(mEncryptedCallStateEstablished)
            {
                if(message instanceof LDUMessage ldu)
                {
                    processAudio(ldu);
                }
            }
            else
            {
                if(message instanceof LDU1Message ldu1)
                {
                    //When we receive an LDU1 message without first receiving the HDU message, cache the LDU1 Message
                    //until we can determine the encrypted call state from the next LDU2 message
                    mCachedLDUMessages.add(ldu1);
                }
                else if(message instanceof LDU2Message ldu2)
                {
                    if(ldu2.getEncryptionSyncParameters().isValid())
                    {
                        mEncryptedCallStateEstablished = true;
                        mEncryptedCall = ldu2.getEncryptionSyncParameters().isEncryptedAudio();
                    }

                    if(mEncryptedCallStateEstablished)
                    {
                        for(LDUMessage cachedLdu : mCachedLDUMessages)
                        {
                            processAudio(cachedLdu);
                        }

                        mCachedLDUMessages.clear();
                        processAudio(ldu2);
                    }
                    else
                    {
                        mCachedLDUMessages.add(ldu2);
                    }
                }
            }
        }
    }

    /**
     * Processes an audio packet by decoding the IMBE audio frames and rebroadcasting them as PCM audio packets.
     */
    private void processAudio(LDUMessage ldu)
    {
        if(!mEncryptedCall)
        {
            List<byte[]> frames = ldu.getIMBEFrames();

            //Frames are error corrected for the voice quality measure.  A JMBE library (version 3+) also synthesizes
            //audio from the corrected frames.
            List<CorrectedIMBEFrame> correctedFrames = ldu.getCorrectedIMBEFrames();

            for(int x = 0; x < frames.size(); x++)
            {
                float[] audio = getAudio(frames.get(x), correctedFrames.get(x));

                //JMBE 1.x libraries have no AGC, so their audio gets the same fixed gain as before.  Version 2 and
                //later libraries set the level with their own AGC.
                if(!isJmbeVersion2())
                {
                    audio = mLegacyGain.apply(audio);
                }

                addAudio(audio);
                addVoiceFrameErrors(correctedFrames.get(x).getErrors()[0]);
            }
        }
        else
        {
            //Encrypted audio processing not implemented
        }
    }

    /**
     * Wrapper for squelch state to process end of call actions.  At call end the encrypted call state established
     * flag is reset so that the encrypted audio state for the next call can be properly detected and we send an
     * END audio packet so that downstream processors like the audio recorder can properly close out a call sequence.
     */
    public class SquelchStateListener implements Listener<SquelchStateEvent>
    {
        @Override
        public void receive(SquelchStateEvent event)
        {
            if(event.getSquelchState() == SquelchState.SQUELCH)
            {
                closeAudioSegment();
                mEncryptedCallStateEstablished = false;
                mEncryptedCall = false;
                mCachedLDUMessages.clear();
            }
        }
    }
}
