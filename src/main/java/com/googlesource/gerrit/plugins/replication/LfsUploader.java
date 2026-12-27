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
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.apache.http.HttpEntity;
import org.apache.http.HttpResponse;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpPut;
import org.apache.http.client.methods.HttpUriRequest;
import org.apache.http.client.protocol.HttpClientContext;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.InputStreamEntity;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.util.EntityUtils;
import org.eclipse.jgit.errors.IncorrectObjectTypeException;
import org.eclipse.jgit.errors.MissingObjectException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectStream;
import org.eclipse.jgit.revwalk.ObjectWalk;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevObject;
import org.eclipse.jgit.revwalk.RevTag;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.URIish;

/** Replicates Git LFS objects referenced by pushed refs using the standard Git LFS batch API. */
@Singleton
class LfsUploader {
  private static final int BATCH_SIZE = 100;
  private static final int ERROR_BODY_LIMIT = 500;
  private static final Set<String> HOP_BY_HOP_HEADERS =
      Set.of(
          "connection",
          "content-length",
          "host",
          "keep-alive",
          "proxy-authenticate",
          "proxy-authorization",
          "proxy-connection",
          "te",
          "trailer",
          "transfer-encoding",
          "upgrade");
  private static final RequestConfig LFS_REQUEST_CONFIG =
      RequestConfig.custom()
          .setConnectTimeout(30_000)
          .setSocketTimeout(300_000)
          .setConnectionRequestTimeout(30_000)
          .build();

  private final LfsObjectStore objectStore;
  private final LfsEndpointResolver endpointResolver;
  private final CloseableHttpClient httpClient;

  @Inject
  LfsUploader(
      LfsObjectStore objectStore,
      LfsEndpointResolver endpointResolver,
      CloseableHttpClient httpClient) {
    this.objectStore = objectStore;
    this.endpointResolver = endpointResolver;
    this.httpClient = httpClient;
  }

  void upload(
      org.eclipse.jgit.lib.Repository repository,
      Collection<RemoteRefUpdate> updates,
      URIish uri,
      @Nullable CredentialsProvider credentials)
      throws IOException {
    if (!LfsEndpointResolver.isSupported(uri)) {
      repLog.atFine().log("Skipping Git LFS replication to %s: unsupported URL scheme", uri);
      return;
    }

    Map<String, LfsPointer> pointers = findLfsPointers(repository, updates);
    if (pointers.isEmpty()) {
      return;
    }

    List<LfsObject> objects = new ArrayList<>();
    for (LfsPointer pointer : pointers.values()) {
      Optional<Path> object = objectStore.find(pointer.getOid());
      if (object.isEmpty()) {
        repLog.atWarning().log(
            "LFS object %s referenced by a replicated ref was not found in Gerrit LFS storage",
            pointer.getOid());
        continue;
      }
      long actualSize;
      try {
        actualSize = Files.size(object.get());
      } catch (IOException e) {
        repLog.atWarning().withCause(e).log(
            "Cannot read LFS object %s from %s", pointer.getOid(), object.get());
        continue;
      }
      if (actualSize != pointer.getSize()) {
        repLog.atWarning().log(
            "LFS object %s has size %d, but the pointer declares %d bytes",
            pointer.getOid(), actualSize, pointer.getSize());
        continue;
      }
      objects.add(new LfsObject(pointer, object.get()));
    }
    if (objects.isEmpty()) {
      return;
    }

    LfsEndpoint endpoint = endpointResolver.resolve(uri, credentials);
    if (endpoint == null) {
      repLog.atWarning().log(
          "Cannot resolve Git LFS endpoint for %s; skipping upload of %d LFS object(s)",
          uri, objects.size());
      return;
    }

    int uploaded = 0;
    try {
      for (int start = 0; start < objects.size(); start += BATCH_SIZE) {
        int end = Math.min(start + BATCH_SIZE, objects.size());
        uploaded += uploadBatch(endpoint, objects.subList(start, end));
      }
    } catch (LfsEndpointNotAvailableException e) {
      repLog.atWarning().withCause(e).log(
          "Git LFS endpoint for %s is not available; skipping LFS upload", uri);
      return;
    }
    if (uploaded > 0) {
      repLog.atInfo().log("Replicated %d Git LFS object(s) to %s", uploaded, uri);
    }
  }

