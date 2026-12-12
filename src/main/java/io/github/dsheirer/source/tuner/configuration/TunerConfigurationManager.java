/*
 * *****************************************************************************
 * Copyright (C) 2014-2025 Dennis Sheirer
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

package io.github.dsheirer.source.tuner.configuration;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.github.dsheirer.settings.Settings;
import io.github.dsheirer.source.tuner.TunerFactory;
import io.github.dsheirer.source.tuner.Tuner;
import io.github.dsheirer.source.tuner.TunerType;
import io.github.dsheirer.source.tuner.manager.DiscoveredTuner;
import io.github.dsheirer.source.tuner.manager.DiscoveredUSBTuner;
import io.github.dsheirer.source.tuner.manager.IDiscoveredTunerStatusListener;
import io.github.dsheirer.source.tuner.manager.TunerStatus;
import io.github.dsheirer.util.ThreadPool;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Manages settings and configurations for all tuner types.
 */
public class TunerConfigurationManager implements IDiscoveredTunerStatusListener
{
    private static final Logger mLog = LoggerFactory.getLogger(TunerConfigurationManager.class);
    private static final String SETTINGS_FILE_NAME = "tuner_configuration.json";
    private Settings mSettings;
    private List<DisabledTuner> mDisabledTunerList = new ArrayList<>();
    private List<TunerConfiguration> mTunerConfigurations = new ArrayList<>();
    private AtomicBoolean mSavePending = new AtomicBoolean();
    private Lock mLock = new ReentrantLock();
    //Serial number key of each USB tuner found this session, to the USB port that claimed it
    private final Map<String,SerialClaim> mSerialClaims = new ConcurrentHashMap<>();

    /**
     * USB port holding a serial number, and whether the tuner on that port is still running.
     */
    record SerialClaim(String portId, BooleanSupplier active)
    {
    }

    /**
     * Constructs an instance and loads the save configuration state.
     *
     * @param settings to determine directories for accessing files
     */
    public TunerConfigurationManager(Settings settings)
    {
        mSettings = settings;
        load();
    }

    /**
     * Loads settings from the persisted tuner state file
     */
    private void load()
    {
        Path configPath = getConfigurationFilePath();

        if(Files.exists(configPath))
        {
            ObjectMapper objectMapper = new ObjectMapper()
                    .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

            try
            {
                TunerConfigurationState state = objectMapper.readValue(configPath.toFile(), TunerConfigurationState.class);
                mDisabledTunerList.addAll(state.getDisabledTuners());
                mTunerConfigurations.addAll(state.getTunerConfigurations());
            }
            catch(IOException ioe)
            {
                mLog.error("Error loading tuner configuration file", ioe);
            }
        }
    }

    /**
     * Tuner configuration state file (.json).
     */
    private Path getConfigurationFilePath()
    {
        return mSettings.getDirectorySettings().getDirectoryConfiguration().resolve(SETTINGS_FILE_NAME);
    }

    /**
     * Saves the current tuner configuration state to disk.
     */
    private void save()
    {
        TunerConfigurationState state = new TunerConfigurationState();

        mLock.lock();

        try
        {
            state.setDisabledTuners(new ArrayList<>(mDisabledTunerList));
            state.setTunerConfigurations(new ArrayList<>(mTunerConfigurations));
        }
        catch(Exception e)
        {
            mLog.error("Error", e);
        }
        finally
        {
            mLock.unlock();
        }

        ObjectMapper objectMapper = new ObjectMapper();
        objectMapper.enable(SerializationFeature.INDENT_OUTPUT);

        try
        {
            objectMapper.writeValue(getConfigurationFilePath().toFile(), state);
        }
        catch(IOException ioe)
        {
            mLog.error("Error writing tuner configuration state to file [" + getConfigurationFilePath() + "]", ioe);
        }
    }

    /**
     * Schedules a configurations save task.  Subsequent calls to this method will be ignored until the
     * save event occurs, thus limiting repetitive saving to a minimum.
     */
    public void saveConfigurations()
    {
        if(mSavePending.compareAndSet(false, true))
        {
            ThreadPool.SCHEDULED.schedule(new ConfigurationSaveTask(), 2, TimeUnit.SECONDS);
        }
    }

