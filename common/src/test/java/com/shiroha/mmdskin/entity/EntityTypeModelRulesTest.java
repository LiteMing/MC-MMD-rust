package com.shiroha.mmdskin.entity;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EntityTypeModelRulesTest {
    @Test
    void savesAndLoadsVanillaAndModdedEntityTypeRules() {
        var rules = new EntityTypeModelRules();
        var villagerRule = rules.setModel("minecraft:villager", "宝改-幽々子", "idle_custom", true);
        var moddedRule = rules.setModel("youkaishomecoming:rumia", "Rumia EX", "", false);

        CompoundTag saved = rules.save(new CompoundTag());
        EntityTypeModelRules reloaded = EntityTypeModelRules.load(saved);

        assertEquals(2, reloaded.allRules().size());
        assertEquals(villagerRule, reloaded.getRule("minecraft:villager"));
        assertEquals(moddedRule, reloaded.getRule("youkaishomecoming:rumia"));
        assertEquals("宝改-幽々子", reloaded.getRule("minecraft:villager").toState().modelId());
        assertEquals("idle_custom", reloaded.getRule("minecraft:villager").toState().animationId());
    }

    @Test
    void updatesAnimationAndGeneratesFreshRevision() {
        var rules = new EntityTypeModelRules();
        var r1 = rules.setModel("minecraft:zombie", "Miku", "", true);
        var r2 = rules.setAnimation("minecraft:zombie", "wave", false);

        assertNotEquals(r1.revision(), r2.revision());
        assertEquals("Miku", r2.modelId());
        assertEquals("wave", r2.animationId());
        assertFalse(r2.loop());

        var r3 = rules.clearAnimation("minecraft:zombie");
        assertNotNull(r3);
        assertNotEquals(r2.revision(), r3.revision());
        assertEquals("", r3.animationId());
        assertTrue(r3.loop());

        assertTrue(rules.clear("minecraft:zombie"));
        assertNull(rules.getRule("minecraft:zombie"));
        assertFalse(rules.clear("minecraft:zombie"));
    }

    @Test
    void rejectsAnimationWithoutModelOrInvalidIds() {
        var rules = new EntityTypeModelRules();
        assertThrows(IllegalStateException.class, () -> rules.setAnimation("minecraft:pig", "wave", true));
        assertThrows(IllegalArgumentException.class, () -> rules.setModel("minecraft:pig", "../bad", "", true));
        assertThrows(IllegalArgumentException.class, () -> rules.setModel("", "Miku", "", true));
    }
}
