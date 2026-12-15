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
package io.github.dsheirer.gui.nowplaying;

import com.google.common.eventbus.Subscribe;
import io.github.dsheirer.channel.metadata.ChannelAndMetadata;
import io.github.dsheirer.channel.metadata.ChannelMetadata;
import io.github.dsheirer.channel.metadata.ChannelMetadataField;
import io.github.dsheirer.channel.metadata.ChannelMetadataModel;
import io.github.dsheirer.channel.state.State;
import io.github.dsheirer.controller.channel.Channel;
import io.github.dsheirer.controller.channel.ChannelProcessingManager;
import io.github.dsheirer.eventbus.MyEventBus;
import io.github.dsheirer.settings.application.ApplicationSettings;
import io.github.dsheirer.gui.playlist.channel.ViewChannelRequest;
import io.github.dsheirer.gui.table.ColumnConfigurationButton;
import io.github.dsheirer.gui.table.TableColumnMonitor;
import io.github.dsheirer.icon.IconModel;
import io.github.dsheirer.identifier.Identifier;
import io.github.dsheirer.identifier.decoder.ChannelStateIdentifier;
import io.github.dsheirer.identifier.decoder.DecoderLogicalChannelNameIdentifier;
import io.github.dsheirer.module.ProcessingChain;
import io.github.dsheirer.record.RawSignalCapture;
import io.github.dsheirer.settings.SettingsType;
import io.github.dsheirer.settings.Settings;
import io.github.dsheirer.settings.identifier.TalkgroupFormatSettings;
import io.github.dsheirer.sample.Broadcaster;
import io.github.dsheirer.sample.Listener;
import io.github.dsheirer.source.tuner.manager.TunerManager;
import io.github.dsheirer.source.tuner.channel.TunerChannelSource;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.application.Platform;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * Table of the channel metadata for the currently processing channels.  Selecting a row broadcasts the processing
 * chain for the channel to the registered listeners.
 */
public class ChannelMetadataView extends VBox implements ChannelMetadataModel.Listener
{
    private static final String TABLE_KEY = "now.playing.channels";
    private static final String SWING_TABLE_KEY = "channel.metadata.panel";
    private static final String EMPTY_IDENTIFIER = "-----";
    private static final String EMPTY_STATE = "----";
    //Channel state pills: fixed background and text color pairs that read the same in light and dark themes.  Idle
    //and any state without a pair show as plain text.
    private static final Map<State,String> STATE_CLASSES = new EnumMap<>(State.class);

    static
    {
        STATE_CLASSES.put(State.ACTIVE, "np-state-active");
        STATE_CLASSES.put(State.CALL, "np-state-call");
        STATE_CLASSES.put(State.CONTROL, "np-state-control");
        STATE_CLASSES.put(State.DATA, "np-state-data");
        STATE_CLASSES.put(State.ENCRYPTED, "np-state-encrypted");
        STATE_CLASSES.put(State.FADE, "np-state-fade");
        STATE_CLASSES.put(State.RESET, "np-state-reset");
        STATE_CLASSES.put(State.TEARDOWN, "np-state-teardown");
    }

    private final ChannelProcessingManager mChannelProcessingManager;
    private final ApplicationSettings mApplicationSettings;
    private String mRowHeightStylesheet;
    private final ChannelMetadataModel mChannelMetadataModel;
    private final IconModel mIconModel;
    private final TalkgroupFormatSettings mTalkgroupFormatSettings;
    private final TableView<Row> mTableView = new TableView<>();
    private final ObservableList<Row> mRows = FXCollections.observableArrayList();
    //Changed on the JavaFX thread and read on the decoder threads that send channel metadata updates
    private final Map<ChannelMetadata,Row> mRowMap = new ConcurrentHashMap<>();
    //Changed on the JavaFX thread and read on the decoder threads that send channel metadata updates
    private volatile boolean mSignalColumnVisible;
    private final Broadcaster<ProcessingChain> mSelectedProcessingChainBroadcaster = new Broadcaster<>();
    private final TableColumnMonitor<Row> mTableColumnMonitor;
    private Channel mUserSelectedChannel;
    private final ShowInWaterfallAction mShowInWaterfallAction;

