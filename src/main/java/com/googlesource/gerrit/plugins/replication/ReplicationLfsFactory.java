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
import java.io.InputStream;
import java.io.PrintStream;
import org.eclipse.jgit.attributes.Attribute;
import org.eclipse.jgit.hooks.PrePushHook;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.util.LfsFactory;

/**
 * JGit {@link LfsFactory} that runs a LFS pre-push upload for replication pushes.
 *
 * <p>When no replication push is in progress the previous factory is used unchanged, so enabling
 * replication does not affect other JGit operations.
 */
final class ReplicationLfsFactory extends LfsFactory {
  private static final Object INSTALL_LOCK = new Object();
  private static ReplicationLfsFactory installed;

  private final LfsFactory delegate;

  private ReplicationLfsFactory(LfsFactory delegate) {
    this.delegate = delegate;
  }

  static void install() {
    synchronized (INSTALL_LOCK) {
      LfsFactory current = LfsFactory.getInstance();
      if (current == installed) {
        return;
      }
      installed = new ReplicationLfsFactory(current);
      LfsFactory.setInstance(installed);
    }
  }

  static void uninstall() {
    synchronized (INSTALL_LOCK) {
      if (installed != null && LfsFactory.getInstance() == installed) {
        LfsFactory.setInstance(delegateOf(installed));
      }
      installed = null;
    }
  }

  private static LfsFactory delegateOf(ReplicationLfsFactory factory) {
    return factory.delegate;
  }

  @Override
  public boolean isAvailable() {
    return true;
  }

  @Override
  public PrePushHook getPrePushHook(Repository repo, PrintStream outputStream) {
    LfsPushContext context = LfsPushContext.current();
    if (context != null) {
      return new LfsPrePushHook(repo, outputStream, null, context);
    }
    return delegate.getPrePushHook(repo, outputStream);
  }

  @Override
  public PrePushHook getPrePushHook(
      Repository repo, PrintStream outputStream, PrintStream errorStream) {
    LfsPushContext context = LfsPushContext.current();
    if (context != null) {
      return new LfsPrePushHook(repo, outputStream, errorStream, context);
    }
    return delegate.getPrePushHook(repo, outputStream, errorStream);
  }

  @Override
  public LfsInputStream applyCleanFilter(
      Repository db, InputStream input, long length, Attribute attribute) throws IOException {
    return delegate.applyCleanFilter(db, input, length, attribute);
  }

  @Override
  public ObjectLoader applySmudgeFilter(Repository db, ObjectLoader loader, Attribute attribute)
      throws IOException {
    return delegate.applySmudgeFilter(db, loader, attribute);
  }

  @Override
  public LfsInstallCommand getInstallCommand() {
    return delegate.getInstallCommand();
  }

  @Override
  public boolean isEnabled(Repository db) {
    return delegate.isEnabled(db);
  }
}
