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
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Base64;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.junit.Test;

public class LfsEndpointResolverTest {
  private final SshHelper sshHelper = mock(SshHelper.class);
  private final LfsEndpointResolver resolver = new LfsEndpointResolver(sshHelper);

  @Test
  public void shouldDeriveHttpBatchEndpointAndUseCredentials() throws Exception {
    URIish uri = new URIish("https://gitea.example.com/owner/repo.git");

    LfsEndpoint endpoint =
        resolver.resolve(uri, new UsernamePasswordCredentialsProvider("user", "token"));

    assertThat(endpoint).isNotNull();
    assertThat(endpoint.getBatchUri().toString())
        .isEqualTo("https://gitea.example.com/owner/repo.git/info/lfs/objects/batch");
    String expected =
        "Basic " + Base64.getEncoder().encodeToString("user:token".getBytes(UTF_8));
    assertThat(endpoint.getHeaders()).containsEntry("Authorization", expected);
  }

  @Test
  public void shouldAppendDotGitForHttpEndpoint() throws Exception {
    URIish uri = new URIish("http://gitea.example.com:8080/owner/repo");

    LfsEndpoint endpoint = resolver.resolve(uri, null);

    assertThat(endpoint).isNotNull();
    assertThat(endpoint.getBatchUri().toString())
        .isEqualTo("http://gitea.example.com:8080/owner/repo.git/info/lfs/objects/batch");
    assertThat(endpoint.getHeaders()).isEmpty();
  }

  @Test
  public void shouldUseCredentialsFromDestinationUrl() throws Exception {
    URIish uri = new URIish("https://user:secret@gitea.example.com/owner/repo.git");

    LfsEndpoint endpoint = resolver.resolve(uri, null);

    assertThat(endpoint).isNotNull();
    String expected =
        "Basic " + Base64.getEncoder().encodeToString("user:secret".getBytes(UTF_8));
    assertThat(endpoint.getHeaders()).containsEntry("Authorization", expected);
    assertThat(endpoint.getBatchUri().toString())
        .isEqualTo("https://gitea.example.com/owner/repo.git/info/lfs/objects/batch");
  }

  @Test
  public void shouldDiscoverSshEndpointWithStandardCommand() throws Exception {
    URIish uri = new URIish("ssh://git@gitea.example.com:2222/owner/repo.git");
    when(sshHelper.executeRemoteSshForStdout(uri, "git-lfs-authenticate owner/repo upload"))
        .thenReturn(
            "{\"href\":\"https://gitea.example.com/owner/repo.git/info/lfs\","
                + "\"header\":{\"Authorization\":\"Ssh token\"}}");

    LfsEndpoint endpoint = resolver.resolve(uri, null);

    verify(sshHelper).executeRemoteSshForStdout(uri, "git-lfs-authenticate owner/repo upload");
    assertThat(endpoint).isNotNull();
    assertThat(endpoint.getBatchUri().toString())
        .isEqualTo("https://gitea.example.com/owner/repo.git/info/lfs/objects/batch");
    assertThat(endpoint.getHeaders()).containsEntry("Authorization", "Ssh token");
  }

  @Test
  public void shouldReturnNullWhenSshDiscoveryFails() throws Exception {
    URIish uri = new URIish("git@gitea.example.com:owner/repo.git");
    when(sshHelper.executeRemoteSshForStdout(uri, "git-lfs-authenticate owner/repo upload"))
        .thenThrow(new java.io.IOException("command failed"));

    assertThat(resolver.resolve(uri, null)).isNull();
    verify(sshHelper)
        .executeRemoteSshForStdout(uri, "git-lfs-authenticate owner/repo upload");
  }

  @Test
  public void shouldReturnNullForUnsupportedScheme() throws Exception {
    assertThat(resolver.resolve(new URIish("/local/repo.git"), null)).isNull();
    assertThat(resolver.resolve(new URIish("git://gitea.example.com/owner/repo.git"), null))
        .isNull();
    assertThat(LfsEndpointResolver.isSupported(new URIish("/local/repo.git"))).isFalse();
    assertThat(LfsEndpointResolver.isSupported(new URIish("git://host/repo.git"))).isFalse();
  }
}
