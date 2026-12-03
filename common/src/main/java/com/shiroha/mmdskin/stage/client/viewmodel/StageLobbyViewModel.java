package com.shiroha.mmdskin.stage.client.viewmodel;

import com.shiroha.mmdskin.stage.application.StageSessionService;
import com.shiroha.mmdskin.stage.client.StageClientContext;
import com.shiroha.mmdskin.stage.client.StageClientRuntime;
import com.shiroha.mmdskin.stage.client.playback.StageLocalPlaybackPreferences;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import com.shiroha.mmdskin.entity.NearbyMmdEntities;
import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.stage.domain.model.StageMember;
import com.shiroha.mmdskin.stage.domain.model.StageMemberState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** 文件职责：为舞台界面提供会话与本地播放偏好视图。 */
public final class StageLobbyViewModel {
    private static final double NEARBY_RANGE = 15.0;

    public record MemberView(UUID uuid, String name, StageMemberState state,
                             boolean local, boolean host, boolean useHostCamera) {
    }

    public record HostEntry(UUID uuid, String name, StageMemberState state,
                            boolean nearby, boolean useHostCamera) {
    }

    public record EntityPerformerView(UUID uuid, String name, String modelName, boolean selected, String motion, String expression) {
    }

    private final StageSessionService sessionService;
    private final StageLocalPlaybackPreferences localPlaybackPreferences;

    public StageLobbyViewModel(StageSessionService sessionService,
                               StageLocalPlaybackPreferences localPlaybackPreferences) {
        this.sessionService = Objects.requireNonNull(sessionService, "sessionService");
        this.localPlaybackPreferences = Objects.requireNonNull(localPlaybackPreferences, "localPlaybackPreferences");
    }

    public static StageLobbyViewModel getInstance() {
        return StageClientRuntime.get().lobbyViewModel();
    }

    public boolean isSessionMember() {
        return sessionService.isSessionMember();
    }

    public boolean isSessionHost() {
        return sessionService.isSessionHost();
    }

    public boolean hasPendingInvite() {
        return sessionService.hasPendingInvite();
    }

    public boolean isUseHostCamera() {
        return sessionService.isUseHostCamera();
    }

    public boolean isLocalReady() {
        return sessionService.isLocalReady();
    }

    public boolean isLocalCustomMotionEnabled() {
        return localPlaybackPreferences.isCustomMotionEnabled();
    }

    public List<String> getLocalCustomMotionFiles() {
        return localPlaybackPreferences.getSelectedMotionFiles();
    }

    public boolean isLocalCustomMotionSelected(String fileName) {
        return localPlaybackPreferences.isSelected(fileName);
    }

    public UUID getSessionId() {
        return sessionService.getSessionId();
    }

    public UUID getWatchingHostUUID() {
        return sessionService.getHostPlayerId();
    }

    public boolean isWatchingStage() {
        return sessionService.isWatchingStage();
    }

    public List<MemberView> getSessionMembersView() {
        List<MemberView> result = new ArrayList<>();
        for (StageMember member : sessionService.getMembers()) {
            result.add(new MemberView(
                    member.uuid(),
                    member.name(),
                    member.state(),
                    member.local(),
                    member.state() == StageMemberState.HOST,
                    member.cameraMode().usesHostCamera()
            ));
        }
        return result;
    }

    public List<HostEntry> getHostPanelEntries() {
        List<StageClientContext.NearbyPlayer> nearbyPlayers = StageClientContext.getNearbyPlayers(NEARBY_RANGE);
        LinkedHashMap<UUID, HostEntry> result = new LinkedHashMap<>();
        Set<UUID> nearbyIds = nearbyPlayers.stream().map(StageClientContext.NearbyPlayer::uuid)
                .collect(Collectors.toSet());

        for (StageMember member : sessionService.getMembers()) {
            if (member.local()) {
                continue;
            }
            result.put(member.uuid(), new HostEntry(
                    member.uuid(),
                    member.name(),
                    member.state(),
                    nearbyIds.contains(member.uuid()),
                    member.cameraMode().usesHostCamera()
            ));
        }

        for (StageClientContext.NearbyPlayer nearbyPlayer : nearbyPlayers) {
            result.putIfAbsent(nearbyPlayer.uuid(), new HostEntry(
                    nearbyPlayer.uuid(),
                    nearbyPlayer.name(),
                    null,
                    true,
                    false
            ));
        }

        return new ArrayList<>(result.values());
    }

