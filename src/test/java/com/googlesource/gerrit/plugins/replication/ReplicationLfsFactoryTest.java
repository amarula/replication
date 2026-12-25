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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.List;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.hooks.Hooks;
import org.eclipse.jgit.hooks.PrePushHook;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ReplicationLfsFactoryTest {
  @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

  @After
  public void tearDown() {
    ReplicationLfsFactory.uninstall();
  }

  @Test
  public void shouldRunLfsUploadHookOnlyInsideReplicationPushContext() throws Exception {
    ReplicationLfsFactory.install();
    try (Git git =
        Git.init().setDirectory(temporaryFolder.newFolder("repo")).call()) {
      Repository repository = git.getRepository();
      LfsUploader uploader = mock(LfsUploader.class);
      URIish uri = new URIish("https://git.example.com/owner/repo.git");
      CredentialsProvider credentials = new UsernamePasswordCredentialsProvider("user", "pass");
      RemoteRefUpdate refUpdate = mock(RemoteRefUpdate.class);
      List<RemoteRefUpdate> refs = List.of(refUpdate);

      try (LfsPushContext ignored = LfsPushContext.open(uploader, uri, credentials)) {
        PrePushHook hook = Hooks.prePush(repository, null, null);
        assertThat(hook).isInstanceOf(LfsPrePushHook.class);
        hook.setRefs(refs);
        hook.call();
        verify(uploader).upload(repository, refs, uri, credentials);
      }

      PrePushHook hookWithoutContext = Hooks.prePush(repository, null, null);
      assertThat(hookWithoutContext).isNotInstanceOf(LfsPrePushHook.class);
    }
  }
}
