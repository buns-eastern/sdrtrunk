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

package io.github.dsheirer.gui.settings.call;

import io.github.dsheirer.controller.channel.Channel;
import io.github.dsheirer.controller.channel.ChannelModel;
import io.github.dsheirer.gui.control.IntegerTextField;
import io.github.dsheirer.gui.nowplaying.RawSignalCaptureDialog;
import io.github.dsheirer.gui.settings.SettingsPage;
import io.github.dsheirer.gui.settings.SettingsPageType;
import io.github.dsheirer.gui.settings.SettingsSection;
import io.github.dsheirer.playlist.PlaylistManager;
import io.github.dsheirer.settings.Settings;
import io.github.dsheirer.settings.swap.VoiceChannelSwapEntry;
import io.github.dsheirer.settings.swap.VoiceChannelSwapSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.stage.Window;
import org.controlsfx.control.ToggleSwitch;

/**
 * Voice Channel Swap settings: the on/off switch and the swap rules.  Changes are stored right away.
 */
public class VoiceChannelSwapSettingsPage extends SettingsPage
{
    static final String TALKGROUP = "Talkgroup";
    static final String SYSTEM = "System";
    static final String BAD_VOICE_CHANNEL = "Bad voice channel (MHz)";
    static final String USE_AUDIO_FROM = "Use audio from";

    private final VoiceChannelSwapSettings mSwapSettings;
    private final ChannelModel mChannelModel;
    private final ObservableList<VoiceChannelSwapEntry> mItems;
    private ToggleSwitch mEnabled;
    private TableView<VoiceChannelSwapEntry> mTable;

    /**
     * Constructs an instance
     * @param settings to edit
     * @param playlistManager for the systems offered in the pickers, or null
     */
    public VoiceChannelSwapSettingsPage(Settings settings, PlaylistManager playlistManager)
    {
        super(SettingsPageType.VOICE_CHANNEL_SWAP, settings);
        mSwapSettings = settings.getVoiceChannelSwapSettings();
        mChannelModel = playlistManager != null ? playlistManager.getChannelModel() : null;
        mItems = FXCollections.observableArrayList(mSwapSettings.getEntries());

        SettingsSection section = addSection(null);
        section.addRow("Turn on voice channel swap", getEnabled());
        section.addContent(getTable());

        Button add = new Button("Add");
        add.setOnAction(e -> onAdd());
        Button remove = new Button("Remove");
        remove.disableProperty().bind(Bindings.isNull(getTable().getSelectionModel().selectedItemProperty()));
        remove.setOnAction(e -> onRemove());
        HBox buttons = new HBox(8, add, remove);
        buttons.setAlignment(Pos.CENTER_LEFT);
        section.addContent(buttons);
        section.addHelp("If the other system doesn't carry the call, the call is kept from the bad channel.");
    }

    ToggleSwitch getEnabled()
    {
        if(mEnabled == null)
        {
            mEnabled = new ToggleSwitch();
            mEnabled.setSelected(mSwapSettings.isEnabled());
            mEnabled.selectedProperty().addListener((o, ov, nv) -> mSwapSettings.setEnabled(nv));
        }

        return mEnabled;
    }