    /**
     * Monitors discovered tuner enabled status and applies configurations or updates disable state of tuners.
     * @param discoveredTuner that has a status change.
     * @param previous tuner status
     * @param current tuner status
     */
    @Override
    public void tunerStatusUpdated(DiscoveredTuner discoveredTuner, TunerStatus previous, TunerStatus current)
    {
        if(current != TunerStatus.ENABLED && discoveredTuner != null)
        {
            //Free the serial number of a tuner that was unplugged or stopped, so it can be found again on another port
            releaseSerials(discoveredTuner.getId());
        }

        if(current == TunerStatus.DISABLED)
        {
            addDisabledTuner(discoveredTuner);
        }
        else if(current == TunerStatus.ENABLED)
        {
            removeDisabledTuner(discoveredTuner);

            if(discoveredTuner.hasTuner())
            {
                TunerType tunerType = discoveredTuner.getTuner().getTunerType();

                //Recording and network tuners' getId() doesn't match the configuration's uniqueID scheme
                if(tunerType != TunerType.RECORDING && tunerType != TunerType.RTL_TCP)
                {
                    TunerConfiguration tunerConfiguration = resolveTunerConfiguration(discoveredTuner, tunerType);

                    if(tunerConfiguration != null)
                    {
                        discoveredTuner.setTunerConfiguration(tunerConfiguration);
                        saveConfigurations();
                    }
                }
            }
        }
    }

    /**
     * Updates the tuner configuration with the current tuner PPM setting so that the value can be stored across
     * sessions.
     * @param discoveredTuner that has an updated PPM value.
     */
    public void updateTunerPPM(DiscoveredTuner discoveredTuner)
    {
        if(discoveredTuner != null)
        {
            TunerType tunerType = discoveredTuner.getTuner().getTunerType();

            //See note in tunerStatusUpdated()
            if(tunerType != TunerType.RECORDING && tunerType != TunerType.RTL_TCP)
            {
                TunerConfiguration tunerConfiguration = resolveTunerConfiguration(discoveredTuner, tunerType);

                if(tunerConfiguration != null)
                {
                    tunerConfiguration.setFrequencyCorrection(discoveredTuner.getTuner().getTunerController().getFrequencyCorrection());
                    saveConfigurations();
                }
            }
        }
    }

    /**
     * Adds the discovered tuner to the list of disabled tuners
     */
    private void addDisabledTuner(DiscoveredTuner discoveredTuner)
    {
        if(!isDisabled(discoveredTuner))
        {
            mLock.lock();

            try
            {
                mDisabledTunerList.add(new DisabledTuner(discoveredTuner.getTunerClass(), discoveredTuner.getId()));
            }
            finally
            {
                mLock.unlock();
            }

            saveConfigurations();
        }
    }

    /**
     * Removes the tuner from the disabled tuners list
     * @param discoveredTuner to remove
     */
    private void removeDisabledTuner(DiscoveredTuner discoveredTuner)
    {
        mLock.lock();

        try
        {
            mDisabledTunerList.removeIf(tuner -> tuner.matches(discoveredTuner));
        }
        finally
        {
            mLock.unlock();
        }

        saveConfigurations();
    }

    /**
     * Indicates if the discovered tuner is disabled.  This method should only be used to determine the disabled state
     * of a tuner when it is added to the system for use, such as tuner discovery at application startup, or for
     * USB tuner hotplug device add notifications.
     *
     * @param discoveredTuner to check for disabled status.
     * @return true if the tuner is supposed to be disabled.
     */
    public boolean isDisabled(DiscoveredTuner discoveredTuner)
    {
        return findDisabledTuner(discoveredTuner) != null;
    }

