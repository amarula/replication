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

import java.io.IOException;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import org.eclipse.jgit.api.errors.AbortedByHookException;
import org.eclipse.jgit.hooks.PrePushHook;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.RemoteRefUpdate;

/** JGit pre-push hook that uploads LFS objects before the Git refs are pushed. */
final class LfsPrePushHook extends PrePushHook {
  private final LfsPushContext context;
  private List<RemoteRefUpdate> refs = Collections.emptyList();

  LfsPrePushHook(
      Repository repository, PrintStream outputStream, PrintStream errorStream,
      LfsPushContext context) {
    super(repository, outputStream, errorStream);
    this.context = context;
  }

  @Override
  public void setRefs(Collection<RemoteRefUpdate> toRefs) {
    this.refs = new ArrayList<>(toRefs);
  }

  @Override
  public String call() throws IOException, AbortedByHookException {
    if (!isDryRun()) {
      context.upload(getRepository(), refs);
    }
    return "";
  }
}