    @SuppressWarnings("unchecked")
    TableView<VoiceChannelSwapEntry> getTable()
    {
        if(mTable == null)
        {
            mTable = new TableView<>(mItems);
            mTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
            mTable.setPlaceholder(new Label(""));
            mTable.setPrefHeight(190);

            TableColumn<VoiceChannelSwapEntry,String> talkgroup = new TableColumn<>(TALKGROUP);
            talkgroup.setCellValueFactory(d -> new SimpleStringProperty(String.valueOf(d.getValue().talkgroup())));
            TableColumn<VoiceChannelSwapEntry,String> system = new TableColumn<>(SYSTEM);
            system.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().system()));
            TableColumn<VoiceChannelSwapEntry,String> frequency = new TableColumn<>(BAD_VOICE_CHANNEL);
            frequency.setCellValueFactory(d -> new SimpleStringProperty(
                RawSignalCaptureDialog.formatMegahertz(d.getValue().frequency())));
            TableColumn<VoiceChannelSwapEntry,String> source = new TableColumn<>(USE_AUDIO_FROM);
            source.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().sourceSystem()));
            mTable.getColumns().addAll(talkgroup, system, frequency, source);
        }

        return mTable;
    }

    ObservableList<VoiceChannelSwapEntry> getItems()
    {
        return mItems;
    }

    private void onAdd()
    {
        Window owner = getScene() != null ? getScene().getWindow() : null;
        showAddDialog(owner, getSystems()).ifPresent(this::add);
    }

    /**
     * Adds the rule and stores the rules
     */
    void add(VoiceChannelSwapEntry entry)
    {
        mItems.add(entry);
        mSwapSettings.setEntries(new ArrayList<>(mItems));
    }

    private void onRemove()
    {
        remove(getTable().getSelectionModel().getSelectedItem());
    }

    /**
     * Removes the rule and stores the rules
     */
    void remove(VoiceChannelSwapEntry entry)
    {
        if(entry != null && mItems.remove(entry))
        {
            mSwapSettings.setEntries(new ArrayList<>(mItems));
        }
    }

    /**
     * Sorted system names from the playlist channels
     */
    List<String> getSystems()
    {
        TreeSet<String> systems = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

        if(mChannelModel != null)
        {
            for(Channel channel: mChannelModel.getChannels())
            {
                if(channel.getSystem() != null && !channel.getSystem().isBlank())
                {
                    systems.add(channel.getSystem());
                }
            }
        }

        return new ArrayList<>(systems);
    }

    /**
     * Shows the dialog to add a rule
     */
    static Optional<VoiceChannelSwapEntry> showAddDialog(Window owner, List<String> systems)
    {
        Dialog<VoiceChannelSwapEntry> dialog = createAddDialog(systems);

        if(owner != null)
        {
            dialog.initOwner(owner);
        }

        return dialog.showAndWait();
    }

    /**
     * Creates the dialog to add a rule.  Add is enabled once every field holds a valid value and the two systems
     * differ.
     */
    static Dialog<VoiceChannelSwapEntry> createAddDialog(List<String> systems)
    {
        Dialog<VoiceChannelSwapEntry> dialog = new Dialog<>();
        dialog.setTitle("Voice Channel Swap");
        ButtonType addType = new ButtonType("Add", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.CANCEL, addType);

        IntegerTextField talkgroup = new IntegerTextField();
        ComboBox<String> system = new ComboBox<>(FXCollections.observableArrayList(systems));
        TextField frequency = new TextField();
        ComboBox<String> source = new ComboBox<>(FXCollections.observableArrayList(systems));
        system.setMaxWidth(Double.MAX_VALUE);
        source.setMaxWidth(Double.MAX_VALUE);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(10));
        addRow(grid, 0, TALKGROUP, talkgroup);
        addRow(grid, 1, SYSTEM, system);
        addRow(grid, 2, BAD_VOICE_CHANNEL, frequency);
        addRow(grid, 3, USE_AUDIO_FROM, source);
        dialog.getDialogPane().setContent(grid);

        Node addButton = dialog.getDialogPane().lookupButton(addType);
        Runnable validate = () -> addButton.setDisable(
            toEntry(talkgroup.getText(), system.getValue(), frequency.getText(), source.getValue()) == null);
        talkgroup.textProperty().addListener((o, ov, nv) -> validate.run());
        system.valueProperty().addListener((o, ov, nv) -> validate.run());
        frequency.textProperty().addListener((o, ov, nv) -> validate.run());
        source.valueProperty().addListener((o, ov, nv) -> validate.run());
        validate.run();

        dialog.setResultConverter(type -> type == addType ?
            toEntry(talkgroup.getText(), system.getValue(), frequency.getText(), source.getValue()) : null);
        return dialog;
    }

    private static void addRow(GridPane grid, int row, String label, Node control)
    {
        grid.add(new Label(label), 0, row);
        grid.add(control, 1, row);
    }

    /**
     * @return the rule for the dialog values, or null when a value is missing or not valid, or both systems are
     * the same
     */
    static VoiceChannelSwapEntry toEntry(String talkgroupText, String system, String frequencyText, String source)
    {
        int talkgroup;

        try
        {
            talkgroup = Integer.parseInt(talkgroupText == null ? "" : talkgroupText.trim());
        }
        catch(NumberFormatException e)
        {
            return null;
        }

        long frequency = frequencyText == null ? 0 : RawSignalCaptureDialog.parseFrequency(frequencyText);
        return VoiceChannelSwapEntry.create(talkgroup, system, frequency, source);
    }
}
