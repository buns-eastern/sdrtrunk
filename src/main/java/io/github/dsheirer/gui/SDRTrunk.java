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
package io.github.dsheirer.gui;

import io.github.dsheirer.alias.AliasModel;
import io.github.dsheirer.audio.DuplicateCallDetector;
import io.github.dsheirer.audio.broadcast.AudioStreamingManager;
import io.github.dsheirer.audio.broadcast.BroadcastFormat;
import io.github.dsheirer.audio.playback.AudioPlaybackManager;
import io.github.dsheirer.controller.channel.Channel;
import io.github.dsheirer.controller.channel.ChannelAutoStartWindow;
import io.github.dsheirer.controller.channel.ChannelException;
import io.github.dsheirer.controller.channel.ChannelSelectionManager;
import io.github.dsheirer.eventbus.MyEventBus;
import io.github.dsheirer.gui.settings.CalibrateRequest;
import io.github.dsheirer.gui.settings.calibration.CalibrationDialog;
import io.github.dsheirer.gui.theme.ThemeManager;
import io.github.dsheirer.health.HealthRegistry;
import io.github.dsheirer.icon.IconModel;
import io.github.dsheirer.log.ApplicationLog;
import io.github.dsheirer.map.MapService;
import io.github.dsheirer.module.log.EventLogManager;
import io.github.dsheirer.module.decode.p25.phase1.ImbeStreamManager;
import io.github.dsheirer.module.decode.p25.phase1.NetworkStreamManager;
import io.github.dsheirer.monitor.StallWatch;
import io.github.dsheirer.monitor.StartupWatch;
import io.github.dsheirer.module.decode.p25.phase1.PcmStreamManager;
import io.github.dsheirer.module.decode.p25.phase1.StandaloneChannelStreamManager;
import io.github.dsheirer.monitor.DiagnosticMonitor;
import io.github.dsheirer.monitor.ResourceMonitor;
import io.github.dsheirer.playlist.PlaylistManager;
import io.github.dsheirer.settings.Settings;
import io.github.dsheirer.properties.SystemProperties;
import io.github.dsheirer.record.AudioRecordingManager;
import io.github.dsheirer.sample.Listener;
import io.github.dsheirer.source.tuner.Tuner;
import io.github.dsheirer.source.tuner.TunerEvent;
import io.github.dsheirer.source.tuner.manager.TunerManager;
import io.github.dsheirer.source.tuner.ui.TunerSpectralDisplayManager;
import io.github.dsheirer.util.DuplicateLibraryDetector;
import io.github.dsheirer.util.ThreadPool;
import io.github.dsheirer.vector.calibrate.CalibrationManager;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class SDRTrunk implements Listener<TunerEvent>
{
    private final static Logger mLog = LoggerFactory.getLogger(SDRTrunk.class);

    private AudioRecordingManager mAudioRecordingManager;
    private io.github.dsheirer.discovery.DiscoveryManager mDiscoveryManager;
    private AudioStreamingManager mAudioStreamingManager;
    private DiagnosticMonitor mDiagnosticMonitor;
    private IconModel mIconModel = new IconModel();
    private PlaylistManager mPlaylistManager;
    private MainWindow mMainWindow;
    private WindowManager mWindowManager;
    private Settings mSettings = new Settings();
    private TunerManager mTunerManager;
    private ApplicationLog mApplicationLog;
    private ResourceMonitor mResourceMonitor;

    public SDRTrunk()
    {
        try
        {
            initialize();
        }
        catch(Throwable t)
        {
            startupFailed(t);
        }
    }

    /**
     * Creates and starts the application components and shows the main window.
     */
    private void initialize() throws Exception
    {
        if(!GraphicsEnvironment.isHeadless())
        {
            //Initialize the theme manager before any windows are created so that the chosen theme applies to the
            //first window.
            ThemeManager.getInstance().initialize(mSettings);
        }

        mApplicationLog = new ApplicationLog(mSettings);
        mApplicationLog.start();

        //Records what startup is doing if it's slow (ie no internet connection) - writes nothing on a normal start
        StartupWatch.start(mSettings.getDirectorySettings().getDirectoryApplicationLog());

        Map<String,List<String>> duplicateLibraries = DuplicateLibraryDetector.findDuplicates();

        if(!duplicateLibraries.isEmpty())
        {
            mLog.warn("More than one version of these libraries is in the library folder [" +
                    DuplicateLibraryDetector.getFolder(duplicateLibraries) + "].  This happens when a new version of " +
                    "sdrtrunk is unzipped over an older one, and it can load the older library code.  Delete the " +
                    "sdrtrunk folder and unzip the release into an empty folder.\n" +
                    DuplicateLibraryDetector.describe(duplicateLibraries));
        }

        //Start the PCM JSON stream TCP server (port 9503 by default) at app startup if enabled.
        //This makes the listener available immediately and independent of channel types -- previously
        //the server was only lazily started by P25 Phase 1 channel setup, so a setup with only NBFM,
        //AM, DMR, P25 Phase 2, etc. channels would never open the port and clients would get
        //connection refused indefinitely.  Once running, every protocol broadcasts through it because
        //all audio modules extend AbstractAudioModule, which owns the broadcast call sites.
        if(mSettings.getPcmStreamSettings().isEnabled())
        {
            int pcmPort = mSettings.getPcmStreamSettings().getPort();
            PcmStreamManager.getInstance(pcmPort);
        }

        //Start the Standalone Channel Heartbeat TCP server (port 9504 by default) at app startup if enabled,
        //so the listener is open immediately and independent of channel lifecycle.
        if(mSettings.getStandaloneStreamSettings().isEnabled())
        {
            int standalonePort = mSettings.getStandaloneStreamSettings().getPort();
            StandaloneChannelStreamManager.getInstance(standalonePort);
        }

        //Start the event/raw-message stream servers (ports 9500/9501 by default) and the IMBE frame
        //stream server (port 9502 by default) at app startup when enabled -- same rationale as the PCM
        //server above: the listeners open at launch and stay open, independent of channel lifecycle,
        //so clients never see connection-refused while waiting for the first qualifying channel to start.
        if(mSettings.getNetworkStreamSettings().isEnabled())
        {
            NetworkStreamManager.getInstance(mSettings.getNetworkStreamSettings().getEventPort(),
                mSettings.getNetworkStreamSettings().getRawPort());
        }

        if(mSettings.getImbeStreamSettings().isEnabled())
        {
            ImbeStreamManager.getInstance(mSettings.getImbeStreamSettings().getPort());
        }

        mResourceMonitor = new ResourceMonitor(mSettings);

        ThreadPool.logSettings();

        //Load properties file
        loadProperties();

        //Log current properties setting
        SystemProperties.getInstance().logCurrentSettings();


        mTunerManager = new TunerManager(mSettings);
        mTunerManager.start();
        HealthRegistry.getInstance().setTunerManager(mTunerManager);

        AliasModel aliasModel = new AliasModel();
        EventLogManager eventLogManager = new EventLogManager(aliasModel, mSettings);
        mPlaylistManager = new PlaylistManager(mSettings, mTunerManager, aliasModel, eventLogManager, mIconModel);

        //Provides the tuner UI with the ability to take tuners in and out of service for channel allocation
        io.github.dsheirer.source.tuner.manager.TunerServiceManager.initialize(mPlaylistManager);

        boolean headless = GraphicsEnvironment.isHeadless();

        mDiagnosticMonitor = new DiagnosticMonitor(mSettings, mPlaylistManager.getChannelProcessingManager(),
                mTunerManager, headless);
        mDiagnosticMonitor.start();

        if(!headless)
        {
            mWindowManager = new WindowManager(mSettings, mTunerManager, mPlaylistManager);
        }

        CalibrationManager calibrationManager = CalibrationManager.getInstance(mSettings);
        final boolean calibrating = !calibrationManager.isCalibrated() &&
            !mSettings.getVectorCalibrationSettings().isHideCalibrationDialog();

        new ChannelSelectionManager(mPlaylistManager.getChannelModel());

        AudioPlaybackManager audioPlaybackManager = new AudioPlaybackManager(mSettings);

        mAudioRecordingManager = new AudioRecordingManager(mSettings);
        mAudioRecordingManager.start();

        mAudioStreamingManager = new AudioStreamingManager(mPlaylistManager.getBroadcastModel(), BroadcastFormat.MP3,
            mSettings);
        mAudioStreamingManager.start();

        DuplicateCallDetector duplicateCallDetector = new DuplicateCallDetector(mSettings);

        //ISSI Call Merge must run before the duplicate detector and streaming so a matched source call is
        //re-pointed to its primary identity first.  Inert unless the feature is enabled with entries configured.
        io.github.dsheirer.audio.IssiCallMergeManager issiCallMergeManager = new io.github.dsheirer.audio.IssiCallMergeManager(
            mSettings, mPlaylistManager.getAliasModel(), mPlaylistManager.getChannelModel());
        mPlaylistManager.getChannelProcessingManager().addAudioSegmentListener(issiCallMergeManager);

        //Voice Channel Swap runs next, ahead of the duplicate detector, recording and streaming, so it can mark a
        //bad voice channel call before any of them act on it.  Stand-in calls go to recording and streaming only.
        //Inert unless turned on with rules.
        io.github.dsheirer.audio.VoiceChannelSwapManager voiceChannelSwapManager =
            new io.github.dsheirer.audio.VoiceChannelSwapManager(mSettings::getVoiceChannelSwapSettings,
                java.util.List.of(mAudioRecordingManager, mAudioStreamingManager));
        voiceChannelSwapManager.start();
        mPlaylistManager.getChannelProcessingManager().addAudioSegmentListener(voiceChannelSwapManager);

        mPlaylistManager.getChannelProcessingManager().addAudioSegmentListener(duplicateCallDetector);
        mPlaylistManager.getChannelProcessingManager().addAudioSegmentListener(audioPlaybackManager);
        mPlaylistManager.getChannelProcessingManager().addAudioSegmentListener(mAudioRecordingManager);
        mPlaylistManager.getChannelProcessingManager().addAudioSegmentListener(mAudioStreamingManager);

        MapService mapService = new MapService(aliasModel, mIconModel);
        mPlaylistManager.getChannelProcessingManager().addDecodeEventListener(mapService);

        if(!headless)
        {
            //Signal discovery (only with a screen, as before).  A failure here never stops startup.
            try
            {
                mDiscoveryManager = new io.github.dsheirer.discovery.DiscoveryManager(mTunerManager, mPlaylistManager,
                    mSettings);
            }
            catch(Throwable t)
            {
                mLog.error("Error creating signal discovery", t);
            }
        }

        if(!headless)
        {
            //The main window's status bar starts the resource monitor while it shows resource usage
            //Saves a thread snapshot to the log folder if the user interface freezes or a channel stalls
            FxToolkit.ensureStarted();
            StallWatch.start(mSettings.getDirectorySettings().getDirectoryApplicationLog());
            //Bundled font, so the user interface looks the same on every operating system
            FxToolkit.callAndWait(() -> {
                ThemeManager.getInstance().loadFonts();
                return null;
            });

            mMainWindow = FxToolkit.callAndWait(() -> new MainWindow(mSettings, mPlaylistManager,
                mTunerManager, audioPlaybackManager, aliasModel, mIconModel, mapService, mResourceMonitor,
                mDiagnosticMonitor, this::processShutdown));

            if(mDiscoveryManager != null)
            {
                FxToolkit.callAndWait(() -> {
                    mMainWindow.addDiscoveryTab(mDiscoveryManager);
                    return null;
                });
            }

            StartupWatch.finished();
        }

        TunerSpectralDisplayManager tunerSpectralDisplayManager = new TunerSpectralDisplayManager(
            mMainWindow != null ? mMainWindow.getSpectralDisplay() : null, mPlaylistManager,
            mTunerManager.getDiscoveredTunerModel());
        mTunerManager.getDiscoveredTunerModel().addListener(tunerSpectralDisplayManager);
        mTunerManager.getDiscoveredTunerModel().addListener(this);

        mPlaylistManager.init();

        if(headless)
        {
            mLog.info("starting main application headless");

            //There's no calibration dialog when headless, so calibrate here, before any channels start, otherwise
            //every operation would stay on the scalar implementation
            if(calibrationManager.isVectorEnabled() && !calibrationManager.isCalibrated())
            {
                calibrationManager.calibrate();
            }

            autoStartChannels();
            return;
        }

        mLog.info("starting main application gui");

        Platform.runLater(() -> {
            try
            {
                mMainWindow.show();

                //The JVM only closes the splash screen when the first AWT window shows, so close it here.
                Splash.close();
                Tuner tuner = tunerSpectralDisplayManager.showFirstTuner();

                if(tuner != null)
                {
                    mMainWindow.updateTitle(tuner.getPreferredName());
                }

                if(!duplicateLibraries.isEmpty())
                {
                    mMainWindow.showDuplicateLibraries(DuplicateLibraryDetector.describe(duplicateLibraries),
                        String.valueOf(DuplicateLibraryDetector.getFolder(duplicateLibraries)));
                }

                //"Close SDRTrunk Now" after staging a restore closes the application the normal way
                io.github.dsheirer.gui.settings.backup.BackupSettingsPage.setCloseApplicationHandler(() ->
                    Platform.runLater(() -> mMainWindow.exitApplication()));

                //Result of a restore that was applied at this start
                if(io.github.dsheirer.gui.settings.backup.BackupSettingsPage.hasStartupResults())
                {
                    Platform.runLater(() -> io.github.dsheirer.gui.settings.backup.BackupSettingsPage
                        .showStartupResults(mMainWindow.getStage()));
                }
            }
            catch(Exception e)
            {
                if(!mMainWindow.getStage().isShowing())
                {
                    //The main window didn't open, so the user has no way to close the application.
                    ThreadPool.CACHED.submit(() -> startupFailed(e));
                    return;
                }

                mLog.error("Error while starting the application", e);
            }

            if(calibrating)
            {
                //Show the calibration dialog after the main window is showing
                Platform.runLater(() -> {
                    CalibrationDialog calibrationDialog = mWindowManager.getCalibrationDialog(mSettings);
                    Optional<ButtonType> calibrate = calibrationDialog.showAndWait();

                    if(calibrate.isPresent() && calibrate.get().getText().equals("Calibrate"))
                    {
                        //Opens the Performance settings page and starts calibrating, then auto-starts channels.  No
                        //channels or tuner channelizers exist yet, so they all use the new calibrations.
                        MyEventBus.getGlobalEventBus().post(new CalibrateRequest(this::autoStartChannels));
                    }
                    else
                    {
                        autoStartChannels();
                    }
                });
            }
            else
            {
                autoStartChannels();
            }
        });
    }

    /**
     * Shows a dialog that lists the channels that have been designated for auto-start, sorted by auto-start order and
     * allows the user to start now, cancel, or allow the timer to expire and then start the channels.  The dialog will
     * only show if there are one ore more channels designated for auto-start.
     */
    private void autoStartChannels()
    {
        List<Channel> channels = mPlaylistManager.getChannelModel().getAutoStartChannels();

        if(channels.size() > 0)
        {
            if(GraphicsEnvironment.isHeadless())
            {
                for(Channel channel: channels)
                {
                    try
                    {
                        mLog.info("Auto-starting channel " + channel.getName());
                        mPlaylistManager.getChannelProcessingManager().start(channel);
                    }
                    catch(ChannelException ce)
                    {
                        mLog.error("Channel: " + channel.getName() + " auto-start failed: " + ce.getMessage());
                    }
                }
            }
            else
            {
                Platform.runLater(() -> new ChannelAutoStartWindow(mPlaylistManager.getChannelProcessingManager(),
                    channels, mSettings, mMainWindow != null ? mMainWindow.getStage() : null).show());
            }
        }
    }

    /**
     * Performs shutdown operations
     */
    private void processShutdown()
    {
        mLog.info("Application shutdown started ...");
        mDiagnosticMonitor.stop();
        mLog.info("Stopping spectral display ...");

        if(mMainWindow != null)
        {
            mMainWindow.dispose();
        }

        if(mWindowManager != null)
        {
            mWindowManager.shutdown();
        }

        mLog.info("Stopping channels ...");
        if(mDiscoveryManager != null)
        {
            try
            {
                mDiscoveryManager.shutdown();
            }
            catch(Throwable t)
            {
                mLog.error("Error shutting down signal discovery", t);
            }
        }

        mPlaylistManager.getChannelProcessingManager().shutdown();
        mAudioRecordingManager.stop();
        mResourceMonitor.stop();

        mLog.info("Stopping tuners ...");
        mTunerManager.stop();
        mLog.info("Shutdown complete.");
        mApplicationLog.stop();
    }

    /**
     * Loads the application properties file from the user's home directory,
     * creating the properties file for the first-time, if necessary
     */
    private void loadProperties()
    {
        Path propertiesPath = mSettings.getDirectorySettings().getDirectoryApplicationRoot().resolve("SDRTrunk.properties");

        if(!Files.exists(propertiesPath))
        {
            try
            {
                mLog.info("SDRTrunk - creating application properties file [" + propertiesPath.toAbsolutePath() + "]");
                Files.createFile(propertiesPath);
            }
            catch(IOException e)
            {
                mLog.error("SDRTrunk - couldn't create application properties file [" + propertiesPath.toAbsolutePath(), e);
            }
        }

        if(Files.exists(propertiesPath))
        {
            SystemProperties.getInstance().load(propertiesPath);
        }
        else
        {
            mLog.error("SDRTrunk - couldn't find or recreate the SDRTrunk application properties file");
        }
    }

    /**
     * Gets (or creates) the SDRTRunk application home directory.
     *
     * Note: the user can change this setting to allow log files and other
     * files to reside elsewhere on the file system.
     */
    private Path getHomePath()
    {
        Path homePath = FileSystems.getDefault()
            .getPath(System.getProperty("user.home"), "SDRTrunk");

        if(!Files.exists(homePath))
        {
            try
            {
                Files.createDirectory(homePath);

                mLog.info("SDRTrunk - created application home directory [" +
                    homePath.toString() + "]");
            }
            catch(Exception e)
            {
                homePath = null;

                mLog.error("SDRTrunk: exception while creating SDRTrunk home " +
                    "directory in the user's home directory", e);
            }
        }

        return homePath;
    }

    @Override
    public void receive(TunerEvent event)
    {
        if(mMainWindow != null)
        {
            mMainWindow.receive(event);
        }
    }

    /**
     * Handles an error that stops the application from starting.  Stops the tuners that already started, so that they
     * are released for the next start, then reports the error and exits.  Without this, the threads that the
     * application started before the error keep the JVM running with no main window and the splash screen showing.
     * @param t error
     */
    private void startupFailed(Throwable t)
    {
        mLog.error("sdrtrunk failed to start", t);

        if(mTunerManager != null)
        {
            try
            {
                mTunerManager.stop();
            }
            catch(Throwable t2)
            {
                mLog.error("Error stopping tuners after the startup error", t2);
            }
        }

        String logsDirectory = null;

        try
        {
            logsDirectory = mSettings.getDirectorySettings().getDirectoryApplicationLog().toString();
        }
        catch(Throwable t2)
        {
            //Not available - the dialog leaves out the log location
        }

        if(mApplicationLog != null)
        {
            mApplicationLog.stop();
        }

        exitAfterStartupError(t, logsDirectory);
    }

    /**
     * Closes the splash screen, shows the startup error to the user and exits the JVM with a non-zero status.
     * @param t error
     * @param logsDirectory where the application log is, or null if not known.
     */
    private static void exitAfterStartupError(Throwable t, String logsDirectory)
    {
        //The application log may not be running yet, so also write the error to the console.
        System.err.println("sdrtrunk failed to start");
        t.printStackTrace();

        Splash.close();

        if(FxToolkit.isStarted())
        {
            String message = "sdrtrunk couldn't start because of this error:\n\n" + t +
                (logsDirectory != null ? "\n\nThe application log has the details:\n" + logsDirectory : "") +
                "\n\nSee Help / Support on the sdrtrunk wiki for help.";

            CountDownLatch latch = new CountDownLatch(1);

            try
            {
                Platform.runLater(() -> {
                    try
                    {
                        Alert alert = new Alert(Alert.AlertType.ERROR, message);
                        alert.setTitle("sdrtrunk Startup Error");
                        alert.setHeaderText("sdrtrunk couldn't start");
                        ApplicationIcons.apply((javafx.stage.Stage)alert.getDialogPane().getScene().getWindow());
                        alert.showAndWait();
                    }
                    finally
                    {
                        latch.countDown();
                    }
                });
                latch.await();
            }
            catch(Throwable t2)
            {
                t2.printStackTrace();
            }
        }

        System.exit(1);
    }

    /**
     * Launch the application.
     */
    public static void main(String[] args)
    {
        //A restore staged from Settings > Backup & Migrate is applied here, before any settings, playlist,
        //tuner settings or icons are loaded
        io.github.dsheirer.settings.backup.BackupManager.applyPendingRestore();

        String version = SDRTrunk.class.getPackage().getImplementationVersion();
        Splash.showVersion(version != null ? "v" + version : null);

        if(!GraphicsEnvironment.isHeadless())
        {
            try
            {
                FxToolkit.ensureStarted();
            }
            catch(Throwable t)
            {
                exitAfterStartupError(t, null);
            }
        }

        try
        {
            new SDRTrunk();
        }
        catch(Throwable t)
        {
            //An error creating the SDRTrunk fields, before the constructor's own startup error handling runs.
            exitAfterStartupError(t, null);
        }
    }
}
