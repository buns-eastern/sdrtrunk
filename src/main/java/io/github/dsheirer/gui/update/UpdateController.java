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

package io.github.dsheirer.gui.update;

import io.github.dsheirer.update.UpdateException;
import io.github.dsheirer.update.UpdateManager;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Window;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Help menu "Check for updates" and "Previous versions".  Checking and downloading run on a background thread and
 * every failure becomes a message, so a missing connection or a GitHub outage never affects the running application.
 */
public class UpdateController
{
    private static final Logger mLog = LoggerFactory.getLogger(UpdateController.class);
    private static final String CHECK_TITLE = "Check for updates";
    private static final String PREVIOUS_TITLE = "Previous versions";
    private static final int WHATS_NEW_MAX_LINES = 15;

    private final Window mOwner;
    private final Runnable mExitApplication;
    private final AtomicBoolean mBusy = new AtomicBoolean();

    /**
     * @param owner window for the dialogs
     * @param exitApplication closes the application without asking (JavaFX thread)
     */
    public UpdateController(Window owner, Runnable exitApplication)
    {
        mOwner = owner;
        mExitApplication = exitApplication;
    }

    /**
     * Checks for a newer build.  JavaFX thread.
     */
    public void checkForUpdates()
    {
        if(!mBusy.compareAndSet(false, true))
        {
            return;
        }

        Thread thread = new Thread(() -> {
            try
            {
                UpdateManager manager = UpdateManager.create();
                UpdateManager.Release release = manager.check();
                Platform.runLater(() -> showCheckResult(manager, release));
            }
            catch(UpdateException e)
            {
                mLog.info("Update check failed - " + e.getMessage());
                Platform.runLater(() -> {
                    mBusy.set(false);
                    showProblem(e.getReason());
                });
            }
            catch(Throwable t)
            {
                mLog.warn("Update check failed", t);
                Platform.runLater(() -> {
                    mBusy.set(false);
                    showProblem(UpdateException.Reason.NO_CONNECTION);
                });
            }
        }, "sdrtrunk update check");
        thread.setDaemon(true);
        thread.start();
    }

    private void showCheckResult(UpdateManager manager, UpdateManager.Release release)
    {
        if(!release.newer())
        {
            mBusy.set(false);
            String id = manager.getLocalId() != null ? manager.getLocalId() : release.buildId();
            Alert alert = alert(Alert.AlertType.INFORMATION, "SDRTrunk is up to date",
                "You have the newest version, " + id + ".", CHECK_TITLE);
            alert.getButtonTypes().setAll(new ButtonType("OK", ButtonBar.ButtonData.OK_DONE));
            alert.show();
            return;
        }

        ButtonType notNow = new ButtonType("Not now", ButtonBar.ButtonData.CANCEL_CLOSE);
        ButtonType updateNow = new ButtonType("Update now", ButtonBar.ButtonData.OK_DONE);
        Dialog<ButtonType> dialog = dialog(CHECK_TITLE, "A new version of SDRTrunk is ready");

        GridPane versions = new GridPane();
        versions.setHgap(16);
        versions.setVgap(4);
        versions.addRow(0, new Label("You have"), new Label(manager.getLocalId() != null ? manager.getLocalId() : ""));
        versions.addRow(1, new Label("New version"), new Label(release.buildId()));

        VBox content = new VBox(12, versions);

        if(!release.whatsNew().isEmpty())
        {
            VBox list = new VBox(2);
            List<String> items = release.whatsNew();

            for(int x = 0; x < items.size() && x < WHATS_NEW_MAX_LINES; x++)
            {
                Label item = new Label("• " + items.get(x));
                item.setWrapText(true);
                list.getChildren().add(item);
            }

            ScrollPane scroll = new ScrollPane(list);
            scroll.setFitToWidth(true);
            scroll.setPrefViewportHeight(Math.min(items.size(), WHATS_NEW_MAX_LINES) * 22);
            scroll.setMaxHeight(240);
            content.getChildren().addAll(new Label("What's new:"), scroll);
        }

        Label note = new Label("SDRTrunk will close and start again. Calls are missed while it restarts.");
        note.setWrapText(true);
        content.getChildren().add(note);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes().setAll(notNow, updateNow);

        if(dialog.showAndWait().orElse(notNow) == updateNow)
        {
            download(manager, release);
        }
        else
        {
            mBusy.set(false);
        }
    }

