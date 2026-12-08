package com.shiroha.mmdskin.ui.selector.application;

import com.shiroha.mmdskin.ui.selector.application.MaterialVisibilityApplicationService.MaterialEntryState;
import com.shiroha.mmdskin.ui.selector.application.MaterialVisibilityApplicationService.MaterialScreenContext;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import com.shiroha.mmdskin.ui.selector.port.MaterialVisibilityGateway;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MaterialVisibilityApplicationServiceTest {

    @Test
    void shouldToggleSingleMaterial() {
        FakeMaterialGateway gateway = new FakeMaterialGateway();
        MaterialVisibilityApplicationService service = new MaterialVisibilityApplicationService(gateway);
        MaterialScreenContext context = new MaterialScreenContext(9L, "alice", "alice");
        List<MaterialEntryState> materials = gateway.materials;

        service.toggleMaterial(context, materials, 0);

        assertFalse(materials.get(0).visible());
        assertEquals(0, gateway.lastMaterialIndex);
        assertFalse(gateway.lastVisible);
    }

    @Test
    void shouldSetAllVisible() {
        FakeMaterialGateway gateway = new FakeMaterialGateway();
        MaterialVisibilityApplicationService service = new MaterialVisibilityApplicationService(gateway);
        MaterialScreenContext context = new MaterialScreenContext(9L, "alice", "alice");

        service.setAllVisible(context, gateway.materials, true);

        assertTrue(gateway.setAllVisibleCalled);
        assertTrue(gateway.materials.stream().allMatch(MaterialEntryState::visible));
    }

    @Test
    void shouldSaveHiddenMaterialIndexes() {
        FakeMaterialGateway gateway = new FakeMaterialGateway();
        MaterialVisibilityApplicationService service = new MaterialVisibilityApplicationService(gateway);
        MaterialScreenContext context = new MaterialScreenContext(9L, "alice", "alice");

        service.save(context, gateway.materials);

        assertEquals(Set.of(1), gateway.savedHiddenMaterials);
    }

    @Test
    void shouldSkipSaveWhenSelectionDidNotChange() {
        FakeMaterialGateway gateway = new FakeMaterialGateway();
        MaterialVisibilityApplicationService service = new MaterialVisibilityApplicationService(gateway);
        MaterialScreenContext context = new MaterialScreenContext(9L, "alice", "alice");

        boolean saved = service.saveIfChanged(context, gateway.materials, Set.of(1));

        assertFalse(saved);
        assertEquals(0, gateway.saveCount);
    }

    @Test
    void userVisibilityOperationsNeverRevealOrPersistServerHiddenMaterials() {
        var gateway = new ServerHiddenGateway();
        var service = new MaterialVisibilityApplicationService(gateway);
        var context = new MaterialScreenContext(11, "server-model", "server-model");
        gateway.setServerHidden("帯フリル2", true);
        var materials = service.loadMaterials(context);

        service.setAllVisible(context, materials, true);
        assertEquals(Set.of(1, 2), gateway.effectiveHiddenIndexes());
        service.toggleMaterial(context, materials, 1);
        service.invertSelection(context, materials);
        service.setAllVisible(context, materials, true);
        assertEquals(Set.of(1, 2), gateway.effectiveHiddenIndexes());
        service.toggleMaterial(context, materials, 0);
        assertTrue(service.saveIfChanged(context, materials, Set.of()));
        assertEquals(1, gateway.saveCount);
        assertEquals(Set.of(0), gateway.savedHiddenMaterials);
        assertEquals(Set.of(0, 1, 2), gateway.effectiveHiddenIndexes());
    }

    @Test
    void duplicatePmxNamesFollowServerHideAndShowTogether() {
        var gateway = new ServerHiddenGateway();
        var context = new MaterialScreenContext(11, "server-model", "server-model");
        gateway.setServerHidden("帯フリル2", true);
        assertEquals(Set.of(1, 2), gateway.serverHiddenIndexes());
        gateway.setServerHidden("帯フリル2", false);
        assertTrue(gateway.serverHiddenIndexes().isEmpty());
    }

    private static final class FakeMaterialGateway implements MaterialVisibilityGateway {
        private final List<MaterialEntryState> materials = List.of(
                new MaterialEntryState(0, "body", true),
                new MaterialEntryState(1, "hat", false)
        );
        private boolean setAllVisibleCalled;
        private int lastMaterialIndex = -1;
        private boolean lastVisible;
        private Set<Integer> savedHiddenMaterials = Set.of();
        private int saveCount;

        @Override
        public Optional<MaterialScreenContext> createPlayerContext() {
            return Optional.empty();
        }

        @Override
        public Optional<MaterialScreenContext> createMaidContext(UUID maidUuid, String maidName) {
            return Optional.empty();
        }

        @Override
        public Optional<MaterialScreenContext> createEntityContext(ModelEntityTarget target) {
            return Optional.empty();
        }

        @Override
        public List<MaterialEntryState> loadMaterials(MaterialScreenContext context) {
            return materials;
        }

        @Override
        public void setAllVisible(long modelHandle, boolean visible) {
            setAllVisibleCalled = true;
        }

        @Override
        public void setMaterialVisible(long modelHandle, int materialIndex, boolean visible) {
            lastMaterialIndex = materialIndex;
            lastVisible = visible;
        }

        @Override
        public void saveHiddenMaterials(String configModelName, Set<Integer> hiddenMaterials) {
            saveCount++;
            savedHiddenMaterials = hiddenMaterials;
        }
    }

    private static final class ServerHiddenGateway implements MaterialVisibilityGateway {
        private final List<MaterialEntryState> materials = List.of(
                new MaterialEntryState(0, "body", true),
                new MaterialEntryState(1, "帯フリル2", true),
                new MaterialEntryState(2, "帯フリル2", true));
        private final Set<String> serverHidden = new java.util.HashSet<>();
        private final Set<Integer> effectiveHidden = new java.util.HashSet<>();
        private int saveCount;
        private Set<Integer> savedHiddenMaterials = Set.of();

        @Override public Optional<MaterialScreenContext> createPlayerContext() { return Optional.empty(); }
        @Override public Optional<MaterialScreenContext> createMaidContext(UUID maidUuid, String maidName) { return Optional.empty(); }
        @Override public Optional<MaterialScreenContext> createEntityContext(ModelEntityTarget target) { return Optional.empty(); }
        @Override public List<MaterialEntryState> loadMaterials(MaterialScreenContext context) { return materials; }
        @Override public void setAllVisible(long modelHandle, boolean visible) {
            for (MaterialEntryState material : materials) setMaterialVisible(modelHandle, material.index(), visible);
        }
        @Override public void setMaterialVisible(long modelHandle, int materialIndex, boolean visible) {
            if (visible && !serverHidden.contains(materials.get(materialIndex).name())) effectiveHidden.remove(materialIndex);
            else effectiveHidden.add(materialIndex);
        }
        @Override public void saveHiddenMaterials(String configModelName, Set<Integer> hiddenMaterials) { saveCount++; savedHiddenMaterials = hiddenMaterials; }
        @Override public void applyUserMaterialVisibility(MaterialScreenContext context, int index, boolean visible) {
            setMaterialVisible(context.modelHandle(), index, visible);
        }
        @Override public void applyAllUserMaterialsVisible(MaterialScreenContext context, boolean visible) {
            setAllVisible(context.modelHandle(), visible);
        }

        void setServerHidden(String name, boolean hidden) {
            if (hidden) serverHidden.add(name); else serverHidden.remove(name);
            for (MaterialEntryState material : materials) {
                if (!material.name().equals(name)) continue;
                if (hidden) effectiveHidden.add(material.index()); else effectiveHidden.remove(material.index());
            }
        }
        Set<Integer> serverHiddenIndexes() {
            return materials.stream().filter(material -> serverHidden.contains(material.name())).map(MaterialEntryState::index)
                    .collect(java.util.stream.Collectors.toSet());
        }
        Set<Integer> effectiveHiddenIndexes() { return Set.copyOf(effectiveHidden); }
    }
}
