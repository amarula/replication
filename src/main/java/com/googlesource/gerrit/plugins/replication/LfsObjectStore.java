// Copyright (C) 2026 The Android Open Source Project
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
// http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

package com.googlesource.gerrit.plugins.replication;

import static com.googlesource.gerrit.plugins.replication.ReplicationQueue.repLog;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Strings;
import com.google.gerrit.server.config.GerritServerConfig;
import com.google.gerrit.server.config.SitePaths;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.eclipse.jgit.errors.ConfigInvalidException;
import org.eclipse.jgit.lib.Config;
import org.eclipse.jgit.storage.file.FileBasedConfig;
import org.eclipse.jgit.util.FS;

/** Locates Git LFS objects in Gerrit's LFS plugin local file system storage. */
@Singleton
class LfsObjectStore {
  private static final String LFS_SECTION = "lfs";
  private static final String FS_SECTION = "fs";
  private static final String DIRECTORY_KEY = "directory";

  private final SitePaths site;
  private final String pluginName;

  @Inject
  LfsObjectStore(SitePaths site, @GerritServerConfig Config serverConfig) {
    this.site = site;
    this.pluginName = Strings.nullToEmpty(serverConfig.getString(LFS_SECTION, null, "plugin"));
  }

  Optional<Path> find(String oid) {
    if (!LfsPointer.isValidOid(oid)) {
      return Optional.empty();
    }
    for (Path directory : objectDirectories()) {
      Path object =
          directory.resolve(oid.substring(0, 2)).resolve(oid.substring(2, 4)).resolve(oid);
      if (Files.isRegularFile(object)) {
        return Optional.of(object);
      }
    }
    return Optional.empty();
  }

  @VisibleForTesting
  List<Path> objectDirectories() {
    Set<Path> directories = new LinkedHashSet<>();
    String plugin = pluginName.isEmpty() ? "lfs" : pluginName;

    Path configFile = site.etc_dir.resolve(plugin + ".config");
    if (Files.isRegularFile(configFile)) {
      FileBasedConfig config = new FileBasedConfig(configFile.toFile(), FS.DETECTED);
      try {
        config.load();
        addDirectory(config.getString(FS_SECTION, null, DIRECTORY_KEY), directories);
        for (String subsection : config.getSubsections(FS_SECTION)) {
          addDirectory(config.getString(FS_SECTION, subsection, DIRECTORY_KEY), directories);
        }
      } catch (IOException | ConfigInvalidException e) {
        repLog.atWarning().withCause(e).log(
            "Cannot read %s; using default LFS storage directory", configFile);
      }
    }

    addDirectory(site.data_dir.resolve(plugin).toString(), directories);
    return new ArrayList<>(directories);
  }

  private void addDirectory(String directory, Set<Path> directories) {
    if (Strings.isNullOrEmpty(directory)) {
      return;
    }
    Path path = Paths.get(directory);
    if (!path.isAbsolute()) {
      path = site.site_path.resolve(path);
    }
    directories.add(path.normalize().toAbsolutePath());
  }
}
