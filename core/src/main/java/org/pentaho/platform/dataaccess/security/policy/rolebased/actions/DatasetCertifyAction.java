/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package org.pentaho.platform.dataaccess.security.policy.rolebased.actions;

import org.pentaho.platform.api.engine.IAuthorizationAction;
import org.pentaho.platform.dataaccess.security.policy.rolebased.actions.messages.Messages;

/**
 * May certify datasets as trusted, and withdraw a certification (granted per role in Users and Roles).
 *
 * <p>The description is a method of this class: the action interface of the platform this plugin builds against has
 * no description method yet, so Users and Roles does not ask for it.
 */
public class DatasetCertifyAction implements IAuthorizationAction {
  public static final String NAME = "org.pentaho.platform.dataaccess.dataset.security.certify";

  @Override
  public String getName() {
    return NAME;
  }

  @Override
  public String getLocalizedDisplayName( String localeString ) {
    return Messages.getInstance().getString( NAME );
  }

  /** What holding the permission allows; the text is in the bundle under the name plus ".description". */
  public String getLocalizedDescription( String localeString ) {
    return Messages.getInstance().getString( NAME + ".description" );
  }
}
