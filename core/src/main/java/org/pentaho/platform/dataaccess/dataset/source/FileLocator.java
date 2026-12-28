/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.dataset.source;

import java.nio.file.Path;
import java.util.Optional;

/** Finds an uploaded file by the name a dataset's file source gives it. */
@FunctionalInterface
public interface FileLocator {

  /** The file, if a file by that name was uploaded; never a path outside the upload folders. */
  Optional<Path> locate( String name );
}
