package com.shiroha.mmdskin.semantics;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelSemanticsStoreTest {
    @TempDir Path temp;
    private static final String HASH="a".repeat(64);

    @Test void roundTripsAndIncrementsRevisionAndPreservesOverrides() throws Exception {
        var store=new ModelSemanticsStore(temp.resolve("cache"));
        var overrides=new ModelSemantics.Overrides(Map.of(HumanoidJoint.HEAD,"customHead"),Map.of(),Map.of(),Map.of());
        var value=new ModelSemantics(1,HASH,"model","manual","now",Map.of(),Map.of(),Map.of(),Map.of(),java.util.List.of(),overrides);
        store.save(value);long afterSave=store.revision();assertEquals("customHead",store.get(HASH).overrides().bones().get(HumanoidJoint.HEAD));
        store.save(new ModelSemantics(1,HASH,"model","auto","later",Map.of(HumanoidJoint.HEAD,"head"),Map.of(),Map.of(),Map.of(),java.util.List.of(),ModelSemantics.Overrides.empty()));
        assertTrue(store.revision()>afterSave);assertEquals("customHead",store.get(HASH).overrides().bones().get(HumanoidJoint.HEAD));
        store.clear(HASH);assertNull(store.get(HASH));
    }

    @Test void sidecarWinsOverCacheAndInvalidJsonIsRejected() throws Exception {
        var cache=temp.resolve("cache");var folder=temp.resolve("model");Files.createDirectories(folder);var store=new ModelSemanticsStore(cache);
        store.save(new ModelSemantics(1,HASH,"model","auto","now",Map.of(HumanoidJoint.HEAD,"AutoHead"),Map.of(),Map.of(),Map.of(),java.util.List.of(),null));
        var author=new ModelSemantics(1,HASH,"model","author","now",Map.of(HumanoidJoint.HEAD,"HandHead"),Map.of(),Map.of(),Map.of(),java.util.List.of(),null);
        Files.writeString(folder.resolve(ModelSemanticsStore.FILE_NAME),store.toJson(author));
        assertEquals("HandHead",store.get(HASH,folder).bones().get(HumanoidJoint.HEAD));
        assertThrows(java.io.IOException.class,()->store.parse("{"));
    }
}
