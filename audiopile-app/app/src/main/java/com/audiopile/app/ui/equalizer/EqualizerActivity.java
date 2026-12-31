package com.audiopile.app.ui.equalizer;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.EditText;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.PopupMenu;
import androidx.documentfile.provider.DocumentFile;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.audio.dsp.FilterType;
import com.audiopile.app.audio.eq.AutoEqImporter;
import com.audiopile.app.audio.eq.EqBand;
import com.audiopile.app.audio.eq.EqPreset;
import com.audiopile.app.audio.eq.EqPresets;
import com.audiopile.app.audio.eq.EqSettings;
import com.audiopile.app.audio.eq.EqualizerController;
import com.audiopile.app.audio.eq.OutputRoute;
import com.audiopile.app.databinding.ActivityEqualizerBinding;
import com.audiopile.app.ui.common.ScreenInsets;
import com.google.android.material.chip.Chip;
import com.audiopile.app.ui.common.UiPrompts;
import com.google.android.material.snackbar.Snackbar;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.UnaryOperator;

/**
 * Equalizer screen: live response curve, band editor, presets/AutoEQ import, gain staging, tone and stereo.
 * Every edit goes straight to {@link EqualizerController}, which the playback processor reads in real time.
 */
public final class EqualizerActivity extends AppCompatActivity {
    private static final String STATE_SELECTED = "selected_band";
    private static final int MAX_IMPORT_BYTES = 64 * 1024;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ActivityResultLauncher<String[]> autoEqPicker = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::importAutoEq);
    private ActivityEqualizerBinding view;
    private EqualizerController equalizer;
    private EqSettings settings = EqSettings.defaults();
    private List<EqPreset> customPresets = List.of();
    private int selectedBand;
    private boolean rendering;
    private String chipSignature = "";
    private EqSliderRow frequency, gain, q, preamp, bass, treble, loudness, balance, width, crossfeed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        view = ActivityEqualizerBinding.inflate(getLayoutInflater());
        setContentView(view.getRoot());
        ScreenInsets.apply(getWindow(), view.getRoot());
        equalizer = ((AudiopileApplication) getApplication()).getEqualizer();
        selectedBand = state == null ? 0 : state.getInt(STATE_SELECTED);
        setupToolbar();
        buildSliders();
        bindControls();
        equalizer.state().observe(this, this::render);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt(STATE_SELECTED, selectedBand);
    }

    @Override protected void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }

    private void setupToolbar() {
        setTitle(R.string.equalizer);
        view.backButton.setOnClickListener(clicked -> {
            com.audiopile.app.ui.common.TapFeedback.click(clicked);
            getOnBackPressedDispatcher().onBackPressed();
        });
        var menu = view.toolbar.getMenu();
        menu.add(0, R.string.eq_save_preset, 0, R.string.eq_save_preset);
        menu.add(0, R.string.eq_delete_preset, 1, R.string.eq_delete_preset);
        menu.add(0, R.string.eq_import_autoeq, 2, R.string.eq_import_autoeq);
        menu.add(0, R.string.eq_reset, 3, R.string.eq_reset);
        menu.add(0, R.string.eq_help, 4, R.string.eq_help);
        var overflow = androidx.appcompat.content.res.AppCompatResources.getDrawable(this, R.drawable.ic_more_vert);
        if (overflow != null) overflow.mutate().setTint(getColor(R.color.player_foreground));
        view.toolbar.setOverflowIcon(overflow);
        view.toolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.string.eq_save_preset) promptSavePreset();
            else if (id == R.string.eq_delete_preset) promptDeletePreset();
            else if (id == R.string.eq_import_autoeq) autoEqPicker.launch(new String[] {"text/*", "application/octet-stream"});
            else if (id == R.string.eq_reset) equalizer.applyPreset(EqPresets.FLAT);
            else if (id == R.string.eq_help) startActivity(new Intent(this, EqualizerHelpActivity.class));
            return true;
        });
    }

    /** Create slider rows; each converts its value into an immutable settings edit. */
    private void buildSliders() {
        var bandRows = view.bandSliders;
        frequency = EqSliderRow.logarithmic(bandRows, getString(R.string.eq_frequency), FrequencyResponseView.MIN_HZ,
                FrequencyResponseView.MAX_HZ, EqualizerActivity::hertz, v -> editBand(b -> b.withFrequency(v)));
        gain = EqSliderRow.linear(bandRows, getString(R.string.eq_gain), -EqBand.MAX_GAIN_DB, EqBand.MAX_GAIN_DB,
                EqualizerActivity::decibels, v -> editBand(b -> b.withGain(Math.round(v * 10) / 10.0)));
        q = EqSliderRow.logarithmic(bandRows, getString(R.string.eq_q), EqBand.MIN_Q, 10,
                v -> String.format(Locale.US, "%.2f", v), v -> editBand(b -> b.withQ(Math.round(v * 100) / 100.0)));
        preamp = EqSliderRow.linear(view.gainSection, getString(R.string.eq_preamp), EqSettings.MIN_PREAMP_DB,
                EqSettings.MAX_PREAMP_DB, EqualizerActivity::decibels,
                v -> edit(s -> s.withPreamp(false, Math.round(v * 10) / 10.0)));
        bass = EqSliderRow.linear(view.toneSection, getString(R.string.eq_bass), -EqSettings.MAX_TONE_DB,
                EqSettings.MAX_TONE_DB, EqualizerActivity::decibels,
                v -> edit(s -> s.withTone(round(v), s.trebleDb(), s.loudnessDb())));
        treble = EqSliderRow.linear(view.toneSection, getString(R.string.eq_treble), -EqSettings.MAX_TONE_DB,
                EqSettings.MAX_TONE_DB, EqualizerActivity::decibels,
                v -> edit(s -> s.withTone(s.bassDb(), round(v), s.loudnessDb())));
        loudness = EqSliderRow.linear(view.toneSection, getString(R.string.eq_loudness), 0,
                EqSettings.MAX_LOUDNESS_DB, EqualizerActivity::decibels,
                v -> edit(s -> s.withTone(s.bassDb(), s.trebleDb(), round(v))));
        balance = EqSliderRow.linear(view.stereoSection, getString(R.string.eq_balance), -1, 1,
                EqualizerActivity::balanceLabel, v -> edit(s -> s.withStereo(snap(v), s.width(), s.crossfeed())));
        width = EqSliderRow.linear(view.stereoSection, getString(R.string.eq_width), 0, EqSettings.MAX_WIDTH,
                EqualizerActivity::percent, v -> edit(s -> s.withStereo(s.balance(), snap(v), s.crossfeed())));
        crossfeed = EqSliderRow.linear(view.stereoSection, getString(R.string.eq_crossfeed), 0, 1,
                EqualizerActivity::percent, v -> edit(s -> s.withStereo(s.balance(), s.width(), snap(v))));
    }

    private void bindControls() {
        view.enabled.setOnCheckedChangeListener((b, on) -> edit(s -> s.withEnabled(on)));
        view.autoPreamp.setOnCheckedChangeListener((b, on) -> edit(s -> s.withPreamp(on, s.preampDb())));
        view.limiter.setOnCheckedChangeListener((b, on) -> edit(s -> s.withLimiter(on)));
        view.perOutput.setOnCheckedChangeListener((b, on) -> {
            if (!rendering) equalizer.setPerOutput(on);
        });
        view.bandEnabled.setOnCheckedChangeListener((b, on) -> editBand(band -> band.withEnabled(on)));
        view.bandDelete.setOnClickListener(ignored -> deleteSelectedBand());
        view.bandType.setOnClickListener(this::chooseFilterType);
        view.addBand.setOnClickListener(ignored -> addBand());
        view.preset.setOnClickListener(ignored -> choosePreset());
        view.curve.setListener(new FrequencyResponseView.IListener() {
            @Override public void onBandSelected(int index) {
                selectedBand = index;
                render(equalizer.state().getValue());
            }

            @Override public void onBandDragged(int index, double hz, double db) {
                selectedBand = index;
                edit(s -> {
                    EqBand band = s.bands().get(index).withFrequency(Math.round(hz));
                    return s.withBand(index, band.type().usesGain() ? band.withGain(db) : band);
                });
            }
        });
    }

    private void render(EqualizerController.State state) {
        if (state == null) return;
        rendering = true;
        settings = state.settings();
        customPresets = state.customPresets();
        selectedBand = Math.max(0, Math.min(selectedBand, settings.bands().size() - 1));
        view.output.setText(getString(R.string.eq_output_profile, getString(routeLabel(state.route()))));
        view.enabled.setChecked(settings.enabled());
        view.perOutput.setChecked(state.perOutput());
        view.curve.render(settings, settings.bands().isEmpty() ? -1 : selectedBand);
        view.preset.setText(settings.presetName() == null ? getString(R.string.eq_custom) : settings.presetName());
        renderChips();
        renderBandEditor();
        view.autoPreamp.setChecked(settings.autoPreamp());
        preamp.show(settings.preampDb());
        preamp.setEnabled(!settings.autoPreamp());
        view.limiter.setChecked(settings.limiter());
        bass.show(settings.bassDb());
        treble.show(settings.trebleDb());
        loudness.show(settings.loudnessDb());
        balance.show(settings.balance());
        width.show(settings.width());
        crossfeed.show(settings.crossfeed());
        rendering = false;
    }

    /** Rebuild band chips only when band labels change, so dragging does not churn views. */
    private void renderChips() {
        StringBuilder signature = new StringBuilder();
        for (EqBand band : settings.bands()) signature.append(hertz(band.frequencyHz())).append('|');
        if (!signature.toString().equals(chipSignature)) {
            chipSignature = signature.toString();
            view.bandChips.removeAllViews();
            for (int i = 0; i < settings.bands().size(); i++) {
                Chip chip = new Chip(this);
                chip.setId(i + 1);
                chip.setCheckable(true);
                chip.setText(hertz(settings.bands().get(i).frequencyHz()));
                int index = i;
                chip.setOnClickListener(ignored -> {
                    selectedBand = index;
                    render(equalizer.state().getValue());
                });
                view.bandChips.addView(chip);
            }
        }
        if (!settings.bands().isEmpty()) view.bandChips.check(selectedBand + 1);
    }

    private void renderBandEditor() {
        boolean hasBand = !settings.bands().isEmpty();
        view.bandEditor.setVisibility(hasBand ? android.view.View.VISIBLE : android.view.View.GONE);
        if (!hasBand) return;
        EqBand band = settings.bands().get(selectedBand);
        view.bandType.setText(filterLabel(band.type()));
        view.bandEnabled.setChecked(band.enabled());
        frequency.show(band.frequencyHz());
        gain.show(band.gainDb());
        gain.setEnabled(band.type().usesGain());
        q.show(band.q());
    }

    private void edit(UnaryOperator<EqSettings> change) {
        if (!rendering) equalizer.update(change);
    }

    private void editBand(UnaryOperator<EqBand> change) {
        if (rendering || settings.bands().isEmpty()) return;
        int index = selectedBand;
        equalizer.update(s -> index < s.bands().size() ? s.withBand(index, change.apply(s.bands().get(index))) : s);
    }

    private void addBand() {
        if (settings.bands().size() >= EqSettings.MAX_BANDS) {
            Snackbar.make(view.getRoot(), getString(R.string.eq_max_bands, EqSettings.MAX_BANDS),
                    Snackbar.LENGTH_SHORT).show();
            return;
        }
        List<EqBand> bands = new ArrayList<>(settings.bands());
        bands.add(EqBand.peak(1000, 0, 1));
        selectedBand = bands.size() - 1;
        equalizer.update(s -> s.withBands(bands));
    }

    private void deleteSelectedBand() {
        if (settings.bands().isEmpty()) return;
        List<EqBand> bands = new ArrayList<>(settings.bands());
        bands.remove(selectedBand);
        selectedBand = Math.max(0, selectedBand - 1);
        equalizer.update(s -> s.withBands(bands));
    }

    private void chooseFilterType(android.view.View anchor) {
        PopupMenu menu = UiPrompts.popup(this, anchor);
        for (FilterType type : FilterType.values()) menu.getMenu().add(0, type.ordinal(), type.ordinal(), filterLabel(type));
        menu.setOnMenuItemClickListener(item -> {
            FilterType type = FilterType.values()[item.getItemId()];
            editBand(band -> band.withType(type).withQ(type == FilterType.LOW_SHELF
                    || type == FilterType.HIGH_SHELF || type == FilterType.LOW_PASS
                    || type == FilterType.HIGH_PASS ? 0.707 : band.q()));
            return true;
        });
        menu.show();
    }

    private void choosePreset() {
        List<EqPreset> all = new ArrayList<>(EqPresets.builtIn());
        all.addAll(customPresets);
        String[] names = new String[all.size()];
        for (int i = 0; i < names.length; i++) names[i] = (all.get(i).builtIn() ? "" : "★ ") + all.get(i).name();
        UiPrompts.dialog(this).setTitle(R.string.eq_presets)
                .setItems(names, (dialog, which) -> equalizer.applyPreset(all.get(which))).show();
    }

    private void promptSavePreset() {
        var builder = UiPrompts.dialog(this);
        EditText input = new EditText(builder.getContext());
        input.setHint(R.string.eq_preset_name);
        input.setSingleLine(true);
        if (settings.presetName() != null) input.setText(settings.presetName());
        builder.setTitle(R.string.eq_save_preset).setView(input)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) return;
                    equalizer.savePreset(name);
                    Snackbar.make(view.getRoot(), R.string.eq_preset_saved, Snackbar.LENGTH_SHORT).show();
                }).show();
    }

    private void promptDeletePreset() {
        if (customPresets.isEmpty()) {
            Snackbar.make(view.getRoot(), R.string.eq_no_saved_presets, Snackbar.LENGTH_SHORT).show();
            return;
        }
        String[] names = customPresets.stream().map(EqPreset::name).toArray(String[]::new);
        UiPrompts.dialog(this).setTitle(R.string.eq_delete_preset)
                .setItems(names, (dialog, which) -> equalizer.deletePreset(names[which])).show();
    }

    /** Read an AutoEQ/Equalizer APO text file off the main thread, then apply and save it as a preset. */
    private void importAutoEq(Uri uri) {
        if (uri == null) return;
        DocumentFile file = DocumentFile.fromSingleUri(this, uri);
        String fileName = file == null || file.getName() == null ? "AutoEQ" : file.getName();
        String name = fileName.replaceFirst("(?i)\\.txt$", "").replace(" ParametricEQ", "");
        io.execute(() -> {
            EqPreset preset;
            try (InputStream stream = getContentResolver().openInputStream(uri)) {
                preset = stream == null ? null : AutoEqImporter.parse(name, readLimited(stream));
            } catch (IOException | IllegalArgumentException failure) {
                preset = null;
            }
            EqPreset result = preset;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (result == null) {
                    Snackbar.make(view.getRoot(), R.string.eq_import_failed, Snackbar.LENGTH_LONG).show();
                    return;
                }
                equalizer.applyPreset(result);
                equalizer.savePreset(result.name());
                Snackbar.make(view.getRoot(), getString(R.string.eq_imported, result.name()), Snackbar.LENGTH_SHORT).show();
            });
        });
    }

    private static String readLimited(InputStream stream) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int read;
        while ((read = stream.read(buffer)) > 0 && out.size() < MAX_IMPORT_BYTES) out.write(buffer, 0, read);
        return out.toString(StandardCharsets.UTF_8.name());
    }

    private static int routeLabel(OutputRoute route) {
        return switch (route) {
            case SPEAKER -> R.string.eq_output_speaker;
            case WIRED -> R.string.eq_output_wired;
            case BLUETOOTH -> R.string.eq_output_bluetooth;
            case USB -> R.string.eq_output_usb;
            case ALL -> R.string.eq_output_all;
        };
    }

    private String filterLabel(FilterType type) {
        return getString(switch (type) {
            case PEAK -> R.string.eq_filter_peak;
            case LOW_SHELF -> R.string.eq_filter_low_shelf;
            case HIGH_SHELF -> R.string.eq_filter_high_shelf;
            case LOW_PASS -> R.string.eq_filter_low_pass;
            case HIGH_PASS -> R.string.eq_filter_high_pass;
            case NOTCH -> R.string.eq_filter_notch;
            case BAND_PASS -> R.string.eq_filter_band_pass;
        });
    }

    private static double round(double value) { return Math.round(value * 10) / 10.0; }

    private static double snap(double value) { return Math.round(value * 100) / 100.0; }

    static String hertz(double value) {
        return value >= 1000 ? String.format(Locale.US, "%.1f kHz", value / 1000).replace(".0 ", " ")
                : String.format(Locale.US, "%d Hz", Math.round(value));
    }

    private static String decibels(double value) {
        return String.format(Locale.US, "%+.1f dB", value);
    }

    private static String percent(double value) {
        return Math.round(value * 100) + "%";
    }

    private static String balanceLabel(double value) {
        long percent = Math.round(Math.abs(value) * 100);
        return percent == 0 ? "C" : (value < 0 ? "L " : "R ") + percent + "%";
    }
}
