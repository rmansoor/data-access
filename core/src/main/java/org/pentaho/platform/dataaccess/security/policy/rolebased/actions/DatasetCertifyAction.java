/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.security.policy.rolebased.actions;

import org.pentaho.platform.dataaccess.security.policy.rolebased.actions.messages.Messages;
import org.pentaho.platform.engine.security.authorization.core.AbstractAuthorizationAction;

/** May certify datasets as trusted, and withdraw a certification (granted per role in Users & Roles). */
public class DatasetCertifyAction extends AbstractAuthorizationAction {
  public static final String NAME = "org.pentaho.platform.dataaccess.dataset.security.certify";

  @Override
  public String getName() {
    return NAME;
  }

  @Override
  public String getLocalizedDisplayName( String localeString ) {
    return Messages.getInstance().getString( NAME );
  }

  @Override
  public String getLocalizedDescription( String localeString ) {
    return Messages.getInstance().getString( NAME + ".description" );
  }
}