    /**
     * Constructs an instance.  Construct on the JavaFX application thread.
     * @param channelProcessingManager for the channel metadata and processing chains
     * @param iconModel for alias icons
     * @param settings for talkgroup formatting and column settings
     * @param tunerManager for showing a channel in the waterfall, or null
     */
    public ChannelMetadataView(ChannelProcessingManager channelProcessingManager, IconModel iconModel,
                               Settings settings, TunerManager tunerManager)
    {
        mChannelProcessingManager = channelProcessingManager;
        mShowInWaterfallAction = new ShowInWaterfallAction(channelProcessingManager, tunerManager);
        mChannelMetadataModel = mChannelProcessingManager.getChannelMetadataModel();
        mIconModel = iconModel;
        mApplicationSettings = settings.getApplicationSettings();
        mTalkgroupFormatSettings = settings.getTalkgroupFormatSettings();

        mTableView.getColumns().addAll(createColumns());
        mTableView.getStyleClass().add("np-table");
        RawSignalCapture.getInstance().addListener(() -> Platform.runLater(mTableView::refresh));
        java.net.URL stylesheet = ChannelMetadataView.class.getResource("/now_playing.css");

        if(stylesheet != null)
        {
            mTableView.getStylesheets().add(stylesheet.toExternalForm());
        }

        mTableView.setItems(mRows);
        mTableView.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_SUBSEQUENT_COLUMNS);
        mTableView.setPlaceholder(new javafx.scene.control.Label("No channels are processing"));
        mTableView.setRowFactory(tableView -> createRow());
        mTableView.getSelectionModel().selectedItemProperty().addListener((observable, oldRow, newRow) -> selected(newRow));
        mTableColumnMonitor = new TableColumnMonitor<>(mTableView, TABLE_KEY, settings.getSwingSettings(),
            SWING_TABLE_KEY);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox toolbar = new HBox(5, spacer, new ColumnConfigurationButton(mTableColumnMonitor, "Now Playing Columns"));
        toolbar.setAlignment(Pos.CENTER_RIGHT);
        toolbar.setPadding(new Insets(2, 2, 2, 2));

        VBox.setVgrow(mTableView, Priority.ALWAYS);
        getChildren().addAll(toolbar, mTableView);

        for(ChannelMetadata channelMetadata: mChannelMetadataModel.addListener(this))
        {
            addRow(channelMetadata);
        }