    /**
     * Finds the disabled tuner that matches the discovered tuner.
     * @param discoveredTuner to search for
     * @return disabled tuner instance or null if the discovered tuner is not currently disabled.
     */
    private DisabledTuner findDisabledTuner(DiscoveredTuner discoveredTuner)
    {
        DisabledTuner found = null;

        mLock.lock();

        try
        {
            for(DisabledTuner disabledTuner: mDisabledTunerList)
            {
                if(disabledTuner.matches(discoveredTuner))
                {
                    found = disabledTuner;
                    break;
                }
            }
        }
        finally
        {
            mLock.unlock();
        }

        return found;
    }

    /**
     * Adds the tuner configuration if one doesn't exist that matches the tuner type and unique id.
     * @param tunerConfiguration to add
     */
    public void addTunerConfiguration(TunerConfiguration tunerConfiguration)
    {
        if(!mTunerConfigurations.stream().filter(config -> config.getTunerType().equals(tunerConfiguration.getTunerType()) &&
                config.getUniqueID().equalsIgnoreCase(tunerConfiguration.getUniqueID())).findFirst().isPresent())
        {
            mTunerConfigurations.add(tunerConfiguration);
            saveConfigurations();
        }
    }

    /**
     * Removes the tuner configuration from this manager.
     * @param tunerConfiguration to remove
     */
    public void removeTunerConfiguration(TunerConfiguration tunerConfiguration)
    {
        mTunerConfigurations.remove(tunerConfiguration);
        saveConfigurations();
    }

    /**
     * Configuration for a discovered tuner.  USB tuners that report a serial number are matched by that serial number
     * first, so their settings follow them to another USB port or another computer.  When there's no configuration
     * for the serial number yet, the configuration saved for the tuner's USB port (the scheme used by earlier builds)
     * is copied to a new configuration for the serial number.  The USB port configuration is left in place so that an
     * earlier build still finds it.
     *
     * Note: this method is not thread-safe.
     */
    public TunerConfiguration resolveTunerConfiguration(DiscoveredTuner discoveredTuner, TunerType tunerType)
    {
        return resolveTunerConfiguration(tunerType, discoveredTuner.getId(), getSerialKey(discoveredTuner));
    }

    /**
     * Configuration for a tuner by serial number key (may be null) and USB port id.  See above.
     */
    TunerConfiguration resolveTunerConfiguration(TunerType tunerType, String portId, String serialKey)
    {
        if(serialKey == null)
        {
            return getTunerConfiguration(tunerType, portId);
        }

        TunerConfiguration bySerial = findTunerConfiguration(tunerType, serialKey);

        if(bySerial != null)
        {
            return bySerial;
        }

        TunerConfiguration byPort = findTunerConfiguration(tunerType, portId);

        if(byPort != null)
        {
            TunerConfiguration copy = copy(byPort, serialKey);

            if(copy != null)
            {
                mLog.info("Tuner settings saved for " + portId + " now also saved for serial number " + serialKey);
                addTunerConfiguration(copy);
                return copy;
            }

            return byPort;
        }

        return getTunerConfiguration(tunerType, serialKey);
    }

    /**
     * Serial number key for a USB tuner, or null when the tuner doesn't report a usable serial number or another
     * connected tuner already uses the same one (some RTL-SDR dongles share a serial number).
     */
    private String getSerialKey(DiscoveredTuner discoveredTuner)
    {
        if(!(discoveredTuner instanceof DiscoveredUSBTuner) || !discoveredTuner.hasTuner())
        {
            return null;
        }

        Tuner tuner = discoveredTuner.getTuner();
        String key;

        try
        {
            key = tuner.getUniqueID();
        }
        catch(Exception e)
        {
            return null;
        }

        if(!isSerialKey(key, tuner.getTunerClass().toString()))
        {
            return null;
        }

        return claimSerial(tuner.getTunerType(), key, discoveredTuner.getId(), discoveredTuner::hasTuner) ? key : null;
    }

