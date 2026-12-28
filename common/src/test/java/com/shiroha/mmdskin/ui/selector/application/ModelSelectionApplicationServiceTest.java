package com.shiroha.mmdskin.ui.selector.application;

import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import com.shiroha.mmdskin.ui.selector.port.ModelSelectionGateway;
import com.shiroha.mmdskin.ui.selector.port.ModelSelectionRuntimeGateway;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelSelectionApplicationServiceTest {

    @Test
    void shouldLoadDefaultAndScannedModels() {
        FakeSelectionGateway gateway = new FakeSelectionGateway();
        gateway.availableModels = List.of(new ModelSelectionGateway.ModelOption("alice", "Alice"),
                new ModelSelectionGateway.ModelOption("bob", "Bob"));
        ModelSelectionApplicationService service = new ModelSelectionApplicationService(gateway, modelName -> {
        });

        List<ModelSelectionApplicationService.ModelCard> cards = service.loadModelCards();

        assertEquals(3, cards.size());
        assertEquals(UIConstants.DEFAULT_MODEL_NAME, cards.get(0).displayName());
        assertFalse(cards.get(0).configurable());
        assertEquals("alice", cards.get(1).modelId());
        assertEquals("Alice", cards.get(1).displayName());
        assertTrue(cards.get(1).configurable());
    }

    @Test
    void shouldResetToDefaultWhenQuickSlotMatchesCurrentModel() {
        FakeSelectionGateway gateway = new FakeSelectionGateway();
        gateway.selectedModel = "alice";
        gateway.quickSlots[0] = "alice";
        FakeRuntimeGateway runtimeGateway = new FakeRuntimeGateway();
        ModelSelectionApplicationService service = new ModelSelectionApplicationService(gateway, runtimeGateway);

        ModelSelectionApplicationService.QuickSwitchResult result = service.switchToSlot(0);

        assertEquals(ModelSelectionApplicationService.QuickSwitchStatus.REQUESTED, result.status());
        assertEquals("alice", gateway.selectedModel);
        assertEquals(UIConstants.DEFAULT_MODEL_NAME, gateway.requestedModel);
        service.confirmSelection(gateway.requestedModel);
        assertEquals(UIConstants.DEFAULT_MODEL_NAME, gateway.selectedModel);
        assertEquals(UIConstants.DEFAULT_MODEL_NAME, runtimeGateway.lastAppliedModel);
    }

    @Test
    void shouldReturnUnboundWhenQuickSlotIsEmpty() {
        FakeSelectionGateway gateway = new FakeSelectionGateway();
        ModelSelectionApplicationService service = new ModelSelectionApplicationService(gateway, modelName -> {
        });

        ModelSelectionApplicationService.QuickSwitchResult result = service.switchToSlot(2);

        assertEquals(ModelSelectionApplicationService.QuickSwitchStatus.UNBOUND, result.status());
    }

    @Test
    void shouldUseEntityBindingGatewayForNonPlayerTargets() {
        FakeSelectionGateway gateway = new FakeSelectionGateway();
        ModelEntityTarget target = new ModelEntityTarget(7, UUID.randomUUID(), "Creeper", null,
                false, false, 12.0);
        ModelSelectionApplicationService service = new ModelSelectionApplicationService(gateway, modelName -> {
        });

        assertTrue(service.selectModelForTarget(target, "alice"));

        assertEquals(target, gateway.lastBoundTarget);
        assertEquals("alice", gateway.lastBoundModel);
    }

    @Test
    void selfAndQuickSlotWaitForAuthorityAndRejectMissingPermission() {
        FakeSelectionGateway gateway = new FakeSelectionGateway();
        gateway.quickSlots[0] = "bob";
        var runtime = new FakeRuntimeGateway();
        var service = new ModelSelectionApplicationService(gateway, runtime);
        var self = new ModelEntityTarget(1, UUID.randomUUID(), "self", null, true, true, 0);
        gateway.allowed = false;
        assertFalse(service.selectModelForTarget(self, "alice"));
        assertEquals(ModelSelectionApplicationService.QuickSwitchStatus.DENIED, service.switchToSlot(0).status());
        assertNull(gateway.requestedModel);
        gateway.allowed = true;
        assertTrue(service.selectModelForTarget(self, "alice"));
        assertEquals("alice", gateway.requestedModel);
        assertEquals(UIConstants.DEFAULT_MODEL_NAME, gateway.selectedModel);
        assertNull(runtime.lastAppliedModel);
        service.confirmSelection("alice");
        assertEquals("alice", runtime.lastAppliedModel);
    }

    private static final class FakeSelectionGateway implements ModelSelectionGateway {
        private List<ModelOption> availableModels = List.of();
        private final String[] quickSlots = new String[4];
        private String selectedModel = UIConstants.DEFAULT_MODEL_NAME;
        private ModelEntityTarget lastBoundTarget;
        private String lastBoundModel;
        private boolean allowed = true;
        private String requestedModel;

        @Override
        public boolean requestLocalSelection(String modelName) {
            requestedModel = modelName;
            return true;
        }

        @Override
        public List<ModelOption> loadAvailableModels() {
            return availableModels;
        }

        @Override
        public void refreshModelCatalog() {
        }

        @Override
        public String getSelectedModel() {
            return selectedModel;
        }

        @Override
        public void setSelectedModel(String modelName) {
            selectedModel = modelName;
        }

        @Override
        public String getQuickSlotModel(int slot) {
            return quickSlots[slot];
        }

        @Override
        public List<ModelEntityTarget> loadEntityTargets() {
            return List.of();
        }

        @Override
        public boolean canBindEntityModels() {
            return allowed;
        }

        @Override
        public boolean requestEntityModelBinding(ModelEntityTarget target, String modelName) {
            lastBoundTarget = target;
            lastBoundModel = modelName;
            return true;
        }
    }

    private static final class FakeRuntimeGateway implements ModelSelectionRuntimeGateway {
        private String lastAppliedModel;

        @Override
        public void afterLocalModelSelection(String modelName) {
            lastAppliedModel = modelName;
        }
    }
}