  private Map<String, LfsPointer> findLfsPointers(
      org.eclipse.jgit.lib.Repository repository, Collection<RemoteRefUpdate> updates)
      throws IOException {
    Map<String, LfsPointer> pointers = new TreeMap<>();
    try (ObjectWalk walk = new ObjectWalk(repository)) {
      walk.setRewriteParents(false);
      boolean hasStart = false;
      for (RemoteRefUpdate update : updates) {
        if (update.isDelete()) {
          continue;
        }
        ObjectId newObjectId = update.getNewObjectId();
        if (newObjectId == null || ObjectId.zeroId().equals(newObjectId)) {
          continue;
        }
        RevCommit newCommit = peelToCommit(walk, walk.parseAny(newObjectId));
        if (newCommit == null) {
          continue;
        }
        walk.markStart(newCommit);
        hasStart = true;

        ObjectId oldObjectId = update.getExpectedOldObjectId();
        if (oldObjectId != null && !ObjectId.zeroId().equals(oldObjectId)) {
          try {
            RevCommit oldCommit = peelToCommit(walk, walk.parseAny(oldObjectId));
            if (oldCommit != null) {
              walk.markUninteresting(oldCommit);
            }
          } catch (MissingObjectException | IncorrectObjectTypeException e) {
            repLog.atFine().withCause(e).log(
                "Cannot exclude old LFS commit %s; scanning full history", oldObjectId.name());
          }
        }
      }
      if (!hasStart) {
        return pointers;
      }

      while (walk.next() != null) {
        // Walk all commits to collect the objects they reference.
      }

      RevObject object;
      while ((object = walk.nextObject()) != null) {
        if (object.getType() != Constants.OBJ_BLOB) {
          continue;
        }
        long size = walk.getObjectReader().getObjectSize(object.getId(), Constants.OBJ_BLOB);
        if (size > LfsPointer.MAX_POINTER_SIZE) {
          continue;
        }
        try (ObjectStream stream =
            walk.getObjectReader().open(object.getId(), Constants.OBJ_BLOB).openStream()) {
          Optional<LfsPointer> pointer = LfsPointer.parse(stream);
          if (pointer.isPresent()) {
            LfsPointer existing = pointers.putIfAbsent(pointer.get().getOid(), pointer.get());
            if (existing != null && existing.getSize() != pointer.get().getSize()) {
              throw new IOException(
                  String.format(
                      "Conflicting LFS pointer sizes for object %s: %d and %d",
                      pointer.get().getOid(), existing.getSize(), pointer.get().getSize()));
            }
          }
        }
      }
    }
    return pointers;
  }

  @Nullable
  private static RevCommit peelToCommit(RevWalk walk, RevObject object) throws IOException {
    RevObject current = object;
    while (current instanceof RevTag) {
      current = walk.peel(current);
    }
    return current instanceof RevCommit ? (RevCommit) current : null;
  }

  private int uploadBatch(LfsEndpoint endpoint, List<LfsObject> batch) throws IOException {
    LfsProtocol.UploadRequest request = new LfsProtocol.UploadRequest();
    request.objects = new ArrayList<>();
    for (LfsObject object : batch) {
      request.objects.add(
          new LfsProtocol.ObjectSpec(object.pointer.getOid(), object.pointer.getSize()));
    }

    HttpPost post = new HttpPost(endpoint.getBatchUri());
    post.setHeader("Accept", LfsProtocol.CONTENT_TYPE);
    post.setHeader("Content-Type", LfsProtocol.CONTENT_TYPE);
    filteredHeaders(endpoint.getHeaders())
        .forEach((name, value) -> post.setHeader(name, value));
    post.setEntity(
        new StringEntity(
            LfsProtocol.GSON.toJson(request),
            ContentType.create(LfsProtocol.MEDIA_TYPE, UTF_8)));

    LfsProtocol.BatchResponse response;
    try (CloseableHttpResponse httpResponse = execute(post)) {
      int status = httpResponse.getStatusLine().getStatusCode();
      String body = readBody(httpResponse);
      if (status == 404 || status == 501) {
        throw new LfsEndpointNotAvailableException(
            String.format(
                "Git LFS endpoint %s returned HTTP %d: %s",
                endpoint.getBatchUri(), status, abbreviate(body)));
      }
      if (status != 200) {
        throw new IOException(
            String.format(
                "Git LFS batch upload to %s failed with HTTP %d: %s",
                endpoint.getBatchUri(), status, abbreviate(body)));
      }
      response = LfsProtocol.GSON.fromJson(body, LfsProtocol.BatchResponse.class);
    }
    if (response == null || response.objects == null) {
      throw new IOException(
          "Invalid Git LFS batch response from " + endpoint.getBatchUri());
    }

    Map<String, LfsObject> objectsByOid = new LinkedHashMap<>();
    for (LfsObject object : batch) {
      objectsByOid.put(object.pointer.getOid(), object);
    }

    int uploaded = 0;
    for (LfsProtocol.ObjectInfo info : response.objects) {
      if (info == null) {
        continue;
      }
      if (info.error != null) {
        throw new IOException(
            String.format(
                "Git LFS upload error for %s: %s (code %d)",
                info.oid, info.error.message, info.error.code));
      }
      LfsObject object = objectsByOid.get(info.oid);
      if (object == null || info.actions == null) {
        continue;
      }
      LfsProtocol.Action uploadAction = info.actions.get(LfsProtocol.OPERATION_UPLOAD);
      if (uploadAction == null) {
        continue;
      }
      if (uploadAction.href == null || uploadAction.href.isEmpty()) {
        throw new IOException(
            String.format("Git LFS upload action for %s has no href", info.oid));
      }
      URI uploadUri = endpoint.getBatchUri().resolve(uploadAction.href);
      uploadObject(endpoint, uploadUri, uploadAction, object);

      LfsProtocol.Action verifyAction = info.actions.get(LfsProtocol.OPERATION_VERIFY);
      if (verifyAction != null && verifyAction.href != null && !verifyAction.href.isEmpty()) {
        URI verifyUri = endpoint.getBatchUri().resolve(verifyAction.href);
        verifyObject(endpoint, verifyUri, verifyAction, object);
      }
      uploaded++;
    }
    return uploaded;
  }

