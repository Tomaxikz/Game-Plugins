package com.playermanager.hytale.api;

import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.server.core.universe.world.npc.INonPlayerCharacter;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** Hytale 0.8 moved the role from NPCEntity to NPCComponent. Both use the same NPC interface. */
final class NpcAccess {
    private static final String COMPONENT = "com.hypixel.hytale.server.npc.components.NPCComponent";
    private static final String ENTITY = "com.hypixel.hytale.server.npc.entities.NPCEntity";

    private NpcAccess() {
    }

    static String owner(ClassLoader loader) {
        try {
            Class.forName(COMPONENT, false, loader);
            return COMPONENT;
        } catch (ClassNotFoundException | LinkageError e) {
            return ENTITY;
        }
    }

    private static MethodHandle resolve() {
        ClassLoader loader = NpcAccess.class.getClassLoader();
        try {
            Class<?> type = Class.forName(owner(loader), false, loader).asSubclass(INonPlayerCharacter.class);
            return MethodHandles.publicLookup().findStatic(type, "getComponentType", MethodType.methodType(ComponentType.class));
        } catch (ReflectiveOperationException | ClassCastException | LinkageError e) {
            return null;
        }
    }

    private static final MethodHandle GET_TYPE = resolve();

    @SuppressWarnings("unchecked")
    static ComponentType<EntityStore, ?> type() {
        if (GET_TYPE == null) {
            return null;
        }
        try {
            return (ComponentType<EntityStore, ?>) GET_TYPE.invokeExact();
        } catch (Throwable failure) {
            throw new IllegalStateException("Could not read the Hytale NPC component type", failure);
        }
    }
}
