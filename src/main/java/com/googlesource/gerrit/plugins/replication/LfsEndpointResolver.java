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
import static java.nio.charset.StandardCharsets.UTF_8;

import com.google.gerrit.common.Nullable;
import com.google.inject.Inject;
import com.google.inject.Singleton;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.eclipse.jgit.transport.CredentialItem;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.URIish;

/**
 * Resolves the standard Git LFS batch endpoint for a replication destination.
 *
 * <p>The endpoint is discovered from the destination URL, without requiring extra configuration:
 * HTTP(S) remotes use the standard {@code <repository-url>/info/lfs} endpoint and SSH remotes use
 * the standard {@code git-lfs-authenticate} command. Credentials are reused from the replication
 * credentials provider / destination URL.
 */
@Singleton
class LfsEndpointResolver {
  private static final String SCHEME_HTTP = "http";
  private static final String SCHEME_HTTPS = "https";
  private static final String LFS_ENDPOINT_SUFFIX = "/info/lfs";
  private static final String BATCH_ENDPOINT_SUFFIX = "/objects/batch";
  private static final String AUTHORIZATION_HEADER = "Authorization";
  private static final String GIT_LFS_AUTHENTICATE = "git-lfs-authenticate";

  private final SshHelper sshHelper;

  @Inject
  LfsEndpointResolver(SshHelper sshHelper) {
    this.sshHelper = sshHelper;
  }

  static boolean isSupported(URIish uri) {
    if (isHttp(uri)) {
      return true;
    }
    return AdminApiFactory.isSSH(uri);
  }

  @Nullable
  LfsEndpoint resolve(URIish uri, @Nullable CredentialsProvider credentials) {
    if (isHttp(uri)) {
      return resolveHttp(uri, credentials);
    }
    if (AdminApiFactory.isSSH(uri)) {
      return resolveSsh(uri);
    }
    return null;
  }

  private static boolean isHttp(URIish uri) {
    String scheme = uri.getScheme();
    if (scheme == null) {
      return false;
    }
    String lower = scheme.toLowerCase(Locale.ROOT);
    return SCHEME_HTTP.equals(lower) || SCHEME_HTTPS.equals(lower);
  }

  @Nullable
  private LfsEndpoint resolveHttp(URIish uri, @Nullable CredentialsProvider credentials) {
    try {
      URI parsed = new URI(uri.toString());
      String authority = parsed.getRawAuthority();
      if (authority != null) {
        int at = authority.lastIndexOf('@');
        if (at >= 0) {
          authority = authority.substring(at + 1);
        }
      }
      String path = parsed.getRawPath();
      if (path == null) {
        path = "";
      }
      while (path.length() > 1 && path.endsWith("/")) {
        path = path.substring(0, path.length() - 1);
      }
      if (!path.endsWith(".git")) {
        path = path + ".git";
      }
      String base =
          parsed.getScheme()
              + "://"
              + (authority == null ? "" : authority)
              + path
              + LFS_ENDPOINT_SUFFIX;
      URI batchUri = URI.create(base + BATCH_ENDPOINT_SUFFIX);

      Map<String, String> headers = new LinkedHashMap<>();
      addBasicAuth(headers, uri, credentials);
      return new LfsEndpoint(batchUri, headers);
    } catch (URISyntaxException | IllegalArgumentException e) {
      repLog.atWarning().withCause(e).log("Cannot derive Git LFS endpoint from %s", uri);
      return null;
    }
  }

  private void addBasicAuth(
      Map<String, String> headers, URIish uri, @Nullable CredentialsProvider credentials) {
    String user = uri.getUser();
    String pass = uri.getPass();
    if (isNullOrEmpty(user) && isNullOrEmpty(pass) && credentials != null) {
      CredentialItem.Username userItem = new CredentialItem.Username();
      CredentialItem.Password passItem = new CredentialItem.Password();
      try {
        if (credentials.supports(userItem, passItem)
            && credentials.get(uri, userItem, passItem)) {
          user = userItem.getValue();
          char[] password = passItem.getValue();
          pass = password == null ? null : new String(password);
        }
      } catch (RuntimeException e) {
        repLog.atWarning().withCause(e).log("Cannot obtain credentials for %s", uri);
      } finally {
        passItem.clear();
      }
    }
    if (isNullOrEmpty(user) && isNullOrEmpty(pass)) {
      return;
    }
    String raw = (user == null ? "" : user) + ":" + (pass == null ? "" : pass);
    headers.put(
        AUTHORIZATION_HEADER,
        "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(UTF_8)));
  }

  private static boolean isNullOrEmpty(@Nullable String value) {
    return value == null || value.isEmpty();
  }

  @Nullable
  private LfsEndpoint resolveSsh(URIish uri) {
    String projectPath = extractProjectPath(uri);
    if (projectPath.isEmpty()) {
      repLog.atWarning().log("Cannot discover Git LFS endpoint for %s: empty project path", uri);
      return null;
    }
    String command = GIT_LFS_AUTHENTICATE + " " + projectPath + " " + LfsProtocol.OPERATION_UPLOAD;
    String response;
    try {
      response = sshHelper.executeRemoteSshForStdout(uri, command);
    } catch (IOException e) {
      repLog.atWarning().withCause(e).log(
          "Cannot discover Git LFS endpoint for %s; skipping LFS upload", uri);
      return null;
    }
    try {
      LfsProtocol.AuthResponse auth =
          LfsProtocol.GSON.fromJson(response.trim(), LfsProtocol.AuthResponse.class);
      if (auth == null || isNullOrEmpty(auth.href)) {
        repLog.atWarning().log(
            "Invalid Git LFS authentication response from %s; skipping LFS upload", uri);
        return null;
      }
      String base =
          auth.href.endsWith("/") ? auth.href.substring(0, auth.href.length() - 1) : auth.href;
      String batchUrl = base.endsWith(BATCH_ENDPOINT_SUFFIX) ? base : base + BATCH_ENDPOINT_SUFFIX;
      Map<String, String> headers =
          auth.header == null ? new LinkedHashMap<>() : new LinkedHashMap<>(auth.header);
      return new LfsEndpoint(URI.create(batchUrl), headers);
    } catch (RuntimeException e) {
      repLog.atWarning().withCause(e).log(
          "Invalid Git LFS authentication response from %s; skipping LFS upload", uri);
      return null;
    }
  }

  private static String extractProjectPath(URIish uri) {
    String path = uri.getPath();
    if (path == null) {
      return "";
    }
    if (path.startsWith("/")) {
      path = path.substring(1);
    }
    if (path.endsWith(".git")) {
      path = path.substring(0, path.length() - ".git".length());
    }
    return path;
  }
}