  private void uploadObject(
      LfsEndpoint endpoint, URI uri, LfsProtocol.Action action, LfsObject object)
      throws IOException {
    HttpPut put = new HttpPut(uri);
    Map<String, String> headers = actionHeaders(endpoint, uri, action);
    if (headers.keySet().stream().noneMatch("Content-Type"::equalsIgnoreCase)) {
      put.setHeader("Content-Type", "application/octet-stream");
    }
    headers.forEach((name, value) -> put.setHeader(name, value));

    long expectedSize = Files.size(object.path);
    try (InputStream in = Files.newInputStream(object.path)) {
      put.setEntity(new InputStreamEntity(in, expectedSize));
      put.removeHeaders("Transfer-Encoding");
      put.removeHeaders("Content-Length");
      try (CloseableHttpResponse response = execute(put)) {
        int status = response.getStatusLine().getStatusCode();
        String body = readBody(response);
        if (status != 200 && status != 201 && status != 204) {
          throw new IOException(
              String.format(
                  "Git LFS upload of %s to %s failed with HTTP %d: %s",
                  object.pointer.getOid(), uri, status, abbreviate(body)));
        }
      }
    }
  }

  private void verifyObject(
      LfsEndpoint endpoint, URI uri, LfsProtocol.Action action, LfsObject object)
      throws IOException {
    HttpPost post = new HttpPost(uri);
    post.setHeader("Accept", LfsProtocol.CONTENT_TYPE);
    post.setHeader("Content-Type", LfsProtocol.CONTENT_TYPE);
    actionHeaders(endpoint, uri, action).forEach((name, value) -> post.setHeader(name, value));
    post.setEntity(
        new StringEntity(
            LfsProtocol.GSON.toJson(
                new LfsProtocol.VerifyRequest(
                    object.pointer.getOid(), object.pointer.getSize())),
            ContentType.create(LfsProtocol.MEDIA_TYPE, UTF_8)));

    try (CloseableHttpResponse response = execute(post)) {
      int status = response.getStatusLine().getStatusCode();
      String body = readBody(response);
      if (status != 200) {
        throw new IOException(
            String.format(
                "Git LFS verification of %s at %s failed with HTTP %d: %s",
                object.pointer.getOid(), uri, status, abbreviate(body)));
      }
    }
  }

  private static Map<String, String> actionHeaders(
      LfsEndpoint endpoint, URI uri, LfsProtocol.Action action) {
    Map<String, String> headers = new LinkedHashMap<>();
    if (endpoint.isSameOrigin(uri)) {
      endpoint.getHeaders().forEach((name, value) -> putHeader(headers, name, value));
    }
    if (action.header != null) {
      action.header.forEach((name, value) -> putHeader(headers, name, value));
    }
    return headers;
  }

  private static Map<String, String> filteredHeaders(Map<String, String> headers) {
    Map<String, String> filtered = new LinkedHashMap<>();
    headers.forEach((name, value) -> putHeader(filtered, name, value));
    return filtered;
  }

  private static void putHeader(Map<String, String> headers, String name, String value) {
    if (name == null
        || value == null
        || name.isEmpty()
        || HOP_BY_HOP_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
      return;
    }
    headers.keySet().removeIf(existing -> existing.equalsIgnoreCase(name));
    headers.put(name, value);
  }

  private CloseableHttpResponse execute(HttpUriRequest request) throws IOException {
    HttpClientContext context = HttpClientContext.create();
    context.setRequestConfig(LFS_REQUEST_CONFIG);
    return httpClient.execute(request, context);
  }

  private static String readBody(HttpResponse response) throws IOException {
    HttpEntity entity = response.getEntity();
    return entity == null ? "" : EntityUtils.toString(entity, UTF_8);
  }

  private static String abbreviate(String body) {
    if (body == null) {
      return "";
    }
    String trimmed = body.trim();
    return trimmed.length() <= ERROR_BODY_LIMIT
        ? trimmed
        : trimmed.substring(0, ERROR_BODY_LIMIT) + "...";
  }

  private static final class LfsObject {
    private final LfsPointer pointer;
    private final Path path;

    private LfsObject(LfsPointer pointer, Path path) {
      this.pointer = pointer;
      this.path = path;
    }
  }

  private static final class LfsEndpointNotAvailableException extends IOException {
    private static final long serialVersionUID = 1L;

    private LfsEndpointNotAvailableException(String message) {
      super(message);
    }
  }
}
