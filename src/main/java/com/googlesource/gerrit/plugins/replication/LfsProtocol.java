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

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Data model and JSON serialization for the standard Git LFS batch API. */
final class LfsProtocol {
  static final String MEDIA_TYPE = "application/vnd.git-lfs+json";
  static final String CONTENT_TYPE = MEDIA_TYPE + "; charset=utf-8";
  static final String OPERATION_UPLOAD = "upload";
  static final String OPERATION_VERIFY = "verify";
  static final Gson GSON =
      new GsonBuilder()
          .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
          .disableHtmlEscaping()
          .create();

  private LfsProtocol() {}

  static class UploadRequest {
    final String operation = OPERATION_UPLOAD;
    final List<String> transfers = Collections.singletonList("basic");
    List<ObjectSpec> objects;
  }

  static class VerifyRequest {
    final String oid;
    final long size;

    VerifyRequest(String oid, long size) {
      this.oid = oid;
      this.size = size;
    }
  }

  static class ObjectSpec {
    final String oid;
    final long size;

    ObjectSpec(String oid, long size) {
      this.oid = oid;
      this.size = size;
    }
  }

  static class BatchResponse {
    List<ObjectInfo> objects;
  }

  static class ObjectInfo {
    String oid;
    long size;
    Map<String, Action> actions;
    ErrorInfo error;
  }

  static class Action {
    String href;
    Map<String, String> header;
  }

  static class ErrorInfo {
    int code;
    String message;
  }

  static class AuthResponse {
    String href;
    Map<String, String> header;
    String expiresIn;
    String expiresAt;
  }
}
