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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.Test;

public class LfsPointerTest {
  private static final String OID =
      "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

  @Test
  public void shouldParseStandardPointer() throws Exception {
    String pointer =
        "version https://git-lfs.github.com/spec/v1\n"
            + "oid sha256:"
            + OID
            + "\n"
            + "size 1234\n";
    Optional<LfsPointer> parsed = LfsPointer.parse(stream(pointer));
    assertThat(parsed.isPresent()).isTrue();
    assertThat(parsed.get().getOid()).isEqualTo(OID);
    assertThat(parsed.get().getSize()).isEqualTo(1234);
  }

  @Test
  public void shouldParsePointerWithCrLfAndExtensionLines() throws Exception {
    String pointer =
        "version https://git-lfs.github.com/spec/v1\r\n"
            + "ext-0-foo sha256:"
            + OID
            + "\r\n"
            + "oid sha256:"
            + OID
            + "\r\n"
            + "size 0\r\n";
    Optional<LfsPointer> parsed = LfsPointer.parse(stream(pointer));
    assertThat(parsed.isPresent()).isTrue();
    assertThat(parsed.get().getOid()).isEqualTo(OID);
    assertThat(parsed.get().getSize()).isEqualTo(0);
  }

  @Test
  public void shouldParseLegacyVersion() throws Exception {
    String pointer =
        "version https://hawser.github.com/spec/v1\n"
            + "oid sha256:"
            + OID
            + "\n"
            + "size 42\n";
    assertThat(LfsPointer.parse(stream(pointer)).isPresent()).isTrue();
  }

  @Test
  public void shouldRejectNonPointerContent() throws Exception {
    assertThat(LfsPointer.parse(stream("hello world\n")).isPresent()).isFalse();
  }

  @Test
  public void shouldRejectPointerWithoutSize() throws Exception {
    String pointer =
        "version https://git-lfs.github.com/spec/v1\n" + "oid sha256:" + OID + "\n";
    assertThat(LfsPointer.parse(stream(pointer)).isPresent()).isFalse();
  }

  @Test
  public void shouldRejectInvalidOid() throws Exception {
    String pointer =
        "version https://git-lfs.github.com/spec/v1\n" + "oid sha256:not-an-oid\n" + "size 1\n";
    assertThat(LfsPointer.parse(stream(pointer)).isPresent()).isFalse();
  }

  @Test
  public void shouldRejectOversizedBlob() throws Exception {
    String pointer =
        "version https://git-lfs.github.com/spec/v1\n"
            + "oid sha256:"
            + OID
            + "\n"
            + "size 1\n";
    String oversized = pointer + "x".repeat(LfsPointer.MAX_POINTER_SIZE);
    assertThat(LfsPointer.parse(stream(oversized)).isPresent()).isFalse();
  }

  @Test
  public void shouldParsePointerLargerThanPreamble() throws Exception {
    String pointer =
        "version https://git-lfs.github.com/spec/v1\n"
            + "ext-0-" + "a".repeat(300) + " sha256:" + OID + "\n"
            + "oid sha256:"
            + OID
            + "\n"
            + "size 7\n";
    Optional<LfsPointer> parsed = LfsPointer.parse(stream(pointer));
    assertThat(parsed.isPresent()).isTrue();
    assertThat(parsed.get().getOid()).isEqualTo(OID);
    assertThat(parsed.get().getSize()).isEqualTo(7);
  }

  private static ByteArrayInputStream stream(String value) {
    return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
  }
}
