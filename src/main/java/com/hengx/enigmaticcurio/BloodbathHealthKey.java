package com.hengx.enigmaticcurio;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.LivingEntity;

/** Resolved once; supports the development and production field names without per-update reflection. */
public final class BloodbathHealthKey {
    private BloodbathHealthKey() {}

    private static final class Key {
        static final EntityDataAccessor<Float> HEALTH = resolve();
        @SuppressWarnings("unchecked")
        private static EntityDataAccessor<Float> resolve() {
            for (String name : new String[]{"f_20961_", "DATA_HEALTH_ID"}) {
                try {
                    var field = LivingEntity.class.getDeclaredField(name);
                    field.setAccessible(true);
                    return (EntityDataAccessor<Float>) field.get(null);
                } catch (ReflectiveOperationException ignored) {
                    // Try the other mapping namespace.
                }
            }
            throw new IllegalStateException("Cannot resolve LivingEntity health key");
        }
    }

    public static EntityDataAccessor<Float> enigmaticcurio$healthAccessor() { return Key.HEALTH; }
}
