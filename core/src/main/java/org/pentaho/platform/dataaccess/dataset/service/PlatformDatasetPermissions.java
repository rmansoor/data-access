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

import org.pentaho.platform.api.engine.IAuthorizationPolicy;
import org.pentaho.platform.dataaccess.security.policy.rolebased.actions.DatasetCertifyAction;
import org.pentaho.platform.engine.core.system.PentahoSystem;
import org.pentaho.platform.dataaccess.datasource.api.DatasourceService;
import org.pentaho.platform.dataaccess.datasource.utils.DataAccessPermissionUtil;

/** Dataset permissions from the platform's data-access permission handlers, as the existing data source resources use them. */
public class PlatformDatasetPermissions implements DatasetPermissions {

  @Override
  public boolean canView() {
    return DataAccessPermissionUtil.hasViewAccess() || DataAccessPermissionUtil.hasManageAccess();
  }

  /** The platform's Create Content permission (RepositoryCreateAction). */
  static final String CREATE_CONTENT = "org.pentaho.repository.create";
  /** Replaceable in tests: whether the caller has Manage Data Sources, and whether the policy allows an action. */
  static java.util.function.BooleanSupplier manageDataSources = DataAccessPermissionUtil::hasManageAccess;
  static java.util.function.Predicate<String> allowed = PlatformDatasetPermissions::policyAllows;

  /**
   * Creating and managing datasets needs both Manage Data Sources and Create Content (the user's rule, 2026-12-15):
   * a dataset is content its author publishes.
   */
  @Override
  public boolean canManage() {
    return manageDataSources.getAsBoolean() && allowed.test( CREATE_CONTENT );
  }

  @SuppressWarnings( "removal" )
  private static boolean policyAllows( String action ) {
    IAuthorizationPolicy policy = PentahoSystem.get( IAuthorizationPolicy.class );
    return policy != null && policy.isAllowed( action );
  }

  // The same policy check the rest of data-access makes (SimpleDataAccessPermissionHandler); 11.1 deprecates it for
  // IAuthorizationService, which data-access hasn't moved to yet.
  @Override
  @SuppressWarnings( "removal" )
  public boolean canCertify() {
    IAuthorizationPolicy policy = PentahoSystem.get( IAuthorizationPolicy.class );
    return policy != null && policy.isAllowed( DatasetCertifyAction.NAME );
  }

  @Override
  public boolean canAdminister() {
    // The same rule the v1 data source API applies to administrators.
    return DatasourceService.canAdminister();
  }

  /** The session's user, roles (its "roles" attribute, as metadata row security reads it) and attributes. */
  @Override
  public Viewer viewer() {
    org.pentaho.platform.api.engine.IPentahoSession session = org.pentaho.platform.engine.core.system.PentahoSessionHolder.getSession();
    if ( session == null ) {
      return Viewer.nobody();
    }
    java.util.List<String> roles = new java.util.ArrayList<>();
    Object granted = session.getAttribute( "roles" );
    if ( granted instanceof java.util.Collection ) {
      for ( Object g : (java.util.Collection<?>) granted ) {
        roles.add( g instanceof org.springframework.security.core.GrantedAuthority
          ? ( (org.springframework.security.core.GrantedAuthority) g ).getAuthority() : String.valueOf( g ) );
      }
    }
    return new Viewer( session.getName(), roles, session::getAttribute );
  }
}
