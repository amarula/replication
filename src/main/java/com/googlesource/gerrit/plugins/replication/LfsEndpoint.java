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

import java.net.URI;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** A discovered Git LFS batch endpoint and the headers to authenticate against it. */
final class LfsEndpoint {
  private final URI batchUri;
  private final Map<String, String> headers;

  LfsEndpoint(URI batchUri, Map<String, String> headers) {
    this.batchUri = batchUri;
    this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
  }

  URI getBatchUri() {
    return batchUri;
  }

  Map<String, String> getHeaders() {
    return headers;
  }

  boolean isSameOrigin(URI other) {
    if (other == null
        || other.getScheme() == null
        || batchUri.getScheme() == null
        || !other.getScheme().equalsIgnoreCase(batchUri.getScheme())
        || other.getHost() == null
        || batchUri.getHost() == null
        || !other.getHost().equalsIgnoreCase(batchUri.getHost())) {
      return false;
    }
    return effectivePort(other) == effectivePort(batchUri);
  }

  private static int effectivePort(URI uri) {
    if (uri.getPort() >= 0) {
      return uri.getPort();
    }
    if ("https".equalsIgnoreCase(uri.getScheme())) {
      return 443;
    }
    if ("http".equalsIgnoreCase(uri.getScheme())) {
      return 80;
    }
    return -1;
  }
}
