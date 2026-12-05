/*! ******************************************************************************
 *
 * Pentaho
 *
 * Copyright (C) 2026 by Hitachi Vantara, LLC : http://www.pentaho.com
 *
 * Use of this software is governed by the Business Source License included
 * in the LICENSE.TXT file.
 *
 * Change Date: 2029-07-20
 ******************************************************************************/

package org.pentaho.platform.dataaccess.dataset.service;

import java.util.List;
import java.util.function.Function;

/** Who rows are shown to (CWBA-75): a user, their roles and their session attributes, as row rules read them. */
public final class Viewer {
  private final String user;
  private final List<String> roles;
  private final Function<String, Object> attributes;

  public Viewer( String user, List<String> roles, Function<String, Object> attributes ) {
    this.user = user;
    this.roles = roles == null ? List.of() : List.copyOf( roles );
    this.attributes = attributes == null ? a -> null : attributes;
  }

  /** Nobody in particular: no user, no roles, no attributes; row rules grant them nothing. */
  public static Viewer nobody() {
    return new Viewer( null, List.of(), a -> null );
  }

  /** A role, for previewing "as" it: no user and no attributes. */
  public static Viewer ofRole( String role ) {
    return new Viewer( null, List.of( role ), a -> null );
  }

  public String getUser() {
    return user;
  }

  public List<String> getRoles() {
    return roles;
  }

  public Function<String, Object> getAttributes() {
    return attributes;
  }
}