    /**
     * Claims a serial number for the tuner on a USB port.  False only when a tuner that is still running on another
     * port already has it (two tuners with the same serial number).  A claim held by a tuner that was unplugged or
     * stopped is taken over, so a tuner moved to another port keeps its settings.
     * @param active tells whether the tuner on this port is still running
     */
    synchronized boolean claimSerial(TunerType tunerType, String serialKey, String portId, BooleanSupplier active)
    {
        String key = tunerType + " " + serialKey.toLowerCase();
        SerialClaim existing = mSerialClaims.get(key);

        if(existing != null && !existing.portId().equals(portId) && isActive(existing))
        {
            mLog.warn("Two tuners report the same serial number [" + serialKey + "] - settings for " + portId +
                " stay with its USB port");
            return false;
        }

        mSerialClaims.put(key, new SerialClaim(portId, active));
        return true;
    }

    private static boolean isActive(SerialClaim claim)
    {
        try
        {
            return claim.active().getAsBoolean();
        }
        catch(Exception e)
        {
            return false;
        }
    }

    /**
     * Frees the serial numbers claimed by the tuner on a USB port.
     */
    void releaseSerials(String portId)
    {
        mSerialClaims.values().removeIf(claim -> claim.portId().equals(portId));
    }

    /**
     * True when the tuner's unique ID is built from a serial number rather than a USB port or a fixed fallback name.
     */
    static boolean isSerialKey(String key, String tunerClass)
    {
        if(key == null || key.isBlank() || key.contains("USB Bus:"))
        {
            return false;
        }

        String trimmed = key.trim();

        if(trimmed.equalsIgnoreCase(tunerClass) || trimmed.equalsIgnoreCase("HydraSDR RFOne") ||
            trimmed.equalsIgnoreCase("Airspy") || trimmed.matches("(?i)RTL-?2832 \\d{1,3}"))
        {
            return false;
        }

        return trimmed.chars().anyMatch(Character::isLetterOrDigit);
    }

    /**
     * Existing configuration for the tuner type and unique ID, or null.
     */
    private TunerConfiguration findTunerConfiguration(TunerType type, String uniqueID)
    {
        return mTunerConfigurations.stream().filter(config -> config.getTunerType().equals(type) &&
            config.getUniqueID() != null && config.getUniqueID().equalsIgnoreCase(uniqueID)).findFirst().orElse(null);
    }

    /**
     * Copy of a configuration with a different unique ID.
     */
    static TunerConfiguration copy(TunerConfiguration configuration, String uniqueID)
    {
        try
        {
            ObjectMapper objectMapper = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
            TunerConfiguration copy = objectMapper.readValue(objectMapper.writeValueAsBytes(configuration),
                TunerConfiguration.class);
            copy.setUniqueID(uniqueID);
            return copy;
        }
        catch(Exception e)
        {
            mLog.error("Couldn't copy tuner settings for " + configuration.getUniqueID(), e);
            return null;
        }
    }

    /**
     * Provides an existing or creates a new tuner configuration for the specified tuner type and unique ID value.
     *
     * Note: this method is not thread-safe.
     */
    public TunerConfiguration getTunerConfiguration(TunerType type, String uniqueID )
    {
        Optional<TunerConfiguration> optional = mTunerConfigurations.stream().filter(config -> config.getTunerType().equals(type) &&
                config.getUniqueID().equalsIgnoreCase(uniqueID)).findFirst();

        if(optional.isPresent())
        {
            return optional.get();
        }

        TunerConfiguration config = TunerFactory.getTunerConfiguration(type, uniqueID);
        addTunerConfiguration(config);
        return config;
    }

    /**
     * Get all tuner configurations that match the specified tuner type.
     * @param tunerType to match
     * @return list of all configurations.
     */
    public List<TunerConfiguration> getTunerConfigurations(TunerType tunerType)
    {
        return mTunerConfigurations.stream().filter(tunerConfiguration -> tunerConfiguration.getTunerType()
                .equals(tunerType)).toList();
    }

    /**
     * Saves the current tuner configuration state and resets the save pending flag
     */
    public class ConfigurationSaveTask implements Runnable
    {
        @Override
        public void run()
        {
            try
            {
                save();
            }
            catch(Exception e)
            {
                mLog.error("Error saving tuner configurations", e);
            }

            mSavePending.set(false);
        }
    }
}
