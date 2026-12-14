package com.playermanager.hytale.api;

import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.universe.world.chunk.BlockChunk;
import com.hypixel.hytale.server.core.universe.world.chunk.heightmap.HeightmapColumn;
import com.hypixel.hytale.server.core.universe.world.chunk.section.BlockSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.EnvironmentSection;
import com.hypixel.hytale.server.core.universe.world.chunk.section.FluidSection;
import com.hypixel.hytale.server.core.universe.world.worldmap.provider.chunk.ImageBuilder;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.util.Map;

/** Binds one complete renderer layout at startup. Neither path asks Hytale to load a chunk. */
interface RendererSections {
    record Layers(BlockSection[] blocks, FluidSection[] fluids, EnvironmentSection[] environments) {
    }

    Layers open(ImageBuilder builder);

    void prepare(ImageBuilder builder, Layers layers, int size, BlockChunk column, HeightmapColumn heights)
            throws Throwable;

    static RendererSections bind(Class<?> builder, MethodHandles.Lookup lookup) throws ReflectiveOperationException {
        Class<?> sample;
        try {
            sample = Class.forName(builder.getName() + "$SectionSample", false, builder.getClassLoader());
        } catch (ClassNotFoundException legacy) {
            return new ArraysLayout(
                    lookup.findVarHandle(builder, "blockChunk", BlockChunk.class),
                    lookup.findVarHandle(builder, "blockSections", BlockSection[].class),
                    lookup.findVarHandle(builder, "fluidSections", FluidSection[].class),
                    lookup.findVarHandle(builder, "environmentSections", EnvironmentSection[].class));
        }

        var sections = builder.getDeclaredField("sections");
        if (!Map.class.isAssignableFrom(sections.getType())) {
            throw new NoSuchFieldException("ImageBuilder.sections is not a map");
        }
        return new SamplesLayout(
                lookup.unreflectVarHandle(sections),
                lookup.findVarHandle(builder, "heightmapTops", int[].class),
                lookup.findVarHandle(builder, "tintSamples", int[].class),
                lookup.findStatic(sample, "of", MethodType.methodType(sample,
                        BlockSection.class, FluidSection.class, EnvironmentSection.class)),
                lookup.findVirtual(builder, "resolveSurfaces", MethodType.methodType(void.class)));
    }

    record ArraysLayout(VarHandle column, VarHandle blocks, VarHandle fluids, VarHandle environments)
            implements RendererSections {
        @Override
        public Layers open(ImageBuilder builder) {
            return new Layers((BlockSection[]) blocks.get(builder), (FluidSection[]) fluids.get(builder),
                    (EnvironmentSection[]) environments.get(builder));
        }

        @Override
        public void prepare(ImageBuilder builder, Layers layers, int size, BlockChunk chunk, HeightmapColumn heights) {
            column.set(builder, chunk);
        }
    }

    /** Since 0.8 the renderer consumes per-section samples plus the height and tint at each sampled column. */
    record SamplesLayout(VarHandle sections, VarHandle tops, VarHandle tints, MethodHandle sample, MethodHandle resolve)
            implements RendererSections {
        @Override
        public Layers open(ImageBuilder builder) {
            int count = ChunkUtil.HEIGHT_SECTIONS;
            return new Layers(new BlockSection[count], new FluidSection[count], new EnvironmentSection[count]);
        }

        @Override
        @SuppressWarnings("unchecked")
        public void prepare(ImageBuilder builder, Layers layers, int size, BlockChunk chunk, HeightmapColumn heights)
                throws Throwable {
            Map<Integer, Object> resident = (Map<Integer, Object>) sections.get(builder);
            resident.clear();
            for (int y = 0; y < layers.blocks().length; y++) {
                var blocks = layers.blocks()[y];
                var fluids = layers.fluids()[y];
                var environment = layers.environments()[y];
                // A null entry means the section is known to be absent. An omitted key requests a fetch.
                Object value = blocks == null && fluids == null && environment == null
                        ? null : sample.invoke(blocks, fluids, environment);
                resident.put(y, value);
            }

            int[] top = (int[]) tops.get(builder);
            int[] tint = (int[]) tints.get(builder);
            int width = Math.min(ChunkUtil.SIZE, size);
            int step = Math.max(1, ChunkUtil.SIZE / size);
            for (int z = 0; z < width; z++) {
                for (int x = 0; x < width; x++) {
                    int index = z * width + x;
                    top[index] = heights.getHeight(x * step, z * step);
                    tint[index] = chunk.getTint(x * step, z * step);
                }
            }
            resolve.invokeExact(builder);
        }
    }
}