    private void download(UpdateManager manager, UpdateManager.Release release)
    {
        AtomicBoolean cancelled = new AtomicBoolean();
        ButtonType cancel = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
        Dialog<ButtonType> dialog = dialog(CHECK_TITLE, "Downloading " + release.buildId() + "…");
        dialog.initModality(Modality.NONE);
        ProgressBar bar = new ProgressBar(0);
        bar.setMaxWidth(Double.MAX_VALUE);
        Label amount = new Label();
        amount.setWrapText(true);
        dialog.getDialogPane().setContent(new VBox(10, bar, amount));
        dialog.getDialogPane().getButtonTypes().setAll(cancel);
        dialog.setOnHidden(event -> cancelled.set(true));
        updateAmount(amount, bar, 0, -1);
        dialog.show();

        AtomicBoolean uiPending = new AtomicBoolean();

        Thread thread = new Thread(() -> {
            try
            {
                manager.install(release, (bytes, total) -> {
                    if(uiPending.compareAndSet(false, true))
                    {
                        Platform.runLater(() -> {
                            uiPending.set(false);
                            updateAmount(amount, bar, bytes, total);
                        });
                    }
                }, cancelled::get);

                Platform.runLater(() -> {
                    dialog.setOnHidden(null);
                    dialog.close();
                    mBusy.set(false);
                    showReady(manager, release.buildId());
                });
            }
            catch(CancellationException e)
            {
                mLog.info("Update download cancelled");
                Platform.runLater(() -> mBusy.set(false));
            }
            catch(UpdateException e)
            {
                mLog.warn("Update didn't install - " + e.getMessage());
                Platform.runLater(() -> {
                    dialog.setOnHidden(null);
                    dialog.close();
                    mBusy.set(false);
                    showProblem(e.getReason());
                });
            }
            catch(Throwable t)
            {
                mLog.warn("Update didn't install", t);
                Platform.runLater(() -> {
                    dialog.setOnHidden(null);
                    dialog.close();
                    mBusy.set(false);
                    showProblem(UpdateException.Reason.DOWNLOAD_STOPPED);
                });
            }
        }, "sdrtrunk update download");
        thread.setDaemon(true);
        thread.start();
    }

    private static void updateAmount(Label amount, ProgressBar bar, long bytes, long total)
    {
        long mb = Math.round(bytes / 1048576.0);

        if(total > 0)
        {
            bar.setProgress(Math.min(1.0, bytes / (double)total));
            amount.setText(mb + " of " + Math.round(total / 1048576.0) +
                " MB. SDRTrunk keeps running until this finishes.");
        }
        else
        {
            bar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
            amount.setText(mb + " MB. SDRTrunk keeps running until this finishes.");
        }
    }

    private void showReady(UpdateManager manager, String buildId)
    {
        ButtonType later = new ButtonType("Later", ButtonBar.ButtonData.CANCEL_CLOSE);
        ButtonType restart = new ButtonType("Restart now", ButtonBar.ButtonData.OK_DONE);
        Dialog<ButtonType> dialog = dialog(CHECK_TITLE, "Update downloaded");
        Label text = new Label("SDRTrunk will close and start " + buildId + ".");
        text.setWrapText(true);
        Label note = new Label("Later: the new version starts the next time SDRTrunk opens.");
        note.setWrapText(true);
        note.setStyle("-fx-opacity: 0.75;");
        dialog.getDialogPane().setContent(new VBox(12, text, note));
        dialog.getDialogPane().getButtonTypes().setAll(later, restart);

        if(dialog.showAndWait().orElse(later) == restart)
        {
            restart(manager);
        }
    }