    public List<EntityPerformerView> getNearbyMmdEntities(String packName) {
        Set<UUID> selected = Set.copyOf(localPlaybackPreferences.getSelectedStageEntities());
        List<ModelEntityTarget> candidates = NearbyMmdEntities.scan(false).stream()
                .filter(target -> !target.player() && target.modelName() != null)
                .toList();
        localPlaybackPreferences.retainStageEntities(candidates.stream().map(ModelEntityTarget::uuid).toList());
        return candidates.stream()
                .map(target -> new EntityPerformerView(target.uuid(), target.displayName(),
                        ModelCatalogEntry.displayNameForId(target.modelName()), selected.contains(target.uuid()),
                        localPlaybackPreferences.entityMotion(packName, target.uuid()),
                        localPlaybackPreferences.entityExpression(packName, target.uuid())))
                .toList();
    }

    public boolean canAssignMmdEntities() {
        var player = StageClientContext.minecraft().player;
        return player != null && player.hasPermissions(2);
    }

    public boolean isMmdEntitySelected(UUID entityId) {
        return localPlaybackPreferences.isStageEntitySelected(entityId);
    }

    public void toggleMmdEntity(UUID entityId) {
        if (!canAssignMmdEntities()) return;
        boolean nearbyBoundEntity = getNearbyMmdEntities(null).stream().anyMatch(target -> target.uuid().equals(entityId));
        if (nearbyBoundEntity) localPlaybackPreferences.toggleStageEntity(entityId);
    }

    public void setEntityExpression(String packName, UUID id, String expression) {
        if (canAssignMmdEntities()) localPlaybackPreferences.setEntityExpression(packName, id, expression);
    }

    public void setEntityMotion(String packName, UUID id, String motion) {
        if (canAssignMmdEntities()) localPlaybackPreferences.setEntityMotion(packName, id, motion);
    }

    public List<UUID> getSelectedMmdEntityIds() {
        return localPlaybackPreferences.getSelectedStageEntities();
    }

    public Set<UUID> getAcceptedMembers() {
        return sessionService.getAcceptedMembers();
    }

    public boolean allMembersReady() {
        return sessionService.allMembersReady();
    }

    public void sendInvite(UUID targetUUID) {
        sessionService.sendInvite(targetUUID);
    }

    public void cancelInvite(UUID targetUUID) {
        sessionService.cancelInvite(targetUUID);
    }

    public void acceptInvite() {
        sessionService.acceptInvite();
    }

    public void declineInvite() {
        sessionService.declineInvite();
    }

    public void setUseHostCamera(boolean useHostCamera) {
        sessionService.setUseHostCamera(useHostCamera);
    }

    public void setLocalReady(boolean ready) {
        sessionService.setLocalReady(ready);
    }

    public void setLocalCustomMotionEnabled(boolean enabled) {
        localPlaybackPreferences.setCustomMotionEnabled(enabled);
        sessionService.syncLocalPlaybackPreferences();
    }

    public void setGuestClips(String body, String face) {
        localPlaybackPreferences.setGuestClips(body, face);
        sessionService.syncLocalPlaybackPreferences();
    }

    public void retainLocalCustomMotionFiles(List<String> availableMotionFiles) {
        localPlaybackPreferences.retainAvailableMotionFiles(availableMotionFiles);
        sessionService.syncLocalPlaybackPreferences();
    }

    public void setLocalCustomMotionPack(String packName) {
        localPlaybackPreferences.setSelectedPackName(packName);
        sessionService.syncLocalPlaybackPreferences();
    }

    public void stopWatching() {
        sessionService.stopWatching();
    }

    public void closeHostedSession() {
        sessionService.closeHostedSession();
    }

    public void onDisconnect() {
        sessionService.onDisconnect();
    }
}
