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

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.regex.Pattern;

/** A Git LFS pointer file as described by the Git LFS specification. */
final class LfsPointer {
  static final int MAX_POINTER_SIZE = 8 * 1024;
  private static final int PREAMBLE_SIZE = 200;
  private static final String VERSION = "https://git-lfs.github.com/spec/v1";
  private static final String VERSION_LEGACY = "https://hawser.github.com/spec/v1";
  private static final String OID_PREFIX = "oid sha256:";
  private static final String SIZE_PREFIX = "size ";
  private static final Pattern OID_PATTERN = Pattern.compile("[0-9a-f]{64}");

  private final String oid;
  private final long size;

  LfsPointer(String oid, long size) {
    this.oid = oid;
    this.size = size;
  }

  String getOid() {
    return oid;
  }

  long getSize() {
    return size;
  }

  static boolean isValidOid(String oid) {
    return oid != null && OID_PATTERN.matcher(oid).matches();
  }

  static Optional<LfsPointer> parse(InputStream in) throws IOException {
    byte[] preamble = in.readNBytes(PREAMBLE_SIZE);
    if (preamble.length < PREAMBLE_SIZE) {
      return parse(preamble, preamble.length);
    }
    int next = in.read();
    if (next < 0) {
      return parse(preamble, preamble.length);
    }
    if (!startsWithVersionLine(preamble)) {
      return Optional.empty();
    }
    ByteArrayOutputStream data = new ByteArrayOutputStream(MAX_POINTER_SIZE);
    data.write(preamble);
    data.write(next);
    byte[] buffer = new byte[1024];
    int read;
    while ((read = in.read(buffer)) > 0) {
      if (data.size() + read > MAX_POINTER_SIZE) {
        return Optional.empty();
      }
      data.write(buffer, 0, read);
    }
    return parse(data.toByteArray(), data.size());
  }

  private static boolean startsWithVersionLine(byte[] data) {
    String content = new String(data, UTF_8);
    int newline = content.indexOf('\n');
    String firstLine = newline >= 0 ? content.substring(0, newline) : content;
    return isVersionLine(stripCarriageReturn(firstLine));
  }

  private static Optional<LfsPointer> parse(byte[] data, int length) {
    String content = new String(data, 0, length, UTF_8);
    boolean versionSeen = false;
    String oid = null;
    Long size = null;

    for (String rawLine : content.split("\n", -1)) {
      String line = stripCarriageReturn(rawLine);
      if (line.isEmpty() || line.startsWith("#")) {
        continue;
      }
      if (line.startsWith("version")) {
        if (versionSeen || !isVersionLine(line)) {
          return Optional.empty();
        }
        versionSeen = true;
        continue;
      }
      if (!versionSeen) {
        return Optional.empty();
      }
      if (line.startsWith("oid")) {
        if (oid != null || !line.startsWith(OID_PREFIX)) {
          return Optional.empty();
        }
        String value = line.substring(OID_PREFIX.length()).trim();
        if (!isValidOid(value)) {
          return Optional.empty();
        }
        oid = value;
      } else if (line.startsWith("size")) {
        if (size != null || !line.startsWith(SIZE_PREFIX)) {
          return Optional.empty();
        }
        try {
          long parsedSize = Long.parseLong(line.substring(SIZE_PREFIX.length()).trim());
          if (parsedSize < 0) {
            return Optional.empty();
          }
          size = parsedSize;
        } catch (NumberFormatException e) {
          return Optional.empty();
        }
      }
      if (oid != null && size != null) {
        return Optional.of(new LfsPointer(oid, size));
      }
    }
    return Optional.empty();
  }

  private static String stripCarriageReturn(String line) {
    return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
  }

  private static boolean isVersionLine(String line) {
    if (!line.startsWith("version ")) {
      return false;
    }
    String version = line.substring("version ".length()).trim();
    return VERSION.equals(version) || VERSION_LEGACY.equals(version);
  }
}