    /**
     * Shows the saved versions and switches to the one picked.  JavaFX thread.
     */
    public void showPreviousVersions()
    {
        UpdateManager manager;

        try
        {
            manager = UpdateManager.create();
        }
        catch(Throwable t)
        {
            mLog.warn("Couldn't read the versions folder", t);
            showNoPreviousVersions();
            return;
        }

        List<String> versions = manager.getVersions().getVersions();
        String running = manager.getRunningVersionFolderId();

        if(versions.isEmpty() || (versions.size() == 1 && versions.getFirst().equals(running)))
        {
            showNoPreviousVersions();
            return;
        }

        ButtonType cancel = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
        ButtonType use = new ButtonType("Use this version", ButtonBar.ButtonData.OK_DONE);
        Dialog<ButtonType> dialog = dialog(PREVIOUS_TITLE, "Go back to an earlier version");
        ToggleGroup group = new ToggleGroup();
        VBox list = new VBox(6);
        String selected = running != null ? running : manager.getVersions().getCurrent().orElse(versions.getFirst());

        for(String id : versions)
        {
            RadioButton button = new RadioButton(id.equals(running) ? id + " (running now)" : id);
            button.setUserData(id);
            button.setToggleGroup(group);
            button.setSelected(id.equals(selected));
            list.getChildren().add(button);
        }

        Label note = new Label("SDRTrunk will close and start the version you pick.");
        note.setWrapText(true);
        dialog.getDialogPane().setContent(new VBox(12, list, note));
        dialog.getDialogPane().getButtonTypes().setAll(cancel, use);
        String runningId = running;
        dialog.getDialogPane().lookupButton(use).disableProperty().bind(group.selectedToggleProperty().isNull()
            .or(Bindings.createBooleanBinding(() -> group.getSelectedToggle() != null &&
                group.getSelectedToggle().getUserData().equals(runningId), group.selectedToggleProperty())));

        if(dialog.showAndWait().orElse(cancel) == use && group.getSelectedToggle() != null)
        {
            String id = (String)group.getSelectedToggle().getUserData();

            try
            {
                manager.select(id);
                restart(manager);
            }
            catch(Exception e)
            {
                mLog.warn("Couldn't switch to version " + id, e);
            }
        }
    }

    private void showNoPreviousVersions()
    {
        Alert alert = alert(Alert.AlertType.INFORMATION, null,
            "No earlier versions are saved yet. They appear here after your first update.", PREVIOUS_TITLE);
        alert.getButtonTypes().setAll(new ButtonType("OK", ButtonBar.ButtonData.OK_DONE));
        alert.show();
    }

    /**
     * Starts the restart helper and closes the application.  When the helper can't start, the application keeps
     * running and the new version starts the next time SDRTrunk opens.
     */
    private void restart(UpdateManager manager)
    {
        try
        {
            manager.startRestartHelper();
            mExitApplication.run();
        }
        catch(Exception e)
        {
            mLog.warn("Couldn't start the restart helper", e);
            Alert alert = alert(Alert.AlertType.INFORMATION, "Update downloaded",
                "Later: the new version starts the next time SDRTrunk opens.", CHECK_TITLE);
            alert.getButtonTypes().setAll(new ButtonType("OK", ButtonBar.ButtonData.OK_DONE));
            alert.show();
        }
    }

    private void showProblem(UpdateException.Reason reason)
    {
        String header;
        String text;

        switch(reason)
        {
            case DOWNLOAD_STOPPED ->
            {
                header = "Update didn't download";
                text = "The download stopped before it finished. Nothing was changed. Try again later.";
            }
            case CHECK_FAILED ->
            {
                header = "Update didn't download";
                text = "The downloaded file didn't pass its safety check. Nothing was changed. Try again later.";
            }
            case DISK_SPACE ->
            {
                header = "Update didn't download";
                text = "There isn't enough free disk space for the update. Free up about 500 MB and try again.";
            }
            default ->
            {
                header = "Couldn't check for updates";
                text = "SDRTrunk couldn't reach GitHub. Check your internet connection and try again.";
            }
        }

        Alert alert = alert(Alert.AlertType.WARNING, header, text, CHECK_TITLE);
        alert.getButtonTypes().setAll(new ButtonType("OK", ButtonBar.ButtonData.OK_DONE));
        alert.show();
    }

    private Alert alert(Alert.AlertType type, String header, String text, String title)
    {
        Alert alert = new Alert(type, text);
        alert.setTitle(title);
        alert.setHeaderText(header);
        alert.initOwner(mOwner);
        alert.getDialogPane().setMinWidth(460);
        return alert;
    }

    private Dialog<ButtonType> dialog(String title, String header)
    {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(title);
        dialog.setHeaderText(header);
        dialog.initOwner(mOwner);
        dialog.getDialogPane().setMinWidth(460);
        return dialog;
    }
}
