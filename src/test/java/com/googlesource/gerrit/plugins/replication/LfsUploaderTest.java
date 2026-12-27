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
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;

import com.google.gerrit.server.config.SitePaths;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Config;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class LfsUploaderTest {
  @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

  private CloseableHttpClient httpClient;

  @Before
  public void setUp() {
    httpClient = HttpClients.createDefault();
  }

  @After
  public void tearDown() throws IOException {
    httpClient.close();
  }

  @Test
  public void shouldUploadObjectUsingStandardBatchProtocol() throws Exception {
    byte[] content = "large file content".getBytes(UTF_8);
    String oid = sha256(content);
    Path site = temporaryFolder.newFolder("site").toPath();
    writeLfsObject(site, oid, content);

    try (FakeLfsServer server = new FakeLfsServer();
        Git git = newGit()) {
      ObjectId commit = commitPointer(git, "large.bin", oid, content.length);
      server.batchResponse =
          String.format(
              "{\"transfer\":\"basic\",\"objects\":[{\"oid\":\"%s\",\"size\":%d,"
                  + "\"actions\":{\"upload\":{\"href\":\"%s\",\"header\":{\"X-Action\":"
                  + "\"action-secret\"}},\"verify\":{\"href\":\"%s\",\"header\":{\"X-Action\":"
                  + "\"verify-secret\"}}}}]}",
              oid,
              content.length,
              server.url("/upload/" + oid),
              server.url("/verify/" + oid));
      LfsUploader uploader = newUploader(site);

      uploader.upload(
          git.getRepository(),
          List.of(update(git, commit, ObjectId.zeroId())),
          server.repoUri(),
          new UsernamePasswordCredentialsProvider("alice", "secret"));

      assertThat(server.batchMethod.get()).isEqualTo("POST");
      assertThat(server.batchAuth.get()).startsWith("Basic ");
      assertThat(server.batchBody.get()).contains("\"operation\":\"upload\"");
      assertThat(server.batchBody.get()).contains(oid);
      assertThat(server.batchBody.get()).contains("\"size\":" + content.length);
      assertThat(server.uploadMethod.get()).isEqualTo("PUT");
      assertThat(server.uploadBody.get()).isEqualTo(content);
      assertThat(server.uploadAuth.get()).startsWith("Basic ");
      assertThat(server.uploadActionHeader.get()).isEqualTo("action-secret");
      assertThat(server.verifyMethod.get()).isEqualTo("POST");
      assertThat(server.verifyBody.get()).contains(oid);
      assertThat(server.verifyBody.get()).contains("\"size\":" + content.length);
    }
  }

  @Test
  public void shouldIgnoreHopByHopActionHeadersOnUpload() throws Exception {
    byte[] content = "hop by hop headers".getBytes(UTF_8);
    String oid = sha256(content);
    Path site = temporaryFolder.newFolder("site").toPath();
    writeLfsObject(site, oid, content);

    try (FakeLfsServer server = new FakeLfsServer();
        Git git = newGit()) {
      ObjectId commit = commitPointer(git, "large.bin", oid, content.length);
      server.batchResponse =
          String.format(
              "{\"transfer\":\"basic\",\"objects\":[{\"oid\":\"%s\",\"size\":%d,"
                  + "\"actions\":{\"upload\":{\"href\":\"%s\",\"header\":{\"X-Action\":"
                  + "\"action-secret\",\"Transfer-Encoding\":\"chunked\",\"Content-Length\":"
                  + "\"1\",\"Connection\":\"keep-alive\",\"Host\":\"invalid.example\"}}}}]}",
              oid, content.length, server.url("/upload/" + oid));
      LfsUploader uploader = newUploader(site);

      uploader.upload(
          git.getRepository(),
          List.of(update(git, commit, ObjectId.zeroId())),
          server.repoUri(),
          new UsernamePasswordCredentialsProvider("alice", "secret"));

      assertThat(server.uploadMethod.get()).isEqualTo("PUT");
      assertThat(server.uploadBody.get()).isEqualTo(content);
      assertThat(server.uploadActionHeader.get()).isEqualTo("action-secret");
      assertThat(server.uploadTransferEncoding.get()).isNotEqualTo("chunked");
      assertThat(server.uploadContentLength.get()).isEqualTo(String.valueOf(content.length));
    }
  }

  @Test
  public void shouldNotUploadObjectAlreadyOnDestination() throws Exception {
    byte[] content = "already there".getBytes(UTF_8);
    String oid = sha256(content);
    Path site = temporaryFolder.newFolder("site").toPath();
    writeLfsObject(site, oid, content);

    try (FakeLfsServer server = new FakeLfsServer();
        Git git = newGit()) {
      ObjectId commit = commitPointer(git, "large.bin", oid, content.length);
      server.batchResponse =
          String.format("{\"objects\":[{\"oid\":\"%s\",\"size\":%d}]}", oid, content.length);
      LfsUploader uploader = newUploader(site);

      uploader.upload(
          git.getRepository(),
          List.of(update(git, commit, ObjectId.zeroId())),
          server.repoUri(),
          new UsernamePasswordCredentialsProvider("alice", "secret"));

      assertThat(server.batchBody.get()).isNotNull();
      assertThat(server.uploadMethod.get()).isNull();
      assertThat(server.uploadCount.get()).isEqualTo(0);
    }
  }

  @Test
  public void shouldSkipMissingLocalObject() throws Exception {
    byte[] content = "missing object".getBytes(UTF_8);
    String oid = sha256(content);
    Path site = temporaryFolder.newFolder("site").toPath();

    try (FakeLfsServer server = new FakeLfsServer();
        Git git = newGit()) {
      ObjectId commit = commitPointer(git, "large.bin", oid, content.length);
      LfsUploader uploader = newUploader(site);

      uploader.upload(
          git.getRepository(),
          List.of(update(git, commit, ObjectId.zeroId())),
          server.repoUri(),
          new UsernamePasswordCredentialsProvider("alice", "secret"));

      assertThat(server.batchBody.get()).isNull();
    }
  }

  @Test
  public void shouldSkipWhenLfsEndpointNotAvailable() throws Exception {
    byte[] content = "not supported".getBytes(UTF_8);
    String oid = sha256(content);
    Path site = temporaryFolder.newFolder("site").toPath();
    writeLfsObject(site, oid, content);

    try (FakeLfsServer server = new FakeLfsServer();
        Git git = newGit()) {
      ObjectId commit = commitPointer(git, "large.bin", oid, content.length);
      server.batchStatus = 404;
      server.batchResponse = "not found";
      LfsUploader uploader = newUploader(site);

      uploader.upload(
          git.getRepository(),
          List.of(update(git, commit, ObjectId.zeroId())),
          server.repoUri(),
          new UsernamePasswordCredentialsProvider("alice", "secret"));

      assertThat(server.batchBody.get()).isNotNull();
      assertThat(server.uploadMethod.get()).isNull();
    }
  }

  @Test
  public void shouldFailOnAuthenticationError() throws Exception {
    byte[] content = "denied".getBytes(UTF_8);
    String oid = sha256(content);
    Path site = temporaryFolder.newFolder("site").toPath();
    writeLfsObject(site, oid, content);

    try (FakeLfsServer server = new FakeLfsServer();
        Git git = newGit()) {
      ObjectId commit = commitPointer(git, "large.bin", oid, content.length);
      server.batchStatus = 401;
      server.batchResponse = "unauthorized";
      LfsUploader uploader = newUploader(site);

      assertThrows(
          IOException.class,
          () ->
              uploader.upload(
                  git.getRepository(),
                  List.of(update(git, commit, ObjectId.zeroId())),
                  server.repoUri(),
                  new UsernamePasswordCredentialsProvider("alice", "wrong")));
    }
  }

  @Test
  public void shouldOnlyScanObjectsNotReachableFromOldCommit() throws Exception {
    byte[] firstContent = "first object".getBytes(UTF_8);
    String firstOid = sha256(firstContent);
    byte[] secondContent = "second object".getBytes(UTF_8);
    String secondOid = sha256(secondContent);
    Path site = temporaryFolder.newFolder("site").toPath();
    writeLfsObject(site, firstOid, firstContent);
    writeLfsObject(site, secondOid, secondContent);

    try (FakeLfsServer server = new FakeLfsServer();
        Git git = newGit()) {
      ObjectId firstCommit = commitPointer(git, "first.bin", firstOid, firstContent.length);
      ObjectId secondCommit = commitPointer(git, "second.bin", secondOid, secondContent.length);
      server.batchResponse = "{\"objects\":[]}";
      LfsUploader uploader = newUploader(site);

      uploader.upload(
          git.getRepository(),
          List.of(update(git, secondCommit, firstCommit)),
          server.repoUri(),
          new UsernamePasswordCredentialsProvider("alice", "secret"));

      assertThat(server.batchBody.get()).contains(secondOid);
      assertThat(server.batchBody.get()).doesNotContain(firstOid);
    }
  }

  @Test
  public void shouldNotContactLfsEndpointWhenNoPointersArePushed() throws Exception {
    Path site = temporaryFolder.newFolder("site").toPath();

    try (FakeLfsServer server = new FakeLfsServer();
        Git git = newGit()) {
      Path file = git.getRepository().getWorkTree().toPath().resolve("plain.txt");
      Files.writeString(file, "hello");
      git.add().addFilepattern("plain.txt").call();
      ObjectId commit =
          git.commit()
              .setMessage("plain")
              .setAuthor("Test", "test@example.com")
              .setCommitter("Test", "test@example.com")
              .call()
              .getId();
      LfsUploader uploader = newUploader(site);

      uploader.upload(
          git.getRepository(),
          List.of(update(git, commit, ObjectId.zeroId())),
          server.repoUri(),
          new UsernamePasswordCredentialsProvider("alice", "secret"));

      assertThat(server.batchBody.get()).isNull();
    }
  }

  @Test
  public void shouldIgnoreUnsupportedDestinationScheme() throws Exception {
    byte[] content = "unsupported".getBytes(UTF_8);
    String oid = sha256(content);
    Path site = temporaryFolder.newFolder("site").toPath();
    writeLfsObject(site, oid, content);

    try (Git git = newGit()) {
      ObjectId commit = commitPointer(git, "large.bin", oid, content.length);
      LfsUploader uploader = newUploader(site);
      URIish localUri = new URIish(temporaryFolder.newFolder("local-replica").toPath().toString());

      uploader.upload(
          git.getRepository(),
          List.of(update(git, commit, ObjectId.zeroId())),
          localUri,
          new UsernamePasswordCredentialsProvider("alice", "secret"));
    }
  }

  private LfsUploader newUploader(Path site) throws Exception {
    return new LfsUploader(
        new LfsObjectStore(new SitePaths(site), new Config()),
        new LfsEndpointResolver(mock(SshHelper.class)),
        httpClient);
  }

  private Git newGit() throws Exception {
    Path work = temporaryFolder.newFolder("work").toPath();
    Git git = Git.init().setDirectory(work.toFile()).call();
    git.getRepository().getConfig().setString("user", null, "name", "Test");
    git.getRepository().getConfig().setString("user", null, "email", "test@example.com");
    git.getRepository().getConfig().save();
    return git;
  }

  private static ObjectId commitPointer(Git git, String name, String oid, long size)
      throws Exception {
    Path file = git.getRepository().getWorkTree().toPath().resolve(name);
    Files.writeString(
        file,
        "version https://git-lfs.github.com/spec/v1\n"
            + "oid sha256:"
            + oid
            + "\n"
            + "size "
            + size
            + "\n");
    git.add().addFilepattern(name).call();
    return git.commit()
        .setMessage("add " + name)
        .setAuthor("Test", "test@example.com")
        .setCommitter("Test", "test@example.com")
        .call()
        .getId();
  }

  private static RemoteRefUpdate update(Git git, ObjectId newCommit, ObjectId oldCommit)
      throws IOException {
    return new RemoteRefUpdate(
        git.getRepository(),
        "refs/heads/master",
        newCommit,
        "refs/heads/master",
        true,
        null,
        oldCommit);
  }

  private static void writeLfsObject(Path site, String oid, byte[] content) throws IOException {
    Path object =
        site.resolve("data")
            .resolve("lfs")
            .resolve(oid.substring(0, 2))
            .resolve(oid.substring(2, 4))
            .resolve(oid);
    Files.createDirectories(object.getParent());
    Files.write(object, content);
  }

  private static String sha256(byte[] content) throws Exception {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    return HexFormat.of().formatHex(digest.digest(content));
  }

  private static final class FakeLfsServer implements AutoCloseable {
    private final HttpServer server;
    final AtomicReference<String> batchMethod = new AtomicReference<>();
    final AtomicReference<String> batchAuth = new AtomicReference<>();
    final AtomicReference<String> batchBody = new AtomicReference<>();
    final AtomicReference<String> uploadMethod = new AtomicReference<>();
    final AtomicReference<String> uploadAuth = new AtomicReference<>();
    final AtomicReference<String> uploadActionHeader = new AtomicReference<>();
    final AtomicReference<String> uploadTransferEncoding = new AtomicReference<>();
    final AtomicReference<String> uploadContentLength = new AtomicReference<>();
    final AtomicReference<byte[]> uploadBody = new AtomicReference<>();
    final AtomicReference<String> verifyMethod = new AtomicReference<>();
    final AtomicReference<String> verifyBody = new AtomicReference<>();
    final AtomicInteger uploadCount = new AtomicInteger();
    volatile int batchStatus = 200;
    volatile String batchResponse = "{\"objects\":[]}";

    FakeLfsServer() throws IOException {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/owner/repo.git/info/lfs/objects/batch",
          exchange -> {
            batchMethod.set(exchange.getRequestMethod());
            batchAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            batchBody.set(
                new String(exchange.getRequestBody().readAllBytes(), UTF_8));
            send(exchange, batchStatus, batchResponse);
          });
      server.createContext(
          "/upload/",
          exchange -> {
            uploadMethod.set(exchange.getRequestMethod());
            uploadAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            uploadActionHeader.set(exchange.getRequestHeaders().getFirst("X-Action"));
            uploadTransferEncoding.set(
                exchange.getRequestHeaders().getFirst("Transfer-Encoding"));
            uploadContentLength.set(
                exchange.getRequestHeaders().getFirst("Content-Length"));
            uploadBody.set(exchange.getRequestBody().readAllBytes());
            uploadCount.incrementAndGet();
            send(exchange, 200, "");
          });
      server.createContext(
          "/verify/",
          exchange -> {
            verifyMethod.set(exchange.getRequestMethod());
            verifyBody.set(
                new String(exchange.getRequestBody().readAllBytes(), UTF_8));
            send(exchange, 200, "");
          });
      server.start();
    }

    URIish repoUri() throws Exception {
      return new URIish(url("/owner/repo.git"));
    }

    String url(String path) {
      return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private static void send(HttpExchange exchange, int status, String response)
        throws IOException {
      byte[] body = response.getBytes(UTF_8);
      exchange.getResponseHeaders().add("Content-Type", LfsProtocol.MEDIA_TYPE);
      exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
      try (OutputStream out = exchange.getResponseBody()) {
        if (body.length > 0) {
          out.write(body);
        }
      }
      exchange.close();
    }

    @Override
    public void close() {
      server.stop(0);
    }
  }
}
