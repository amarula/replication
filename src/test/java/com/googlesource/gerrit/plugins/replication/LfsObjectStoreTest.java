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

import static com.google.common.truth.Truth.assertThat;

import com.google.gerrit.server.config.SitePaths;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.jgit.lib.Config;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class LfsObjectStoreTest {
  private static final String OID =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

  @Test
  public void shouldFindObjectInDefaultPluginDirectory() throws Exception {
    Path site = temporaryFolder.newFolder("site").toPath();
    Path object = writeObject(site.resolve("data").resolve("lfs"), OID);
    LfsObjectStore store = new LfsObjectStore(new SitePaths(site), new Config());

    assertThat(store.find(OID)).hasValue(object.toAbsolutePath().normalize());
  }

  @Test
  public void shouldFindObjectInConfiguredFsDirectory() throws Exception {
    Path site = temporaryFolder.newFolder("site").toPath();
    Path lfsDir = temporaryFolder.newFolder("custom-lfs").toPath();
    Path etc = Files.createDirectories(site.resolve("etc"));
    Files.writeString(
        etc.resolve("lfs.config"), "[fs]\n  directory = " + lfsDir.toAbsolutePath() + "\n");
    Path object = writeObject(lfsDir, OID);
    LfsObjectStore store = new LfsObjectStore(new SitePaths(site), new Config());

    assertThat(store.find(OID)).hasValue(object.toAbsolutePath().normalize());
  }

  @Test
  public void shouldFindObjectInConfiguredNamedFsBackend() throws Exception {
    Path site = temporaryFolder.newFolder("site").toPath();
    Path lfsDir = temporaryFolder.newFolder("custom-backend").toPath();
    Path etc = Files.createDirectories(site.resolve("etc"));
    Files.writeString(
        etc.resolve("lfs.config"),
        "[fs \"foo\"]\n  directory = " + lfsDir.toAbsolutePath() + "\n");
    Path object = writeObject(lfsDir, OID);
    LfsObjectStore store = new LfsObjectStore(new SitePaths(site), new Config());

    assertThat(store.find(OID)).hasValue(object.toAbsolutePath().normalize());
  }

  @Test
  public void shouldUseConfiguredPluginName() throws Exception {
    Path site = temporaryFolder.newFolder("site").toPath();
    Path lfsDir = temporaryFolder.newFolder("custom-plugin-lfs").toPath();
    Path etc = Files.createDirectories(site.resolve("etc"));
    Files.writeString(
        etc.resolve("configured-lfs.config"),
        "[fs]\n  directory = " + lfsDir.toAbsolutePath() + "\n");
    Config serverConfig = new Config();
    serverConfig.setString("lfs", null, "plugin", "configured-lfs");
    Path object = writeObject(lfsDir, OID);
    LfsObjectStore store = new LfsObjectStore(new SitePaths(site), serverConfig);

    assertThat(store.find(OID)).hasValue(object.toAbsolutePath().normalize());
  }

  @Test
  public void shouldIgnoreInvalidOid() throws Exception {
    Path site = temporaryFolder.newFolder("site").toPath();
    LfsObjectStore store = new LfsObjectStore(new SitePaths(site), new Config());

    assertThat(store.find("../etc/passwd")).isEmpty();
    assertThat(store.find("not-an-oid")).isEmpty();
  }

  private static Path writeObject(Path root, String oid) throws Exception {
    Path object =
        root.resolve(oid.substring(0, 2)).resolve(oid.substring(2, 4)).resolve(oid);
    Files.createDirectories(object.getParent());
    Files.writeString(object, "content");
    return object;
  }
}
