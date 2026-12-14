package com.playermanager.hytale.api;

import com.hypixel.hytale.protocol.packets.worldmap.MapImage;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.chunk.BlockChunk;
import com.hypixel.hytale.server.core.universe.world.chunk.heightmap.HeightmapColumn;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.EnvironmentSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection;
import com.hypixel.hytale.server.core.universe.world.worldmap.provider.chunk.ImageBuilder;
import com.playermanager.hytale.BridgeLog;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

/**
 * Resolves the private renderer inputs once at startup. {@link RendererSections} handles the two section layouts.
 * Hytale's pool accepts duplicate releases, so each job must return its builder exactly once.
 */
final class ImageBuilderEngine implements MapRenderer.Engine {
    static final String CLASS =
            "com.hypixel.hytale.server.core.universe.world.worldmap.provider.chunk.ImageBuilder";
    /** The non-public fields the renderer is fed through (the probe lists the same names). */
    static final List<String> FIELDS = List.of("heightmapColumn", "neighborHeightSamples");
    static final String GENERATE = "generateImageAsync";
    static final String ACQUIRE = "acquire";

    private final RendererSections sections;
    private final VarHandle heightmapColumn;
    private final VarHandle neighborSamples;
    /** {@code (ImageBuilder) -> ImageBuilder}. */
    private final MethodHandle generate;
    /** {@code (long, int, int, World) -> ImageBuilder}, or null: construct directly and do not release. */
    private final MethodHandle acquire;

    /** Resolves the private members of {@code builder}; the pool only when {@code pooled} and {@code acquireName} resolve. */
    ImageBuilderEngine(Class<?> builder, boolean pooled, String acquireName) throws ReflectiveOperationException {
        // private access to the server's class (both are unnamed modules); setAccessible alone does not cover VarHandles
        MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(builder, MethodHandles.lookup());
        sections = RendererSections.bind(builder, lookup);
        heightmapColumn = lookup.findVarHandle(builder, FIELDS.get(0), HeightmapColumn.class);
        neighborSamples = lookup.findVarHandle(builder, FIELDS.get(1), int[].class);
        generate = lookup.unreflect(method(builder, GENERATE));
        MethodHandle pool = null;
        if (pooled) {
            try {
                pool = lookup.unreflect(method(builder, acquireName, long.class, int.class, int.class, World.class));
            } catch (ReflectiveOperationException | RuntimeException e) {
                pool = null; // fall back to constructing builders
            }
        }
        acquire = pool;
    }

    private static Method method(Class<?> c, String name, Class<?>... params) throws ReflectiveOperationException {
        return c.getDeclaredMethod(name, params);
    }

    /** Null when the private renderer inputs differ on this build (the {@code map.tiles} capability is then off). */
    static ImageBuilderEngine tryCreate(ClassLoader cl, BridgeLog log, boolean pooled) {
        try {
            ImageBuilderEngine e = new ImageBuilderEngine(Class.forName(CLASS, false, cl), pooled, ACQUIRE);
            if (!e.pooled()) {
                log.info("map tiles: the server's image builder pool is not available, using unpooled builders");
            }
            return e;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            log.info("map tiles unavailable: server map renderer internals not accessible: " + e);
            return null;
        }
    }

    boolean pooled() {
        return acquire != null;
    }

    @Override
    public MapRenderer.Job open(long chunkIndex, int imageSize, World world) {
        ImageBuilder ib = null;
        if (acquire != null) {
            try {
                ib = (ImageBuilder) acquire.invokeExact(chunkIndex, imageSize, imageSize, world);
            } catch (Throwable t) {
                ib = null; // the pool misbehaved: construct one ourselves
            }
        }
        boolean fromPool = ib != null;
        if (ib == null) {
            ib = new ImageBuilder(chunkIndex, imageSize, imageSize, world);
        }
        return new Used(ib, fromPool, imageSize);
    }

    /** One builder in use. */
    final class Used implements MapRenderer.Job {
        private final ImageBuilder ib;
        private final boolean fromPool;
        private final int size;
        private final RendererSections.Layers layers;
        private boolean closed;

        private Used(ImageBuilder ib, boolean fromPool, int size) {
            this.ib = ib;
            this.fromPool = fromPool;
            this.size = size;
            this.layers = sections.open(ib);
        }

        ImageBuilder builder() {
            return ib;
        }

        @Override
        public BlockSection[] blockSections() {
            return layers.blocks();
        }

        @Override
        public FluidSection[] fluidSections() {
            return layers.fluids();
        }

        @Override
        public EnvironmentSection[] environmentSections() {
            return layers.environments();
        }

        @Override
        public int[] neighborSamples() {
            return (int[]) neighborSamples.get(ib);
        }

        @Override
        public void inputs(BlockChunk chunk, HeightmapColumn heightmap) {
            heightmapColumn.set(ib, heightmap);
            try {
                sections.prepare(ib, layers, size, chunk, heightmap);
            } catch (Throwable t) {
                throw new MapRenderer.RenderFailed(t);
            }
        }

        @Override
        public MapImage generate() {
            try {
                ImageBuilder self = (ImageBuilder) generate.invokeExact(ib);
                return self.getImage();
            } catch (Throwable t) {
                throw new MapRenderer.RenderFailed(t);
            }
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (fromPool) {
                Arrays.fill(layers.environments(), null);
                heightmapColumn.set(ib, (HeightmapColumn) null);
                ib.release(); // last: afterwards another thread may own the builder
            }
        }
    }
}
