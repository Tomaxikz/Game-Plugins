package dev.playermanager.bridge.bukkit;

import dev.playermanager.bridge.codec.Json;
import dev.playermanager.bridge.config.BridgeFiles;
import dev.playermanager.bridge.spi.BridgeLog;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

final class ServerPaths {
    final Path root;
    final Path worldContainer;

    ServerPaths(Path root, Path worldContainer) {
        this.root = root.toAbsolutePath().normalize();
        this.worldContainer = this.root.resolve(worldContainer).normalize();
    }

    // Older builds stored config next to the worlds. Never move a socket, token or cache between roots.
    void prepareConfig(BridgeLog log) throws IOException {
        BridgeFiles current = new BridgeFiles(root);
        if (Files.isSymbolicLink(current.dir) || Files.isSymbolicLink(current.config) || Files.isSymbolicLink(current.token)) {
            throw new IOException("Use a real .playermanager directory, config.json and token at the server root. Remove symbolic links first.");
        }
        if (root.equals(worldContainer) || Files.isRegularFile(current.config)) return;

        BridgeFiles old = new BridgeFiles(worldContainer);
        if (Files.isSymbolicLink(old.dir)) {
            throw new IOException("The old .playermanager directory is a symbolic link. Review its config.json and copy only that file to " + current.config);
        }
        if (Files.notExists(old.config, LinkOption.NOFOLLOW_LINKS)) return;

        if (!worldContainer.toRealPath().equals(worldContainer) || !Files.isRegularFile(old.config, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The old bridge config is linked or not a regular file. Review " + old.config + " and place a regular config file at " + current.config);
        }

        byte[] config;
        try {
            config = migratedConfig(Files.readAllBytes(old.config));
        } catch (IOException | IllegalArgumentException | Json.JsonException e) {
            throw new IOException("Cannot import " + old.config + ". Check its permissions and JSON, or place a reviewed config at " + current.config, e);
        }
        current.ensureDirs();
        Path temp = Files.createTempFile(current.dir, "config-", ".tmp");
        try {
            Files.write(temp, config);
            Files.move(temp, current.config);
        } finally {
            Files.deleteIfExists(temp);
        }
        log.info("Copied the world container's bridge config to the server's .playermanager/config.json.");
    }

    @SuppressWarnings("unchecked")
    private byte[] migratedConfig(byte[] original) {
        Map<String, Object> config = Json.parseObject(new String(original, StandardCharsets.UTF_8));
        Object platform = config.get("platform");
        if (!(platform instanceof Map)) return original;
        Object paths = ((Map<?, ?>) platform).get("asset_paths");
        if (!(paths instanceof List)) return original;

        // A relative pack path must still point at the same pack after the config moves.
        Path prefix = worldContainer.startsWith(root) ? root.relativize(worldContainer) : worldContainer;
        ((List<Object>) paths).replaceAll(path -> {
            if (!(path instanceof String) || new File((String) path).isAbsolute()) return path;
            return prefix.resolve((String) path).toString().replace(File.separatorChar, '/');
        });
        return Json.writePretty(config).getBytes(StandardCharsets.UTF_8);
    }
}
