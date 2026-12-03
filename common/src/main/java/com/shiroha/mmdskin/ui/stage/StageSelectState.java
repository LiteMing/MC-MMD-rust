/* 文件职责：维护原生舞台选择界面的可变选择状态。 */
package com.shiroha.mmdskin.ui.stage;

import com.shiroha.mmdskin.config.StagePack;
import com.shiroha.mmdskin.stage.client.playback.StageLocalPlaybackPreferences;
import net.minecraft.util.Mth;

import java.util.List;
import java.util.Objects;

/** 文件职责：维护原生舞台选择界面的可变选择状态。 */
final class StageSelectState {
    private List<StagePack> stagePacks = List.of();
    private int selectedPackIndex = -1;
    private String selectedHostMotionFileName;
    private boolean cinematicMode;
    private float cameraHeightOffset;
    private float audioVolume;
    private boolean localPlayerPerforms;

    StageSelectState(StageWorkbenchFacade.WorkbenchPreferences preferences, List<StagePack> initialStagePacks) {
        Objects.requireNonNull(preferences, "preferences");
        this.cinematicMode = preferences.cinematicMode();
        this.cameraHeightOffset = Mth.clamp(preferences.cameraHeightOffset(), -2.0f, 2.0f);
        this.audioVolume = Mth.clamp(preferences.audioVolume(), 0.0f, 1.0f);
        this.localPlayerPerforms = preferences.localPlayerPerforms();
        replaceStagePacks(initialStagePacks, preferences.lastStagePack());
    }

    void replaceStagePacks(List<StagePack> nextStagePacks, String preferredPackName) {
        this.stagePacks = List.copyOf(Objects.requireNonNull(nextStagePacks, "nextStagePacks"));
        this.selectedPackIndex = resolvePackIndex(preferredPackName);
        if (selectedPackIndex < 0 && !stagePacks.isEmpty()) {
            selectedPackIndex = 0;
        }
        normalizeSelectedHostMotion();
    }

    boolean selectPack(int packIndex) {
        if (packIndex < 0 || packIndex >= stagePacks.size() || packIndex == selectedPackIndex) {
            return false;
        }
        selectedPackIndex = packIndex;
        selectedHostMotionFileName = null;
        normalizeSelectedHostMotion();
        return true;
    }

    void toggleSelectedHostMotion(String fileName) {
        StagePack pack = selectedPack();
        if (pack == null) return;
        for (var file : pack.getVmdFiles()) {
            if (!file.name.equals(fileName)) continue;
            if (file.hasBones || !pack.defaultMotion().hasBones) selectedHostMotionFileName = fileName;
            else if (file.hasMorphs) {
                var prefs = StageLocalPlaybackPreferences.getInstance();
                prefs.setHostExpression(pack.getName(), fileName.equals(prefs.hostExpression(pack.getName())) ? null : fileName);
            }
            break;
        }
    }

    boolean isSelected(StagePack.VmdFileInfo file) {
        if (file.name.equals(selectedHostMotionFileName)) return true;
        return !file.hasBones && file.hasMorphs && file.name.equals(
                StageLocalPlaybackPreferences.getInstance().hostExpression(selectedPack().getName()));
    }

    void toggleCinematicMode() {
        cinematicMode = !cinematicMode;
    }

    void toggleLocalPlayerPerforms() {
        localPlayerPerforms = !localPlayerPerforms;
    }

    void setCameraHeightOffset(float cameraHeightOffset) {
        this.cameraHeightOffset = Mth.clamp(cameraHeightOffset, -2.0f, 2.0f);
    }

    void setAudioVolume(float audioVolume) {
        this.audioVolume = Mth.clamp(audioVolume, 0.0f, 1.0f);
    }

    List<StagePack> stagePacks() {
        return stagePacks;
    }

    StagePack selectedPack() {
        if (selectedPackIndex < 0 || selectedPackIndex >= stagePacks.size()) {
            return null;
        }
        return stagePacks.get(selectedPackIndex);
    }

    int selectedPackIndex() {
        return selectedPackIndex;
    }

    String selectedHostMotionFileName() {
        return selectedHostMotionFileName;
    }

    boolean cinematicMode() {
        return cinematicMode;
    }

    float cameraHeightOffset() {
        return cameraHeightOffset;
    }

    float audioVolume() {
        return audioVolume;
    }

    boolean localPlayerPerforms() {
        return localPlayerPerforms;
    }

    private int resolvePackIndex(String preferredPackName) {
        if (preferredPackName == null || preferredPackName.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < stagePacks.size(); i++) {
            if (preferredPackName.equals(stagePacks.get(i).getName())) {
                return i;
            }
        }
        return -1;
    }

    private void normalizeSelectedHostMotion() {
        StagePack pack = selectedPack();
        if (pack != null && pack.getVmdFiles().stream().anyMatch(
                file -> file.hasBones && file.name.equals(selectedHostMotionFileName))) return;
        var first = pack == null ? null : pack.defaultMotion();
        selectedHostMotionFileName = first == null ? null : first.name;
    }
}