        applyTableSize();
        MyEventBus.getGlobalEventBus().register(this);
        io.github.dsheirer.audio.VoiceChannelHealth.getInstance().addDecisionListener(mStreamDecisionListener);
    }

    //Stream column: refreshes the rows when a duplicate call's stream decision is made or the call ends, at most
    //once per JavaFX pulse
    private final java.util.concurrent.atomic.AtomicBoolean mStreamRefreshPending =
        new java.util.concurrent.atomic.AtomicBoolean();
    private final Runnable mStreamDecisionListener = () -> {
        if(mStreamRefreshPending.compareAndSet(false, true))
        {
            Platform.runLater(() -> {
                mStreamRefreshPending.set(false);
                mRows.forEach(Row::refresh);
            });
        }
    };

    /**
     * Adds the listener to receive the processing chain for the channel that the user selects in the table, or null
     * when the selection is cleared.  Notifications arrive on the JavaFX application thread.
     */
    public void addProcessingChainSelectionListener(Listener<ProcessingChain> listener)
    {
        mSelectedProcessingChainBroadcaster.addListener(listener);
    }

    /**
     * Prepares this view for disposal.
     */
    public void dispose()
    {
        mChannelMetadataModel.removeListener(this);
        MyEventBus.getGlobalEventBus().unregister(this);
        io.github.dsheirer.audio.VoiceChannelHealth.getInstance().removeDecisionListener(mStreamDecisionListener);
    }

    /**
     * Receives preference update notifications via the event bus
     */
    /**
     * Applies the Now Playing text size and row spacing from the Appearance settings.  JavaFX thread.
     */
    private void applyTableSize()
    {
        double scale = mApplicationSettings.getNowPlayingTextScale();
        mTableView.setStyle(Math.abs(scale - 1.0) < 1e-6 ? null :
            String.format(java.util.Locale.ROOT, "-fx-font-size: %.2fem;", scale));
        //Row height: a small stylesheet just for this table, since a row's height can't be set from the table's own style
        if(mRowHeightStylesheet != null)
        {
            mTableView.getStylesheets().remove(mRowHeightStylesheet);
            mRowHeightStylesheet = null;
        }

        double height = mApplicationSettings.getNowPlayingRowHeight();

        if(Math.abs(height - 1.0) > 1e-6)
        {
            //Normal rows are 2.0em tall.  Shorter rows also drop the cell's top and bottom padding so text isn't clipped.
            String css = String.format(java.util.Locale.ROOT, ".table-row-cell { -fx-cell-size: %.3fem; }%s", 2.0 * height,
                height < 1.0 ? " .table-cell { -fx-padding: 0 0.4em 0 0.4em; } .np-state-chip { -fx-padding: 0 8 0 8; }" : "");
            mRowHeightStylesheet = "data:text/css;base64," +
                java.util.Base64.getEncoder().encodeToString(css.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            mTableView.getStylesheets().add(mRowHeightStylesheet);
        }
    }

    @Subscribe
    public void settingsUpdated(SettingsType settingsType)
    {
        //Talkgroup format changes the identifiers and the application preference can change the alias colors
        if(settingsType == SettingsType.TALKGROUP_FORMAT || settingsType == SettingsType.APPLICATION)
        {
            Platform.runLater(() -> {
                applyTableSize();
                mRows.forEach(Row::refresh);
            });
        }
    }

    @Override
    public void added(ChannelAndMetadata channelAndMetadata)
    {
        List<ChannelMetadata> channelMetadata = new ArrayList<>(channelAndMetadata.getChannelMetadata());

        Platform.runLater(() -> {
            for(ChannelMetadata metadata: channelMetadata)
            {
                addRow(metadata);
            }

            //The DMR Capacity+ rest channel rotation converts the selected channel to a traffic channel and restarts
            //the previous channel.  Re-select the row of the restarted channel so that the user isn't chasing it.
            if(mUserSelectedChannel != null && !channelMetadata.isEmpty() &&
                mUserSelectedChannel.getChannelID() == channelAndMetadata.getChannel().getChannelID())
            {
                Row row = mRowMap.get(channelMetadata.getFirst());

                if(row != null)
                {
                    mTableView.getSelectionModel().select(row);
                }
            }
        });
    }

    @Override
    public void removed(ChannelMetadata channelMetadata)
    {
        Platform.runLater(() -> {
            Row row = mRowMap.remove(channelMetadata);

            if(row != null)
            {
                mRows.remove(row);
            }
        });
    }

    @Override
    public void updated(ChannelMetadata channelMetadata, ChannelMetadataField channelMetadataField)
    {
        if(channelMetadataField == ChannelMetadataField.SIGNAL_LEVEL && !mSignalColumnVisible)
        {
            return;
        }

        Row row = mRowMap.get(channelMetadata);

        if(row != null)
        {
            row.scheduleRefresh();
        }
    }

    /**
     * Adds a row for the channel metadata.  Call on the JavaFX application thread.
     */
    private void addRow(ChannelMetadata channelMetadata)
    {
        if(!mRowMap.containsKey(channelMetadata))
        {
            Row row = new Row(channelMetadata);
            mRowMap.put(channelMetadata, row);
            mRows.add(row);
        }
    }

    private void selected(Row row)
    {
        ProcessingChain processingChain = null;

        if(row != null)
        {
            mUserSelectedChannel = mChannelMetadataModel.getChannelFromMetadata(row.getChannelMetadata());

            //Null when the selection moves to the row of a channel that stopped along with the removed row
            if(mUserSelectedChannel != null)
            {
                processingChain = mChannelProcessingManager.getProcessingChain(mUserSelectedChannel);
            }
        }

        mSelectedProcessingChainBroadcaster.broadcast(processingChain);
    }

    /**
     * Raw signal recording works on trunked systems: from a voice channel row, or from the control channel row
     */
    private static boolean isRawSignalCaptureSupported(Channel channel)
    {
        if(channel.isTrafficChannel())
        {
            return true;
        }

        if(channel.getDecodeConfiguration() == null)
        {
            return false;
        }

        return switch(channel.getDecodeConfiguration().getDecoderType())
        {
            case P25_PHASE1, P25_PHASE2, DMR, NXDN, MPT1327, MOTOROLA_TYPE_II, EDACS, TETRA -> true;
            default -> false;
        };
    }

    private TableRow<Row> createRow()
    {
        TableRow<Row> tableRow = new TableRow<>();
        ContextMenu contextMenu = new ContextMenu();
        //The menu items are built when the row is right-clicked, before the row shows the menu.  Building them in the
        //menu's onShowing handler doesn't work: ContextMenu.show() returns without showing (and without firing
        //onShowing) while the menu has no items, so the menu never opened.
        tableRow.addEventFilter(ContextMenuEvent.CONTEXT_MENU_REQUESTED, event -> {
            contextMenu.getItems().clear();
            Row row = tableRow.getItem();
            Channel channel = row != null ? mChannelMetadataModel.getChannelFromMetadata(row.getChannelMetadata()) : null;

            if(channel != null)
            {
                MenuItem viewChannel = new MenuItem("View/Edit: " + channel.getShortTitle());
                viewChannel.setOnAction(e -> MyEventBus.getGlobalEventBus().post(new ViewChannelRequest(channel)));
                contextMenu.getItems().add(viewChannel);

                if(ShowInWaterfallAction.isSupported(channel))
                {
                    MenuItem waterfallItem = new MenuItem("Show in Waterfall");
                    waterfallItem.setOnAction(e -> mShowInWaterfallAction.showChannelInWaterfall(channel));
                    contextMenu.getItems().add(waterfallItem);
                }

                if(isRawSignalCaptureSupported(channel))
                {
                    Long frequency = channel.isTrafficChannel() &&
                        row.getChannelMetadata().getFrequencyConfigurationIdentifier() != null ?
                        row.getChannelMetadata().getFrequencyConfigurationIdentifier().getValue() : null;
                    MenuItem rawItem = new MenuItem("Record raw signal\u2026");
                    rawItem.setOnAction(e -> RawSignalCaptureDialog.show(mTableView.getScene().getWindow(), frequency)
                        .ifPresent(request -> RawSignalCapture.getInstance().request(request.frequency(),
                            request.calls(), channel)));
                    contextMenu.getItems().add(rawItem);
                }

                if(RawSignalCapture.getInstance().isWaiting())
                {
                    MenuItem cancelRawItem = new MenuItem("Cancel raw signal recording");
                    cancelRawItem.setOnAction(e -> RawSignalCapture.getInstance().cancelAll());
                    contextMenu.getItems().add(cancelRawItem);
                }
            }
            else
            {
                MenuItem none = new MenuItem("No Actions Available");
                none.setDisable(true);
                contextMenu.getItems().add(none);
            }
        });
        tableRow.setContextMenu(contextMenu);
        return tableRow;
    }

    /**
     * Stream decision of the call on the row's channel, or null when it isn't a streamed duplicate.
     */
    private static io.github.dsheirer.audio.AudioSegment.StreamDecision getStreamDecision(ChannelMetadata metadata)
    {
        //A call's audio stays open through the channel's hang time after the talker stops, and by then the other
        //copy may already be gone, so only show the decision while the row shows a call in progress
        ChannelStateIdentifier state = metadata.getChannelStateIdentifier();

        if(state == null || state.getValue() != State.CALL)
        {
            return null;
        }

        if(metadata.getFrequencyConfigurationIdentifier() == null ||
            metadata.getFrequencyConfigurationIdentifier().getValue() == null)
        {
            return null;
        }

        return io.github.dsheirer.audio.VoiceChannelHealth.getInstance().getDecision(
            metadata.getSystemConfigurationIdentifier(), metadata.getSiteConfigurationIdentifier(),
            metadata.getFrequencyConfigurationIdentifier().getValue(), metadata.getTimeslot());
    }

    /**
     * Bit error rate as a percentage: one decimal place below 1%, whole numbers above.  A dash without history.
     */
    static String formatBitErrorRate(Double rate)
    {
        if(rate == null)
        {
            return "\u2014";
        }

        double percent = rate * 100.0;
        return percent < 1.0 ? String.format(java.util.Locale.ROOT, "%.1f%%", percent) :
            String.format(java.util.Locale.ROOT, "%.0f%%", percent);
    }

    private List<TableColumn<Row,?>> createColumns()
    {
        List<TableColumn<Row,?>> columns = new ArrayList<>();

        TableColumn<Row,State> status = NowPlayingCells.column("status", "Status", null, Pos.CENTER,
            row -> {
                ChannelStateIdentifier identifier = row.getChannelMetadata().getChannelStateIdentifier();
                return identifier != null ? identifier.getValue() : null;
            }, Row::revisionProperty);
        status.setCellFactory(column -> new NowPlayingCells.AlignedCell<>(column)
        {
            private final Label mChip = new Label();
            private final Label mRecChip = new Label("REC waiting");
            private final HBox mStatusBox = new HBox(4);

            {
                mChip.getStyleClass().add("np-state-chip");
                mRecChip.getStyleClass().add("np-rec-chip");
                mStatusBox.setAlignment(Pos.CENTER);
            }

            @Override
            protected void updateItem(State state, boolean empty)
            {
                super.updateItem(state, empty);

                if(empty)
                {
                    setText(null);
                    setGraphic(null);
                }
                else if(state == null)
                {
                    setText(EMPTY_STATE);
                    setGraphic(null);
                }
                else
                {
                    setText(null);
                    mChip.setText(state.getDisplayValue());
                    mChip.getStyleClass().removeIf(styleClass -> styleClass.startsWith("np-state-") &&
                        !styleClass.equals("np-state-chip"));
                    mChip.getStyleClass().add(STATE_CLASSES.getOrDefault(state, "np-state-plain"));

                    //Raw signal recording requested from this row and still waiting for its calls
                    Row row = getTableRow() != null ? getTableRow().getItem() : null;
                    Channel channel = row != null ?
                        mChannelMetadataModel.getChannelFromMetadata(row.getChannelMetadata()) : null;

                    if(channel != null && RawSignalCapture.getInstance().isRequestedBy(channel))
                    {
                        mStatusBox.getChildren().setAll(mChip, mRecChip);
                        setGraphic(mStatusBox);
                    }
                    else
                    {
                        setGraphic(mChip);
                    }
                }
            }
        });
        columns.add(status);

        //Stream: for a streamed talkgroup that is live on more than one site, whether this copy gets the stream and
        //the bit error rate of its voice channel
        TableColumn<Row,io.github.dsheirer.audio.AudioSegment.StreamDecision> stream = NowPlayingCells.column("stream",
            "Stream", null, Pos.CENTER_LEFT, row -> getStreamDecision(row.getChannelMetadata()), Row::revisionProperty);
        stream.setCellFactory(column -> new NowPlayingCells.AlignedCell<>(column)
        {
            private final Label mAnswer = new Label();
            private final Label mRate = new Label();
            private final javafx.scene.shape.Circle mDot = new javafx.scene.shape.Circle(3.5);
            private final javafx.scene.layout.HBox mBox = new javafx.scene.layout.HBox(6, mDot, mAnswer, mRate);

            {
                mBox.setAlignment(Pos.CENTER_LEFT);
                mRate.getStyleClass().add("np-stream-ber");
            }

            @Override
            protected void updateItem(io.github.dsheirer.audio.AudioSegment.StreamDecision decision, boolean empty)
            {
                super.updateItem(decision, empty);
                setText(null);

                if(empty || decision == null)
                {
                    setGraphic(null);
                }
                else
                {
                    //Talkgroups that aren't streamed only show the bit error rate
                    Boolean streamed = decision.streamed();
                    mDot.setVisible(streamed != null);
                    mDot.setManaged(streamed != null);
                    mAnswer.setVisible(streamed != null);
                    mAnswer.setManaged(streamed != null);

                    if(streamed != null)
                    {
                        mAnswer.setText(streamed ? "Yes" : "No");
                        mAnswer.getStyleClass().removeAll("np-stream-yes", "np-stream-no");
                        mAnswer.getStyleClass().add(streamed ? "np-stream-yes" : "np-stream-no");
                        mDot.getStyleClass().setAll(streamed ? "np-stream-dot-yes" : "np-stream-dot-no");
                    }

                    mRate.setText("BER " + formatBitErrorRate(decision.bitErrorRate()));
                    setGraphic(mBox);
                }
            }
        });
        columns.add(stream);

        columns.add(NowPlayingCells.column("decoder", "Decoder", null, Pos.CENTER,
            row -> toText(row.getChannelMetadata().getDecoderTypeConfigurationIdentifier()), Row::revisionProperty));

        columns.add(NowPlayingCells.column("from", "From", null, Pos.CENTER,
            row -> {
                String text = mTalkgroupFormatSettings.format(row.getChannelMetadata().getFromIdentifier());
                return text == null || text.isEmpty() ? EMPTY_IDENTIFIER : text;
            }, Row::revisionProperty));

        //Talker alias sent over the air by the radio (e.g. DMR or P25)
        columns.add(NowPlayingCells.column("talker", "Talker", null, Pos.CENTER,
            row -> {
                Identifier talkerAlias = row.getChannelMetadata().getTalkerAliasIdentifier();
                return talkerAlias != null && talkerAlias.getValue() != null ? talkerAlias.getValue().toString() : null;
            }, Row::revisionProperty));

        TableColumn<Row,AliasDisplay> fromAlias = NowPlayingCells.column("from.alias", "Alias", "From Alias",
            Pos.CENTER_LEFT, row -> AliasDisplay.of(row.getChannelMetadata().getFromIdentifierAliases()),
            Row::revisionProperty);
        fromAlias.setCellFactory(NowPlayingCells.alias(mIconModel));
        columns.add(fromAlias);

        columns.add(NowPlayingCells.column("to", "To", null, Pos.CENTER,
            row -> {
                String text = mTalkgroupFormatSettings.format(row.getChannelMetadata().getToIdentifier());
                return text == null || text.isEmpty() ? EMPTY_IDENTIFIER : text;
            }, Row::revisionProperty));

        TableColumn<Row,AliasDisplay> toAlias = NowPlayingCells.column("to.alias", "Alias", "To Alias",
            Pos.CENTER_LEFT, row -> AliasDisplay.of(row.getChannelMetadata().getToIdentifierAliases()),
            Row::revisionProperty);
        toAlias.setCellFactory(NowPlayingCells.alias(mIconModel));
        columns.add(toAlias);

        columns.add(NowPlayingCells.column("channel", "Channel", null, Pos.CENTER,
            row -> getLogicalChannelName(row.getChannelMetadata()), Row::revisionProperty));

        TableColumn<Row,Long> frequency = NowPlayingCells.column("frequency", "Frequency", null, Pos.CENTER,
            row -> row.getChannelMetadata().getFrequencyConfigurationIdentifier() != null ?
                row.getChannelMetadata().getFrequencyConfigurationIdentifier().getValue() : null,
            Row::revisionProperty);
        DecimalFormat frequencyFormat = new DecimalFormat("#.00000");
        frequency.setCellFactory(NowPlayingCells.formatted(value -> frequencyFormat.format(value / 1e6d)));
        columns.add(frequency);

        //Tuner that sources the channel
        columns.add(NowPlayingCells.column("tuner", "Tuner", null, Pos.CENTER,
            row -> getTunerName(row.getChannelMetadata()), Row::revisionProperty));

        //Channel baseband power in dBFS, hidden by default.  It's empty unless channel signal level measurement is
        //turned on in the tuner settings.  Signal level updates only refresh the rows while the column is visible.
        TableColumn<Row,String> signal = NowPlayingCells.column("signal", "Signal", null, Pos.CENTER,
            row -> getSignalLevel(row.getChannelMetadata()), Row::revisionProperty);
        signal.setVisible(false);
        signal.visibleProperty().addListener((observable, wasVisible, visible) -> {
            mSignalColumnVisible = visible;

            if(visible)
            {
                mRows.forEach(Row::refresh);
            }
        });
        columns.add(signal);

        //System and site labels from the channel configuration, hidden by default
        TableColumn<Row,String> system = NowPlayingCells.column("system", "System", null, Pos.CENTER,
            row -> toText(row.getChannelMetadata().getSystemConfigurationIdentifier()), Row::revisionProperty);
        system.setVisible(false);
        columns.add(system);

        TableColumn<Row,String> site = NowPlayingCells.column("site", "Site", null, Pos.CENTER,
            row -> toText(row.getChannelMetadata().getSiteConfigurationIdentifier()), Row::revisionProperty);
        site.setVisible(false);
        columns.add(site);

        columns.add(NowPlayingCells.column("channel.name", "Channel Name", null, Pos.CENTER,
            row -> toText(row.getChannelMetadata().getChannelNameConfigurationIdentifier()), Row::revisionProperty));

        //Alias list from the channel configuration
        columns.add(NowPlayingCells.column("alias.list", "Alias List", null, Pos.CENTER,
            row -> toText(row.getChannelMetadata().getAliasListConfigurationIdentifier()), Row::revisionProperty));

        //The channel rows are in channel start order, the same as the Swing version of the table
        for(TableColumn<Row,?> column: columns)
        {
            column.setSortable(false);
        }

        //Column numbers in the Swing version of the table, for its stored column widths.  Talker, Tuner, Signal, System,
        //Site and Alias List are new columns.
        String[] swingColumns = {"status", "decoder", "from", "from.alias", "to", "to.alias", "channel", "frequency",
            "channel.name"};

        for(TableColumn<Row,?> column: columns)
        {
            int swingColumn = Arrays.asList(swingColumns).indexOf(column.getId());

            if(swingColumn >= 0)
            {
                TableColumnMonitor.setLegacyIndex(column, swingColumn);
            }
        }

        return columns;
    }

    /**
     * Channel baseband power formatted in dBFS, or null when there's no measurement (turned off or not measured yet).
     */
    private static String getSignalLevel(ChannelMetadata channelMetadata)
    {
        return formatSignalLevel(channelMetadata.getSignalLevel());
    }

    /**
     * Level in dBFS as shown in the Signal column, "-inf dBFS" for a channel with no power (all zero samples), or null
     * for no measurement.
     */
    static String formatSignalLevel(Double level)
    {
        if(level == null)
        {
            return null;
        }

        return level.isInfinite() ? "-inf dBFS" : String.format("%.1f dBFS", level);
    }

    /**
     * Name of the tuner that sources the channel, or null if the channel isn't sourced by a tuner.
     */
    private String getTunerName(ChannelMetadata channelMetadata)
    {
        Channel channel = mChannelMetadataModel.getChannelFromMetadata(channelMetadata);
        ProcessingChain processingChain = channel != null ? mChannelProcessingManager.getProcessingChain(channel) : null;

        if(processingChain != null && processingChain.getSource() instanceof TunerChannelSource tunerChannelSource)
        {
            return tunerChannelSource.getTunerName();
        }

        return null;
    }

    /**
     * Decoder logical channel name with the timeslot, if any
     */
    private static String getLogicalChannelName(ChannelMetadata channelMetadata)
    {
        DecoderLogicalChannelNameIdentifier id = channelMetadata.getDecoderLogicalChannelNameIdentifier();

        if(channelMetadata.hasTimeslot())
        {
            if(id == null)
            {
                return "TS:" + channelMetadata.getTimeslot();
            }

            return id.getValue().replace(" TS1", "").replace(" TS2", "") + " TS:" + channelMetadata.getTimeslot();
        }

        return id != null ? id.getValue() : null;
    }

    private static String toText(Identifier identifier)
    {
        return identifier != null ? identifier.toString() : null;
    }


    /**
     * Table row item for a channel metadata.  The revision increments each time the channel metadata changes so that
     * the row cells update.
     */
    public static class Row
    {
        private final ChannelMetadata mChannelMetadata;
        private final IntegerProperty mRevision = new SimpleIntegerProperty();
        private final AtomicBoolean mRefreshPending = new AtomicBoolean();

        Row(ChannelMetadata channelMetadata)
        {
            mChannelMetadata = channelMetadata;
        }

        public ChannelMetadata getChannelMetadata()
        {
            return mChannelMetadata;
        }

        public IntegerProperty revisionProperty()
        {
            return mRevision;
        }

        /**
         * Updates the row cells.  Call on the JavaFX application thread.
         */
        void refresh()
        {
            mRevision.set(mRevision.get() + 1);
        }

        /**
         * Schedules a row cell update on the JavaFX application thread.  Can be called from any thread.  Updates
         * that arrive while one is pending are combined.
         */
        void scheduleRefresh()
        {
            if(mRefreshPending.compareAndSet(false, true))
            {
                Platform.runLater(() -> {
                    mRefreshPending.set(false);
                    refresh();
                });
            }
        }
    }
}
